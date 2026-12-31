import { afterEach, expect, it, vi } from 'vitest'
import { cacheEpisode, controlCache, cancelTranscode, cancelTranscodeOnLeave } from '@/api/library'

const episode = { site: 'test', vodId: '1', ep: '第一集', name: '示例', url: 'https://example.invalid/1.mp4' }

afterEach(() => {
  localStorage.removeItem('meow.authToken')
  vi.unstubAllGlobals()
})

it('submits the saved write token in the header for an episode download', async () => {
  localStorage.setItem('meow.authToken', 'test-write')
  const send = vi.fn(async (_url: string, init: RequestInit) =>
    new Headers(init.headers).get('X-Meow-Token') === 'test-write'
      ? Response.json({ id: 'one', state: 'running' })
      : Response.json({ msg: 'unauthorized: X-Meow-Token required' }, { status: 401 }))
  vi.stubGlobal('fetch', send)
  await expect(cacheEpisode(episode)).resolves.toMatchObject({ id: 'one', state: 'running' })
  const [url, init] = send.mock.calls[0]
  expect(url).toMatch(/\/api\/cache$/)
  expect(init.method).toBe('POST')
  expect(JSON.parse(String(init.body))).toEqual(episode)
})

it('uses the same write authorization when pausing a download', async () => {
  localStorage.setItem('meow.authToken', 'test-write')
  const send = vi.fn(async (_url: string, _init: RequestInit) => Response.json({ ok: true }))
  vi.stubGlobal('fetch', send)
  await controlCache('pause', ['one'])
  const [url, init] = send.mock.calls[0]
  expect(url).toMatch(/\/api\/cache\/control$/)
  expect(new Headers(init.headers).get('X-Meow-Token')).toBe('test-write')
  expect(JSON.parse(String(init.body))).toEqual({ action: 'pause', ids: ['one'] })
})

it('directs a rejected cache write to connection settings without retrying the request', async () => {
  const send = vi.fn(async () => Response.json({ msg: 'unauthorized: X-Meow-Token required' }, { status: 401 }))
  vi.stubGlobal('fetch', send)
  await expect(cacheEpisode(episode)).rejects.toThrow('设置 → 连接 → 写操作令牌')
  expect(send).toHaveBeenCalledOnce()
})

it('取消转码和离页清理保留任务起点，令牌只通过请求头发送', async () => {
  localStorage.setItem('meow.authToken', 'test-write')
  const send = vi.fn(async (_url: string, _init: RequestInit) => Response.json({ ok: true }))
  vi.stubGlobal('fetch', send)
  const job = { lib: 'nas', path: 'movie.mkv', start: 23.8, copy: true }
  await expect(cancelTranscode(job)).resolves.toBe(true)
  cancelTranscodeOnLeave(job)
  expect(send).toHaveBeenCalledTimes(2)
  for (const [url, init] of send.mock.calls) {
    expect(url).toContain('lib=nas&path=movie.mkv&copy=1&start=23')
    expect(url).not.toContain('test-write')
    expect(init.method).toBe('DELETE')
    expect(new Headers(init.headers).get('X-Meow-Token')).toBe('test-write')
  }
  expect(send.mock.calls[1][1].keepalive).toBe(true)
})
