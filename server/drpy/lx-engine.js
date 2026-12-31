'use strict'

/**
 * 洛雪（LX）自定义源兼容引擎。
 *
 * 协议对齐 `lx-music-desktop` 的 userApi preload：
 *   lx.EVENT_NAMES = { request, inited, updateAlert }
 *   lx.on('request', ({ source, action, info }) => Promise<string|object>)
 *   lx.send('inited', { sources: { wy: { type: 'music', actions: [...], qualitys: [...] } } })
 *   lx.request(url, { method, headers, body, form, timeout }, callback) -> abort
 *   lx.utils.crypto / lx.utils.buffer / lx.utils.zlib
 *
 * 隔离：脚本只在 Worker 的 vm 上下文里执行，没有 require/process/fs；
 * 出网走 lx.request 白名单实现，默认拒绝本机/内网地址（测试可 LX_ALLOW_LOCAL=1）。
 */

const crypto = require('node:crypto')
const { Worker } = require('node:worker_threads')

const ACTION_TIMEOUT_MS = Math.max(2000, parseInt(process.env.LX_ACTION_TIMEOUT_MS || '10000', 10) || 10000)
const INIT_TIMEOUT_MS = Math.max(1500, parseInt(process.env.LX_INIT_TIMEOUT_MS || '4000', 10) || 4000)
const MAX_SESSIONS = Math.max(1, parseInt(process.env.LX_MAX_SESSIONS || '4', 10) || 4)
const MAX_RESPONSE_BYTES = 8 * 1024 * 1024
const sessions = new Map() // key -> session
let seq = 0

function sha1(s) {
  return crypto.createHash('sha1').update(String(s)).digest('hex')
}

const RUNNER = `
'use strict'
const { parentPort } = require('node:worker_threads')
const vm = require('node:vm')
const http = require('node:http')
const https = require('node:https')
const crypto = require('node:crypto')
const zlib = require('node:zlib')
const { URL } = require('node:url')

let initedData = null
let requestHandler = null
let resolveInited = null
let initedSettled = false
const EVENT_NAMES = { request: 'request', inited: 'inited', updateAlert: 'updateAlert' }
const eventNames = Object.values(EVENT_NAMES)
const MAX_BYTES = 8 * 1024 * 1024

function isBlockedHost(hostname) {
  if (process.env.LX_ALLOW_LOCAL === '1') return false
  const h = String(hostname || '').toLowerCase().replace(/^\\[|\\]$/g, '')
  if (!h) return true
  if (h === 'localhost' || h.endsWith('.localhost') || h === '::1' || h === '0:0:0:0:0:0:0:1') return true
  if (/^127\\./.test(h) || /^10\\./.test(h) || /^192\\.168\\./.test(h) || /^169\\.254\\./.test(h)) return true
  if (/^172\\.(1[6-9]|2\\d|3[01])\\./.test(h)) return true
  if (h === '::' || h === '0.0.0.0' || h.startsWith('fe80:') || h.startsWith('fc') || h.startsWith('fd')) return true
  return false
}

function request(urlStr, opts, callback) {
  opts = opts || {}
  const method = String(opts.method || 'get').toUpperCase()
  const timeout = typeof opts.timeout === 'number' && opts.timeout > 0 ? Math.min(opts.timeout, 60000) : 30000
  let aborted = false
  let req = null
  const done = (err, resp, body) => {
    if (typeof callback === 'function') callback.call(null, err, resp, body)
  }
  const run = (currentUrl, redirects) => {
    let u
    try { u = new URL(currentUrl) } catch (e) { done(new Error('Invalid URL: ' + currentUrl), null, null); return }
    if (u.protocol !== 'http:' && u.protocol !== 'https:') { done(new Error('Unsupported protocol: ' + u.protocol), null, null); return }
    if (isBlockedHost(u.hostname)) { done(new Error('Blocked private/local host: ' + u.hostname), null, null); return }
    let data = opts.body
    const headers = Object.assign({}, opts.headers || {})
    if (opts.form) {
      const sp = new URLSearchParams()
      for (const k of Object.keys(opts.form)) sp.append(k, opts.form[k] == null ? '' : String(opts.form[k]))
      data = sp.toString()
      if (!headers['Content-Type'] && !headers['content-type']) headers['Content-Type'] = 'application/x-www-form-urlencoded'
    } else if (opts.formData) {
      const boundary = '----MeowLx' + crypto.randomBytes(8).toString('hex')
      const parts = []
      for (const k of Object.keys(opts.formData)) {
        const v = opts.formData[k]
        parts.push(Buffer.from('--' + boundary + '\\r\\nContent-Disposition: form-data; name="' + k + '"\\r\\n\\r\\n' + String(v) + '\\r\\n'))
      }
      parts.push(Buffer.from('--' + boundary + '--\\r\\n'))
      data = Buffer.concat(parts)
      if (!headers['Content-Type'] && !headers['content-type']) headers['Content-Type'] = 'multipart/form-data; boundary=' + boundary
    } else if (data && typeof data === 'object' && !Buffer.isBuffer(data)) {
      data = JSON.stringify(data)
      if (!headers['Content-Type'] && !headers['content-type']) headers['Content-Type'] = 'application/json'
    }
    if (data != null && !Buffer.isBuffer(data)) data = Buffer.from(String(data))
    if (data && !headers['Content-Length'] && !headers['content-length']) headers['Content-Length'] = String(data.length)
    const mod = u.protocol === 'https:' ? https : http
    const r = mod.request({
      protocol: u.protocol,
      hostname: u.hostname,
      port: u.port || (u.protocol === 'https:' ? 443 : 80),
      path: u.pathname + u.search,
      method,
      headers,
      timeout,
    }, (res) => {
      if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location && redirects < 4) {
        const nextUrl = new URL(res.headers.location, currentUrl).toString()
        res.resume()
        run(nextUrl, redirects + 1)
        return
      }
      const chunks = []
      let total = 0
      res.on('data', (c) => {
        total += c.length
        if (total > MAX_BYTES) {
          try { res.destroy() } catch (_) {}
          done(new Error('Response too large'), null, null)
          return
        }
        chunks.push(c)
      })
      res.on('end', () => {
        if (aborted) return
        let raw = Buffer.concat(chunks)
        const enc = String(res.headers['content-encoding'] || '').toLowerCase()
        try {
          if (enc === 'gzip') raw = zlib.gunzipSync(raw)
          else if (enc === 'deflate') raw = zlib.inflateSync(raw)
          else if (enc === 'br' && typeof zlib.brotliDecompressSync === 'function') raw = zlib.brotliDecompressSync(raw)
        } catch (_) {}
        let body = raw.toString('utf8')
        try { body = JSON.parse(body) } catch (_) {}
        const resp = {
          statusCode: res.statusCode,
          statusMessage: res.statusMessage,
          headers: res.headers,
          bytes: raw.length,
          raw,
          body,
        }
        done(null, resp, body)
      })
    })
    r.on('timeout', () => { try { r.destroy(new Error('Request timeout')) } catch (_) {} })
    r.on('error', (err) => { if (!aborted) done(err, null, null) })
    r.on('close', () => { req = null })
    if (data) r.write(data)
    r.end()
    req = r
  }
  run(urlStr, 0)
  return () => {
    aborted = true
    try { if (req) req.destroy() } catch (_) {}
  }
}

const lx = {
  EVENT_NAMES,
  version: '2.0.0',
  env: 'desktop',
  currentScriptInfo: {},
  send(eventName, data) {
    if (eventName === EVENT_NAMES.inited) {
      if (initedSettled) return Promise.reject(new Error('Script is inited'))
      initedSettled = true
      initedData = data || {}
      if (resolveInited) resolveInited(initedData)
      return Promise.resolve()
    }
    if (eventName === EVENT_NAMES.updateAlert) return Promise.resolve()
    return Promise.reject(new Error('The event is not supported: ' + eventName))
  },
  on(eventName, handler) {
    if (eventName === EVENT_NAMES.request) {
      requestHandler = handler
      return Promise.resolve()
    }
    return Promise.reject(new Error('The event is not supported: ' + eventName))
  },
  request,
  utils: {
    crypto: {
      aesEncrypt(buffer, mode, key, iv) {
        const cipher = crypto.createCipheriv(mode, key, iv)
        return Buffer.concat([cipher.update(buffer), cipher.final()])
      },
      rsaEncrypt(buffer, key) {
        buffer = Buffer.concat([Buffer.alloc(128 - buffer.length), buffer])
        return crypto.publicEncrypt({ key, padding: crypto.constants.RSA_NO_PADDING }, buffer)
      },
      randomBytes(size) { return crypto.randomBytes(size) },
      md5(str) { return crypto.createHash('md5').update(str).digest('hex') },
    },
    buffer: {
      from(...args) { return Buffer.from(...args) },
      bufToString(buf, format) { return Buffer.from(buf, 'binary').toString(format) },
    },
    zlib: {
      inflate(buf) { return new Promise((resolve, reject) => zlib.inflate(buf, (e, d) => e ? reject(new Error(e.message)) : resolve(d))) },
      deflate(data) { return new Promise((resolve, reject) => zlib.deflate(data, (e, d) => e ? reject(new Error(e.message)) : resolve(d))) },
    },
  },
}

const sandbox = {
  lx,
  console: {
    log() {}, warn() {}, error() {}, info() {}, debug() {},
    group() {}, groupCollapsed() {}, groupEnd() {},
    table() {}, trace() {}, dir() {}, time() {}, timeEnd() {},
  },
  setTimeout,
  clearTimeout,
  setInterval,
  clearInterval,
  URL,
  URLSearchParams,
  TextEncoder,
  TextDecoder,
  Buffer,
  atob: (s) => Buffer.from(String(s), 'base64').toString('binary'),
  btoa: (s) => Buffer.from(String(s), 'binary').toString('base64'),
  encodeURIComponent,
  decodeURIComponent,
  encodeURI,
  decodeURI,
}
sandbox.globalThis = sandbox
sandbox.window = sandbox
sandbox.self = sandbox

parentPort.on('message', async (msg) => {
  const id = msg && msg.id
  try {
    if (!msg || msg.type === 'init') {
      lx.currentScriptInfo = msg.info || {}
      resolveInited = (d) => { initedData = d }
      const ctx = vm.createContext(sandbox)
      vm.runInContext(String(msg.script || ''), ctx, { filename: 'lx-source.js', timeout: 3000 })
      if (!initedData) {
        await new Promise((resolve) => {
          const prev = resolveInited
          resolveInited = (d) => { initedData = d; prev && prev(d); resolve() }
          setTimeout(resolve, 1500)
        })
      }
      const src = (initedData && initedData.sources) || {}
      const platforms = []
      const normalized = {}
      for (const key of Object.keys(src)) {
        const s = src[key]
        if (!s || s.type !== 'music') continue
        const actions = Array.isArray(s.actions) ? s.actions.map(String) : []
        const qualitys = Array.isArray(s.qualitys) ? s.qualitys.map(String) : []
        normalized[key] = { type: 'music', actions, qualitys }
        platforms.push(key)
      }
      parentPort.postMessage({
        id,
        ok: true,
        inited: !!initedData,
        message: initedData && typeof initedData.message === 'string' ? initedData.message : '',
        platforms,
        sources: normalized,
      })
      return
    }
    if (msg.type === 'call') {
      if (!requestHandler) {
        parentPort.postMessage({ id, ok: false, code: 'lx_source_failed', msg: '源没有注册 request 事件' })
        return
      }
      const result = await Promise.race([
        Promise.resolve(requestHandler.call(null, {
          source: msg.source,
          action: msg.action,
          info: msg.info,
        })),
        new Promise((_, reject) => setTimeout(() => reject(new Error('LX source call timeout')), Math.max(1000, msg.timeout || 8000))),
      ])
      parentPort.postMessage({ id, ok: true, result })
      return
    }
    parentPort.postMessage({ id, ok: false, code: 'lx_bad_request', msg: 'unknown message' })
  } catch (e) {
    parentPort.postMessage({ id, ok: false, code: 'lx_source_failed', msg: String((e && e.message) || e) })
  }
})
`

class Session {
  constructor(key, script, meta) {
    this.key = key
    this.script = script
    this.meta = meta || {}
    this.worker = null
    this.pending = new Map()
    this.ready = false
    this.inited = null
    this.createdAt = Date.now()
    this.lastUsed = Date.now()
    this.destroyed = false
  }

  ensure() {
    if (this.worker) return Promise.resolve()
    return new Promise((resolve, reject) => {
      let settled = false
      const w = new Worker(RUNNER, { eval: true })
      this.worker = w
      const initId = ++seq
      const timer = setTimeout(() => {
        if (settled) return
        settled = true
        this.destroy()
        reject(new Error('LX source init timeout'))
      }, INIT_TIMEOUT_MS)
      this.pending.set(initId, {
        resolve: (msg) => {
          if (settled) return
          settled = true
          clearTimeout(timer)
          if (!msg.ok) {
            this.destroy()
            reject(new Error(msg.msg || 'LX source init failed'))
            return
          }
          this.ready = true
          this.inited = msg
          resolve()
        },
        reject: (err) => {
          if (settled) return
          settled = true
          clearTimeout(timer)
          reject(err)
        },
        timer,
      })
      w.on('message', (msg) => {
        if (!msg || typeof msg !== 'object') return
        const p = this.pending.get(msg.id)
        if (!p) return
        this.pending.delete(msg.id)
        if (p.timer) clearTimeout(p.timer)
        p.resolve(msg)
      })
      w.on('error', (e) => this.failAll(e instanceof Error ? e : new Error(String(e))))
      w.on('exit', (code) => {
        if (!this.destroyed && code !== 0) this.failAll(new Error('LX worker exited ' + code))
        else this.failAll(new Error('LX worker exited'))
      })
      w.postMessage({
        id: initId,
        type: 'init',
        script: this.script,
        info: {
          name: this.meta.name || '',
          description: '',
          version: this.meta.version || '',
          author: this.meta.author || '',
          homepage: this.meta.homepage || '',
          rawScript: this.script,
        },
      })
    })
  }

  async call(source, action, info, timeoutMs) {
    await this.ensure()
    this.lastUsed = Date.now()
    const id = ++seq
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id)
        this.destroy()
        reject(new Error('LX source call timeout'))
      }, timeoutMs)
      this.pending.set(id, {
        resolve: (msg) => {
          clearTimeout(timer)
          if (msg.ok) resolve(msg.result)
          else reject(new Error(msg.msg || 'LX source call failed'))
        },
        reject: (err) => {
          clearTimeout(timer)
          reject(err)
        },
        timer,
      })
      try {
        this.worker.postMessage({ id, type: 'call', source, action, info, timeout: Math.max(1000, timeoutMs - 500) })
      } catch (e) {
        clearTimeout(timer)
        this.pending.delete(id)
        this.destroy()
        reject(e)
      }
    })
  }

  failAll(err) {
    for (const [, p] of this.pending) {
      if (p.timer) clearTimeout(p.timer)
      try { p.resolve({ ok: false, msg: String(err.message || err) }) } catch (_) {}
    }
    this.pending.clear()
  }

  destroy() {
    this.destroyed = true
    this.ready = false
    const w = this.worker
    this.worker = null
    try { if (w) w.terminate() } catch (_) {}
    sessions.delete(this.key)
  }
}

function getSession(sourceId, script, meta) {
  const key = String(sourceId || '') + ':' + sha1(script)
  let s = sessions.get(key)
  if (s && !s.destroyed) {
    s.lastUsed = Date.now()
    return s
  }
  // 淘汰最久未用，避免源多时常驻 Worker 吃内存
  while (sessions.size >= MAX_SESSIONS) {
    let oldest = null
    for (const [, v] of sessions) {
      if (!oldest || v.lastUsed < oldest.lastUsed) oldest = v
    }
    if (!oldest) break
    oldest.destroy()
  }
  s = new Session(key, script, meta)
  sessions.set(key, s)
  return s
}

function validateResult(action, result) {
  if (action === 'musicUrl') {
    if (typeof result !== 'string' || result.length > 4096 || !/^https?:/i.test(result)) {
      throw new Error('洛雪源 musicUrl 返回的不是合法 URL')
    }
    return result
  }
  if (action === 'pic') {
    if (typeof result !== 'string' || result.length > 4096 || !/^https?:/i.test(result)) {
      throw new Error('洛雪源 pic 返回的不是合法 URL')
    }
    return result
  }
  if (action === 'lyric') {
    if (!result || typeof result !== 'object' || typeof result.lyric !== 'string') {
      throw new Error('洛雪源 lyric 返回值格式错误')
    }
    const out = { lyric: result.lyric }
    for (const k of ['tlyric', 'rlyric', 'lxlyric']) {
      if (typeof result[k] === 'string') out[k] = result[k].slice(0, 51200)
    }
    return out
  }
  return result
}

function cleanSourceId(raw) {
  return String(raw || '').replace(/^lx:/, '') || 'lx'
}

/**
 * drpy 分派入口：server.js 在 `X-DRPY-Api: lx:*` 时调用。
 * body: { script, action, source?, info?, quality? }
 */
async function handle(api, action, body) {
  const sid = cleanSourceId(api)
  const script = body && typeof body.script === 'string' ? body.script : ''
  if (!script.trim()) {
    return { ok: false, code: 'lx_script_missing', msg: '缺少 LX 源脚本内容' }
  }
  const meta = { name: (body && body.name) || '', version: (body && body.version) || '' }
  const act = String((body && body.action) || 'inspect')
  let session
  try {
    session = getSession(sid, script, meta)
    await session.ensure()
  } catch (e) {
    return { ok: false, code: 'lx_source_failed', msg: String((e && e.message) || e) }
  }
  if (act === 'inspect') {
    const info = session.inited || {}
    return {
      ok: true,
      platforms: info.platforms || [],
      sources: info.sources || {},
      inited: !!info.inited,
      message: info.message || '',
    }
  }
  if (!['musicUrl', 'lyric', 'pic'].includes(act)) {
    return { ok: false, code: 'lx_bad_action', msg: '不支持的 LX 动作：' + act }
  }
  // 兼容旧调用方：若 info.type 仍是资源类型（song）或缺失，用 body.quality 补成 LX 音质档位。
  let callInfo = (body && body.info) || {}
  if (act === 'musicUrl' && (!callInfo.type || callInfo.type === 'song')) {
    const raw = String((body && body.quality) || '').trim().toLowerCase()
    const q = !raw ? '320k' : raw === 'standard' ? '128k' : raw === 'higher' ? '320k' : raw === 'exhigh' || raw === 'lossless' ? 'flac'
      : raw === 'hires' ? 'flac24bit' : raw
    callInfo = Object.assign({}, callInfo, { type: q })
  }
  try {
    const result = await session.call((body && body.source) || '', act, callInfo, ACTION_TIMEOUT_MS)
    return { ok: true, result: validateResult(act, result) }
  } catch (e) {
    return { ok: false, code: 'lx_source_failed', msg: String((e && e.message) || e) }
  }
}

function shutdown() {
  for (const [, s] of sessions) s.destroy()
  sessions.clear()
}

module.exports = { handle, shutdown, _sessions: sessions }