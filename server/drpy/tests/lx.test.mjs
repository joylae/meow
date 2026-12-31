import assert from 'node:assert/strict'
import http from 'node:http'

process.env.LX_ALLOW_LOCAL = '1'
process.env.LX_ACTION_TIMEOUT_MS = '6000'
const lx = await import('../lx-engine.js')
const engine = lx.default || lx

const server = http.createServer((req, res) => {
  if (req.url === '/api/song') {
    res.writeHead(200, { 'Content-Type': 'application/json' })
    res.end(JSON.stringify({ url: 'http://127.0.0.1:' + server.address().port + '/demo.mp3' }))
    return
  }
  res.writeHead(200, { 'Content-Type': 'text/plain' })
  res.end('ok')
})
await new Promise((r) => server.listen(0, '127.0.0.1', r))
const port = server.address().port

const script = `
globalThis.lx.on(lx.EVENT_NAMES.request, ({ source, action, info }) => {
  if (action === 'musicUrl') {
    return new Promise((resolve, reject) => {
      lx.request('http://127.0.0.1:${port}/api/song', { method: 'get', headers: { 'X-Test': '1' } }, (err, resp, body) => {
        if (err) return reject(err)
        resolve(body.url + '?id=' + info.musicInfo.songmid + '&source=' + source)
      })
    })
  }
  if (action === 'lyric') return { lyric: '[00:00.00]demo', tlyric: '' }
  if (action === 'pic') return 'http://127.0.0.1:${port}/cover.jpg'
  throw new Error('unknown action ' + action)
})
lx.send(lx.EVENT_NAMES.inited, {
  status: true,
  sources: {
    wy: { type: 'music', actions: ['musicUrl', 'lyric', 'pic'], qualitys: ['128k'] },
    unknown: { type: 'other', actions: ['musicUrl'], qualitys: [] },
  },
})
`

try {
  const insp = await engine.handle('lx:test', 'run', { script, action: 'inspect' })
  assert.equal(insp.ok, true)
  assert.deepEqual(insp.platforms, ['wy'])
  assert.equal(insp.sources.wy.type, 'music')

  const url = await engine.handle('lx:test', 'run', {
    script,
    action: 'musicUrl',
    source: 'wy',
    info: { type: 'song', musicInfo: { songmid: '123' } },
  })
  assert.equal(url.ok, true)
  assert.match(url.result, new RegExp('^http://127\\.0\\.0\\.1:' + port + '/demo\\.mp3\\?id=123&source=wy$'))

  const lyric = await engine.handle('lx:test', 'run', { script, action: 'lyric', source: 'wy', info: {} })
  assert.equal(lyric.ok, true)
  assert.equal(lyric.result.lyric, '[00:00.00]demo')

  // 部分社区源（如 ikun）会按 desktop 环境调用 console.group/groupEnd/table 等调试方法
  const consoleScript = `
    console.group('init'); console.debug('d'); console.table([1]); console.time('t'); console.timeEnd('t'); console.groupEnd();
    lx.on(lx.EVENT_NAMES.request, () => 'http://127.0.0.1:${port}/demo.mp3');
    lx.send(lx.EVENT_NAMES.inited, { sources: { wy: { type: 'music', actions: ['musicUrl'], qualitys: ['128k'] } } });
  `
  const consoleOk = await engine.handle('lx:test-console', 'run', { script: consoleScript, action: 'musicUrl', source: 'wy', info: {} })
  assert.equal(consoleOk.ok, true)
  assert.equal(consoleOk.result, 'http://127.0.0.1:' + port + '/demo.mp3')

  const bad = await engine.handle('lx:test', 'run', {
    script: `lx.on(lx.EVENT_NAMES.request, () => 'not-a-url'); lx.send(lx.EVENT_NAMES.inited, { sources: { wy: { type: 'music', actions: ['musicUrl'], qualitys: [] } } })`,
    action: 'musicUrl', source: 'wy', info: {},
  })
  assert.equal(bad.ok, false)
  assert.equal(bad.code, 'lx_source_failed')

  const missing = await engine.handle('lx:test', 'run', { script: '', action: 'inspect' })
  assert.equal(missing.ok, false)
  assert.equal(missing.code, 'lx_script_missing')

  console.log('lx.test: OK')
} finally {
  engine.shutdown && engine.shutdown()
  server.close()
  setTimeout(() => process.exit(0), 50)
}