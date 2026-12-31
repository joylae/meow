// drpy 引擎池隔离测试
//
// 验证 park / hgx / hpp 不再在 server.js 主线程执行：
//   1. 三条 HTTP 路由都能通过 engine-worker 正常返回；
//   2. hpp 插件死循环卡住 worker 时，主线程 /health 仍能快速响应；
//   3. 超时后 worker 被回收，后续 hpp 请求还能正常返回。
//
// 用法：node tests/engine-pool.test.mjs

import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { spawn } from 'node:child_process'
import { fileURLToPath } from 'node:url'

const here = path.dirname(fileURLToPath(import.meta.url))
const root = path.resolve(here, '..')
const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'drpy-engine-pool-'))
const hppDir = path.join(tmp, 'hpp')
const parkDir = path.join(tmp, 'park')
fs.mkdirSync(hppDir, { recursive: true })
fs.mkdirSync(parkDir, { recursive: true })
fs.copyFileSync(path.join(here, 'fixtures', 'hpp', 'demo.js'), path.join(hppDir, 'demo.js'))
fs.writeFileSync(path.join(hppDir, 'loop.js'),
  "export const meta = { id: 'loop', name: 'x', version: '1.0.0', protocol: 1 };\n" +
  "export default function (hg) { return {\n" +
  "  home: { async getSections() { while (true) {} } },\n" +
  "  media: { async getDetail() { while (true) {} }, async resolvePlayback() { return { streams: [] } } },\n" +
  "}; }\n")
fs.writeFileSync(path.join(parkDir, 'demo.js'),
  "Park.register({ key: 'demo', name: 'Demo', feeds: [{ key: 'hot', label: '热门' }],\n" +
  "  homepage: 'https://demo.example/',\n" +
  "  async feed() { return { items: [{ id: '1', title: '一' }] } },\n" +
  "  async search() { return { items: [] } },\n" +
  "  async detail(id) { return { id, title: '详情' } },\n" +
  "})\n")

const port = 19477
const child = spawn(process.execPath, [path.join(root, 'server.js')], {
  cwd: root,
  env: {
    ...process.env,
    DRPY_PORT: String(port),
    DRPY_BIND: '127.0.0.1',
    DRPY_PREWARM: '0',
    DRPY_ENGINE_POOL: '2',
    DRPY_ENGINE_TASK_TIMEOUT: '5000',
    HPPRT_SOURCES: hppDir,
    HPPRT_TIMEOUT_MS: '3000',
    HPPRT_STATE: path.join(tmp, 'hpp-state'),
    PARKRT_SOURCES: parkDir,
    PARKRT_CACHE: path.join(tmp, 'park-cache'),
    HGXRT_SOURCES: path.join(here, 'fixtures', 'hgx'),
    HGXRT_CACHE: path.join(tmp, 'hgx-cache'),
    HGXRT_STATE: path.join(tmp, 'hgx-state'),
    BILI_DATA_DIR: path.join(tmp, 'bili-data'),
  },
  stdio: ['ignore', 'pipe', 'pipe'],
})
let logs = ''
child.stdout.on('data', (d) => { logs += String(d) })
child.stderr.on('data', (d) => { logs += String(d) })

const base = `http://127.0.0.1:${port}`
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
let pass = 0
let fail = 0
function check(name, ok, detail) {
  if (ok) {
    pass++
    console.log('PASS | ' + name)
  } else {
    fail++
    console.log('FAIL | ' + name + (detail === undefined ? '' : ' → ' + detail))
  }
}

async function ready() {
  for (let i = 0; i < 80; i++) {
    try {
      const r = await fetch(base + '/health')
      if (r.ok) return true
    } catch (_) { /* retry */ }
    await sleep(100)
  }
  return false
}

async function post(headers, body, action = 'home') {
  const r = await fetch(base + '/site/' + action, {
    method: 'POST',
    headers: { 'content-type': 'application/json', ...headers },
    body: JSON.stringify(body || {}),
  })
  return r.text()
}

try {
  check('server.js 启动', await ready(), logs.slice(0, 300))

  const parkText = await post({ 'x-drpy-api': 'park:demo' }, {})
  const park = JSON.parse(parkText)
  check('park 路由经 worker 正常返回', Array.isArray(park.list) && park.list.length === 1, parkText.slice(0, 120))

  const hgxText = await post({ 'x-drpy-api': 'hgx:demo.offline' }, {})
  const hgx = JSON.parse(hgxText)
  check('hgx 路由经 worker 正常返回', hgx.code !== -1 && (hgx.class || hgx.list), hgxText.slice(0, 120))

  const hppText = await post({ 'x-drpy-api': 'hpp:demo' }, {})
  const hpp = JSON.parse(hppText)
  check('hpp 路由经 worker 正常返回', Array.isArray(hpp.class) && hpp.class.length > 0, hppText.slice(0, 120))

  const biliText = await post({ 'x-drpy-api': 'bili:bili' }, { op: 'status' }, 'account')
  const bili = JSON.parse(biliText)
  check('bili 账号动作经 worker 正常返回', bili && bili.code !== -1, biliText.slice(0, 120))
  const mpdRes = await fetch(base + '/bili/mpd', { method: 'POST' })
  const mpdBody = await mpdRes.text()
  let mpdJson = {}
  try { mpdJson = JSON.parse(mpdBody) } catch (_) { /* ignore */ }
  check('bili GET 端点经 worker 拒绝非 GET', mpdRes.status === 405 && mpdJson.code === -1 && /use GET/.test(String(mpdJson.msg || '')), `${mpdRes.status} ${mpdBody.slice(0, 120)}`)

  // 死循环插件占住一个 hpp worker 3 秒（vm timeout 3000ms），并发测 /health 延迟
  const loopPromise = post({ 'x-drpy-api': 'hpp:loop' }, {})
  await sleep(120)
  const t0 = Date.now()
  const health = await fetch(base + '/health')
  const healthMs = Date.now() - t0
  const healthOk = health.ok
  check('hpp 卡住 worker 时主线程 /health 快速返回', healthOk && healthMs < 800, `${healthMs}ms`)
  const loopText = await loopPromise
  const loop = JSON.parse(loopText)
  check('hpp 超时返回可读错误', loop.code === -1 && /超时|timeout/i.test(String(loop.msg || '')), loopText.slice(0, 160))

  const afterText = await post({ 'x-drpy-api': 'hpp:demo' }, {})
  const after = JSON.parse(afterText)
  check('超时后 hpp 池自动补位并继续服务', Array.isArray(after.class) && after.class.length > 0, afterText.slice(0, 120))
} catch (e) {
  check('测试执行未抛异常', false, String((e && e.stack) || e))
} finally {
  try { child.kill() } catch (_) { /* ignore */ }
  await sleep(200)
  try { fs.rmSync(tmp, { recursive: true, force: true }) } catch (_) { /* ignore */ }
}

console.log(`\n===== engine-pool ${pass}/${pass + fail} 通过 =====`)
if (fail) {
  console.log(logs)
  process.exitCode = 1
}
