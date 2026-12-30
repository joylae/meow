/**
 * park / hgx / hpp 引擎的独立执行线程。
 *
 * 这三个引擎都可能在插件代码里走同步 HTTP（sync-fetch / sync-http 的
 * SharedArrayBuffer + Atomics.wait），放在 drpy 主线程会钉死整个事件循环：
 * 一个慢 hpp 站点就能让 park/hgx/普通规则源和 /health 全部排队。
 * server.js 按引擎名各维护一个小 worker 池，主线程只转发请求和读超时。
 */
'use strict'

const { parentPort, workerData } = require('worker_threads')

const name = String((workerData && workerData.engine) || '')
let engine = null
let loadError = ''
try {
  const files = {
    park: './park-engine',
    hgx: './hgx-engine',
    hpp: './hpp-engine',
    bili: './bili-engine',
    lx: './lx-engine',
  }
  if (!files[name]) throw new Error('unknown engine: ' + name)
  engine = require(files[name])
} catch (e) {
  loadError = String((e && e.message) || e)
}

parentPort.on('message', async (msg) => {
  const { id, key, action, body } = msg || {}
  if (loadError) {
    return parentPort.postMessage({ id, ok: false, error: loadError })
  }
  try {
    let out
    if (action === '__liveM3u') {
      out = await engine.liveM3u()
    } else if (action === '__httpGet') {
      out = await engine.httpPayload(
        String((body && body.method) || 'GET'),
        String((body && body.pathname) || ''),
        new URLSearchParams((body && body.query) || {}),
      )
    } else {
      out = await engine.handle(key, action, body || {})
    }
    const text = typeof out === 'string' ? out : JSON.stringify(out === undefined ? {} : out)
    parentPort.postMessage({ id, ok: true, text: text || '{}' })
  } catch (e) {
    parentPort.postMessage({ id, ok: false, error: String((e && e.message) || e) })
  }
})
