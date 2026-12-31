import { mount } from '@vue/test-utils'
import { afterEach, expect, it, vi } from 'vitest'
import VideoPlayer from '../src/components/player/VideoPlayer.vue'

const film = '/api/library/stream?lib=openlist&path=test.mkv&libmedia=1'

class Player {
  static startAudioPipeline = vi.fn()
  static audioContext = { resume: vi.fn().mockResolvedValue(undefined) }
  static latest: Player
  constructor(public options: Record<string, unknown>) { Player.latest = this }
  events = new Map<string, () => void>()
  on(name: string, cb: () => void) { this.events.set(name, cb) }
  load = vi.fn()
  getStreams = () => [{ codecparProxy: { codecType: 0, codecId: 173, width: 3840, height: 2160 } },
    { codecparProxy: { codecType: 1, codecId: 86060 } }, { codecparProxy: { codecType: 1, codecId: 86019 } }]
  getDuration = () => BigInt(700000)
  currentTime = BigInt(2300)
  isMSE = () => false
  isSuspended = () => false
  play = vi.fn(async () => { this.events.get('firstVideoRendered')?.() })
  pause = vi.fn()
  seek = vi.fn()
  destroy = vi.fn(async () => {})
  setVolume = vi.fn()
  setPlaybackRate = vi.fn()
  resize = vi.fn()
}

afterEach(() => { vi.restoreAllMocks(); vi.unstubAllGlobals() })

it('prefers MSE within libmedia when native MP4 playback is unavailable', async () => {
  vi.stubGlobal('AVPlayer', Player)
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} })
  vi.spyOn(HTMLMediaElement.prototype, 'load').mockImplementation(() => {})
  vi.spyOn(HTMLMediaElement.prototype, 'pause').mockImplementation(() => {})
  const w = mount(VideoPlayer, { props: { src: '/video.mp4' }, attachTo: document.body })
  try {
    await vi.waitFor(() => expect(Player.latest.load).toHaveBeenCalledWith(new URL('/video.mp4', location.href).href, expect.anything()))
    expect((Player.latest.options.checkUseMSE as () => boolean)()).toBe(true)
    expect(Player.latest.options.preLoadTime).toBeUndefined()
    expect(Player.latest.options.enableWebGPU).toBeUndefined()
    expect(Player.latest.options.enableWorker).toBeUndefined()
    expect(Player.latest.options.wasmBaseUrl).toMatch(/^https?:.*libmedia-/)
  } finally { w.unmount() }
})

it('uses libmedia for MKV, keeps controls and releases the previous decoder when switching', async () => {
  vi.stubGlobal('AVPlayer', Player)
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} })
  vi.spyOn(HTMLMediaElement.prototype, 'load').mockImplementation(() => {})
  vi.spyOn(HTMLMediaElement.prototype, 'pause').mockImplementation(() => {})
  const w = mount(VideoPlayer, { props: { src: '', autoPlay: true }, attachTo: document.body })
  try {
    await w.setProps({ src: film })
    const v = w.get('video').element
    await vi.waitFor(() => expect(Player.latest.play).toHaveBeenCalledOnce())
    const p = Player.latest
    expect(p.load).toHaveBeenCalledWith(new URL(film, location.href).href, expect.objectContaining({ ext: 'mkv' }))
    expect(p.play).toHaveBeenCalledWith(expect.objectContaining({ audio: true, video: true }))
    expect(v.getAttribute('src')).toBeNull()
    expect(v.duration).toBe(700)
    expect(v.currentTime).toBe(2.3)
    expect(w.emitted('started')).toHaveLength(1)
    v.currentTime = 600
    await vi.waitFor(() => expect(p.seek).toHaveBeenCalledWith(BigInt(600000)))
    v.pause()
    await vi.waitFor(() => expect(p.pause).toHaveBeenCalled())
    await w.setProps({ src: '/other.mp4' })
    expect(p.destroy).toHaveBeenCalledOnce()
    p.events.get('error')?.()
    expect(w.emitted('error')).toBeUndefined()
    await vi.waitFor(() => expect(Player.latest.load).toHaveBeenCalledWith(new URL('/other.mp4', location.href).href, expect.anything()))
    expect(v.getAttribute('src')).toBeNull()
  } finally { w.unmount() }
})

it('releases an MKV on decode failure and ignores late playback callbacks', async () => {
  vi.stubGlobal('AVPlayer', Player)
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} })
  vi.spyOn(HTMLMediaElement.prototype, 'load').mockImplementation(() => {})
  vi.spyOn(HTMLMediaElement.prototype, 'pause').mockImplementation(() => {})
  const w = mount(VideoPlayer, { props: { src: film }, attachTo: document.body })
  try {
    await vi.waitFor(() => expect(Player.latest.load).toHaveBeenCalled())
    const p = Player.latest
    p.events.get('error')?.()
    p.events.get('timeout')?.()
    expect(p.destroy).toHaveBeenCalledOnce()
    expect(w.emitted('error')).toHaveLength(1)
    expect(w.get('video').element.getAttribute('src')).toBeNull()
  } finally { w.unmount() }
})

it.each([
  ['/proxy?do=hxq&type=hls&url=encoded', '', 'm3u8'],
  ['/proxy?do=hxq&type=hls&url=encoded', 'application/dash+xml', 'mpd'],
  ['/api/library/stream?lib=pan&path=movie.mkv&type=m3u8', '', 'm3u8'],
  ['/library/movie.mkv?type=hls', '', 'mkv'],
  ['/api/proxy/stream?url=https%3A%2F%2Fmedia.example%2Fplay.m3u8%3Fv%3D2&site=t', '', 'm3u8'],
  ['/api/proxy/stream?url=https%3A%2F%2Fmedia.example%2Fplay.php%3Fid%3Dabc.m3u8%26v%3D2', '', 'm3u8'],
  ['/api/proxy/stream?url=https%3A%2F%2Fmedia.example%2Fplay', 'application/vnd.apple.mpegurl', 'm3u8'],
  ['/api/proxy/stream?url=https%3A%2F%2Fmedia.example%2Fplay', 'application/dash+xml', 'mpd'],
  ['/api/proxy/stream?url=https%3A%2F%2Fmedia.example%2Fplay', 'video/x-flv', 'flv'],
  ['/api/library/stream?lib=nas&path=%E7%89%87%2Fmovie.MKV', '', 'mkv'],
])('keeps the original URL and identifies the media behind %s (%s)', async (src, playFormat, ext) => {
  vi.stubGlobal('AVPlayer', Player)
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} })
  vi.spyOn(HTMLMediaElement.prototype, 'load').mockImplementation(() => {})
  vi.spyOn(HTMLMediaElement.prototype, 'pause').mockImplementation(() => {})
  const w = mount(VideoPlayer, { props: { src, playFormat }, attachTo: document.body })
  try {
    await vi.waitFor(() => expect(Player.latest.load).toHaveBeenCalledWith(new URL(src, location.href).href, expect.objectContaining({ ext })))
    expect(Player.latest.options.preLoadTime).toBe(ext === 'm3u8' ? 8 : undefined)
    expect((Player.latest.options.checkUseMSE as () => boolean)()).toBe(true)
  } finally { w.unmount() }
})

it.each(['tv', 'ios', 'tauri', 'fpk', 'web'])('保留 %s 上的原播放路径，旧浏览器缺少解码依赖时也能播放', shell => {
  document.documentElement.dataset.shell = shell
  vi.stubGlobal('ResizeObserver', shell === 'web' ? undefined : class { observe() {} disconnect() {} })
  vi.spyOn(HTMLMediaElement.prototype, 'load').mockImplementation(() => {})
  vi.spyOn(HTMLMediaElement.prototype, 'pause').mockImplementation(() => {})
  const w = mount(VideoPlayer, { props: { src: '/native.mp4' }, attachTo: document.body })
  try {
    expect(w.get('video').element.getAttribute('src')).toBe('/native.mp4')
  } finally {
    w.unmount()
    delete document.documentElement.dataset.shell
  }
})

it('scrolls between sparse player notifications without reversing or running through a stall', async () => {
  vi.stubGlobal('AVPlayer', Player)
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} })
  vi.spyOn(HTMLMediaElement.prototype, 'load').mockImplementation(() => {})
  vi.spyOn(HTMLMediaElement.prototype, 'pause').mockImplementation(() => {})
  vi.useFakeTimers()
  const w = mount(VideoPlayer, { props: { src: '/sample.m3u8' }, attachTo: document.body })
  try {
    await vi.advanceTimersByTimeAsync(20)
    const p = Player.latest
    const dm = (window as unknown as { __meowDm: { debugState(): { now: number } } }).__meowDm
    const time = () => dm.debugState().now
    expect(p.play).toHaveBeenCalledOnce()
    const start = time()
    await vi.advanceTimersByTimeAsync(480)
    const first = time()
    p.currentTime += BigInt(450)
    await vi.advanceTimersByTimeAsync(260)
    expect(time()).toBeGreaterThan(start + 0.56)
    expect(time()).toBeGreaterThanOrEqual(first)
    await vi.advanceTimersByTimeAsync(1000)
    const frozen = time()
    await vi.advanceTimersByTimeAsync(500)
    expect(time()).toBe(frozen)
    w.get('video').element.pause()
    await vi.advanceTimersByTimeAsync(10)
    const paused = time()
    p.currentTime += BigInt(500)
    await vi.advanceTimersByTimeAsync(500)
    expect(time()).toBe(paused)
    p.currentTime = BigInt(1000)
    p.events.get('seeked')?.()
    expect(time()).toBe(1)
  } finally {
    w.unmount()
    vi.useRealTimers()
  }
})

it.each([3, 4])('recovers MSE error %i once, preserving the position and ignoring stale events', async code => {
  class CompatiblePlayer extends Player {
    isMSE = () => (this.options.checkUseMSE as () => boolean)()
    play = vi.fn(async () => {
      if (this.isMSE()) {
        const media = document.createElement('video')
        ;(this.options.container as HTMLElement).append(media)
        media.dispatchEvent(new Event('playing'))
      } else this.events.get('firstVideoRendered')?.()
    })
  }
  vi.stubGlobal('AVPlayer', CompatiblePlayer)
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} })
  vi.spyOn(HTMLMediaElement.prototype, 'load').mockImplementation(() => {})
  vi.spyOn(HTMLMediaElement.prototype, 'pause').mockImplementation(() => {})
  const w = mount(VideoPlayer, { props: { src: '/movie.mp4' }, attachTo: document.body })
  try {
    await vi.waitFor(() => expect(Player.latest.play).toHaveBeenCalledOnce())
    const first = Player.latest
    const media = (first.options.container as HTMLElement).querySelector('video')!
    first.currentTime = BigInt(62000)
    Object.defineProperty(media, 'error', { value: { code } })
    media.dispatchEvent(new Event('error'))
    await vi.waitFor(() => expect(Player.latest).not.toBe(first))
    const second = Player.latest
    expect(first.pause).toHaveBeenCalledBefore(first.destroy)
    expect(first.destroy).toHaveBeenCalledOnce()
    expect(second.isMSE()).toBe(false)
    expect(second.load.mock.calls[0]).toEqual(first.load.mock.calls[0])
    await vi.waitFor(() => expect(second.seek).toHaveBeenCalledWith(BigInt(62000)))
    first.events.get('error')?.()
    media.dispatchEvent(new Event('error'))
    expect(w.emitted('error')).toBeUndefined()
    second.events.get('error')?.()
    expect(w.emitted('error')).toHaveLength(1)
    expect(second.destroy).toHaveBeenCalledOnce()
    expect(Player.latest).toBe(second)
  } finally { w.unmount() }
})

it.each([
  ['NotSupportedError', true],
  ['NetworkError', false],
  ['NotAllowedError', false],
])('handles MSE startup rejection %s without retrying unrelated failures', async (name, retry) => {
  const modes: boolean[] = []
  class StartupPlayer extends Player {
    play = vi.fn(async () => {
      const mse = (this.options.checkUseMSE as () => boolean)()
      modes.push(mse)
      if (mse) throw new DOMException('play', name)
      this.events.get('firstVideoRendered')?.()
    })
  }
  vi.stubGlobal('AVPlayer', StartupPlayer)
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} })
  vi.spyOn(HTMLMediaElement.prototype, 'load').mockImplementation(() => {})
  vi.spyOn(HTMLMediaElement.prototype, 'pause').mockImplementation(() => {})
  const w = mount(VideoPlayer, { props: { src: '/vod.m3u8' }, attachTo: document.body })
  try {
    await vi.waitFor(() => expect(w.emitted(retry ? 'started' : 'error')).toHaveLength(1))
    expect(modes).toEqual(retry ? [true, false] : [true])
    if (retry) expect(w.emitted('error')).toBeUndefined()
  } finally { w.unmount() }
  expect(Player.latest.destroy).toHaveBeenCalledOnce()
})

function playWithWakeLock(request: () => Promise<unknown>) {
  vi.stubGlobal('AVPlayer', Player)
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} })
  vi.spyOn(HTMLMediaElement.prototype, 'load').mockImplementation(() => {})
  vi.spyOn(HTMLMediaElement.prototype, 'pause').mockImplementation(() => {})
  Object.defineProperty(navigator, 'wakeLock', { configurable: true, value: { request } })
  return mount(VideoPlayer, { props: { src: '/test.m3u8' }, attachTo: document.body })
}

it('holds one screen lock for visible inline playback, including after a return from background', async () => {
  const locks: { release: ReturnType<typeof vi.fn> }[] = []
  const request = vi.fn(async () => {
    const lock = { released: false, release: vi.fn(async () => {}) }
    locks.push(lock)
    return lock
  })
  const w = playWithWakeLock(request)
  try {
    const v = w.get('video').element as HTMLVideoElement
    await vi.waitFor(() => expect(w.emitted('started')).toHaveLength(1))
    expect(request).toHaveBeenCalledWith('screen')
    window.dispatchEvent(new Event('pageshow'))
    expect(request).toHaveBeenCalledOnce()
    const hidden = vi.spyOn(document, 'hidden', 'get')
    hidden.mockReturnValue(true)
    document.dispatchEvent(new Event('visibilitychange'))
    expect(locks[0].release).toHaveBeenCalledOnce()
    hidden.mockReturnValue(false)
    document.dispatchEvent(new Event('visibilitychange'))
    await vi.waitFor(() => expect(locks).toHaveLength(2))
    v.pause()
    await vi.waitFor(() => expect(locks[1].release).toHaveBeenCalledOnce())
    window.dispatchEvent(new Event('pageshow'))
    expect(request).toHaveBeenCalledTimes(2)
    await v.play()
    await vi.waitFor(() => expect(locks).toHaveLength(3))
  } finally {
    w.unmount()
    Reflect.deleteProperty(navigator, 'wakeLock')
  }
  expect(locks[2].release).toHaveBeenCalledOnce()
})

it('releases a late screen lock when the page has already left the foreground', async () => {
  const lock = { release: vi.fn(async () => {}) }
  let grant!: (value: typeof lock) => void
  const request = vi.fn(() => new Promise<typeof lock>(resolve => { grant = resolve }))
  const w = playWithWakeLock(request)
  try {
    await vi.waitFor(() => expect(request).toHaveBeenCalledOnce())
    window.dispatchEvent(new Event('pagehide'))
    grant(lock)
    await vi.waitFor(() => expect(lock.release).toHaveBeenCalledOnce())
  } finally {
    w.unmount()
    Reflect.deleteProperty(navigator, 'wakeLock')
  }
})

it('continues playback when the device refuses a screen lock', async () => {
  const w = playWithWakeLock(async () => { throw new DOMException('denied', 'NotAllowedError') })
  try {
    await vi.waitFor(() => expect(w.emitted('started')).toHaveLength(1))
    expect(w.emitted('error')).toBeUndefined()
    expect((w.get('video').element as HTMLVideoElement).paused).toBe(false)
  } finally {
    w.unmount()
    Reflect.deleteProperty(navigator, 'wakeLock')
  }
})

function mountBrowser(src: string, supports: (type: string) => boolean, autoPlay = true) {
  vi.stubGlobal('AVPlayer', Player)
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} })
  vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockImplementation(type => supports(type) ? 'maybe' : '')
  vi.spyOn(HTMLMediaElement.prototype, 'load').mockImplementation(() => {})
  vi.spyOn(HTMLMediaElement.prototype, 'pause').mockImplementation(() => {})
  vi.spyOn(HTMLMediaElement.prototype, 'play').mockResolvedValue(undefined)
  Player.startAudioPipeline.mockClear()
  return mount(VideoPlayer, { props: { src, autoPlay }, attachTo: document.body })
}

it.each([
  ['/proxy?do=hxq&type=hls&url=encoded', 'application/vnd.apple.mpegurl'],
  ['/api/proxy/stream?url=https%3A%2F%2Fmedia.example%2Fshow.m3u8%3Fv%3D2', 'application/x-mpegURL'],
  ['/api/library/stream?path=film.MP4', 'video/mp4'],
  ['/api/library/stream?lib=pan&path=film.mkv&type=m3u8', 'application/vnd.apple.mpegurl'],
  ['/movie.webm', 'video/webm'],
])('plays %s in the visible native element when supported', async (src, type) => {
  const w = mountBrowser(src, mime => mime.toLowerCase() === type.toLowerCase())
  try {
    await w.vm.$nextTick()
    const v = w.get('video')
    expect(v.attributes('src')).toBe(src)
    expect(v.isVisible()).toBe(true)
    expect(Player.startAudioPipeline).not.toHaveBeenCalled()
  } finally { w.unmount() }
})

it.each([3, 4])('hands native error %i to libmedia once, keeping the URL and position', async code => {
  const src = '/movie.mp4?version=2'
  const w = mountBrowser(src, () => true)
  try {
    const v = w.get('video').element as HTMLVideoElement
    Object.defineProperty(v, 'duration', { configurable: true, value: 120 })
    v.dispatchEvent(new Event('loadedmetadata'))
    v.dispatchEvent(new Event('play'))
    v.dispatchEvent(new Event('playing'))
    v.currentTime = 42
    Object.defineProperty(v, 'error', { configurable: true, value: { code } })
    v.dispatchEvent(new Event('error'))
    v.dispatchEvent(new Event('error'))
    expect(w.emitted('error')).toBeUndefined()
    await vi.waitFor(() => expect(Player.startAudioPipeline).toHaveBeenCalledOnce())
    const p = Player.latest
    await vi.waitFor(() => expect(p.seek).toHaveBeenCalledWith(BigInt(42000)))
    expect(p.load).toHaveBeenCalledWith(new URL(src, location.href).href, expect.objectContaining({ ext: 'mp4' }))
    expect((p.options.checkUseMSE as () => boolean)()).toBe(true)
    expect(v.getAttribute('src')).toBeNull()
    expect(w.get('video').isVisible()).toBe(false)
    expect(w.emitted('started')).toHaveLength(1)
    await w.setProps({ src: '/next.mp4' })
    expect(p.destroy).toHaveBeenCalledOnce()
    expect(w.get('video').isVisible()).toBe(true)
    expect(v.getAttribute('src')).toBe('/next.mp4')
    p.events.get('error')?.()
    expect(w.emitted('error')).toBeUndefined()
  } finally { w.unmount() }
})

it('leaves native network errors to normal line recovery', async () => {
  const w = mountBrowser('/movie.mp4', () => true)
  try {
    const v = w.get('video').element
    Object.defineProperty(v, 'error', { value: { code: 2 } })
    v.dispatchEvent(new Event('error'))
    expect(w.emitted('error')).toHaveLength(1)
    expect(Player.startAudioPipeline).not.toHaveBeenCalled()
  } finally { w.unmount() }
})

it('keeps the screen awake for inline native HLS and stops when the source is cleared', async () => {
  const release = vi.fn(async () => {})
  const request = vi.fn(async () => ({ released: false, release }))
  Object.defineProperty(navigator, 'wakeLock', { configurable: true, value: { request } })
  const w = mountBrowser('/inline.m3u8', () => true)
  try {
    const v = w.get('video').element
    v.dispatchEvent(new Event('play'))
    v.dispatchEvent(new Event('playing'))
    await vi.waitFor(() => expect(request).toHaveBeenCalledWith('screen'))
    expect(Player.startAudioPipeline).not.toHaveBeenCalled()
    await w.setProps({ src: '' })
    expect(v.hasAttribute('src')).toBe(false)
    await vi.waitFor(() => expect(release).toHaveBeenCalledOnce())
  } finally {
    w.unmount()
    Reflect.deleteProperty(navigator, 'wakeLock')
  }
})

it('switches to libmedia if native playback advances with no video track', async () => {
  vi.useFakeTimers()
  const w = mountBrowser('/movie.mp4', () => true)
  try {
    const v = w.get('video').element as HTMLVideoElement
    Object.defineProperties(v, {
      readyState: { configurable: true, value: 3 },
      paused: { configurable: true, value: false },
      duration: { configurable: true, value: 120 },
    })
    v.dispatchEvent(new Event('loadedmetadata'))
    v.dispatchEvent(new Event('play'))
    v.dispatchEvent(new Event('playing'))
    for (const position of [2, 3, 4]) {
      v.currentTime = position
      await vi.advanceTimersByTimeAsync(position === 2 ? 1500 : 1200)
    }
    expect(Player.startAudioPipeline).toHaveBeenCalledOnce()
    expect(Player.latest.seek).toHaveBeenCalledWith(BigInt(4000))
    expect(w.emitted('no-video')).toBeUndefined()
  } finally {
    w.unmount()
    vi.useRealTimers()
  }
})

it.each(['NotAllowedError', 'NotSupportedError'])('handles native play() rejection %s', async name => {
  const w = mountBrowser('/movie.mp4', () => true)
  try {
    const v = w.get('video').element as HTMLVideoElement
    vi.mocked(v.play).mockRejectedValueOnce(new DOMException('play', name))
    Object.defineProperty(v, 'duration', { configurable: true, value: 120 })
    v.dispatchEvent(new Event('loadedmetadata'))
    await w.vm.$nextTick()
    if (name === 'NotSupportedError') {
      await vi.waitFor(() => expect(Player.startAudioPipeline).toHaveBeenCalledOnce())
      expect(Player.latest.play).toHaveBeenCalledOnce()
    } else {
      expect(Player.startAudioPipeline).not.toHaveBeenCalled()
      expect(v.getAttribute('src')).toBe('/movie.mp4')
    }
    expect(w.emitted('error')).toBeUndefined()
  } finally { w.unmount() }
})
