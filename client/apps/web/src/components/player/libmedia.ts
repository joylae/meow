const assets = '/assets/libmedia-e6e8753'

interface Player {
  on(event: string, listener: (error?: unknown) => void): void
  load(url: string, options: object): Promise<void>
  getStreams(): { codecparProxy: { codecType: number; codecId: number; width: number; height: number } }[]
  currentTime: bigint
  getDuration(): bigint
  play(options: object): Promise<void>
  pause(): Promise<void>
  resume(): Promise<void>
  isMSE(): boolean
  isSuspended(): boolean
  seek(ms: bigint): Promise<void>
  setVolume(volume: number, force: boolean): void
  setPlaybackRate(rate: number): void
  resize(width: number, height: number): void
  destroy(): Promise<void>
}

interface AVPlayer {
  new(options: object): Player
  startAudioPipeline(worker?: boolean): Promise<void>
  audioContext?: AudioContext
}

let loading: Promise<AVPlayer> | undefined
function loadPlayer() {
  const scope = window as Window & { AVPlayer?: AVPlayer }
  if (scope.AVPlayer) return Promise.resolve(scope.AVPlayer)
  return loading ??= new Promise<AVPlayer>((resolve, reject) => {
    const script = document.createElement('script')
    script.src = assets + '/avplayer.js'
    script.onload = () => scope.AVPlayer ? resolve(scope.AVPlayer) : reject()
    script.onerror = () => reject()
    document.head.append(script)
  }).catch(error => {
    loading = undefined
    throw error
  })
}

function mediaExtension(source: URL, format = '') {
  const mime = format.toLowerCase()
  if (/mpegurl|m3u8|^hls$/.test(mime)) return 'm3u8'
  if (mime.includes('dash') || mime === 'mpd') return 'mpd'
  if (mime.includes('matroska') || mime === 'mkv') return 'mkv'
  if (mime.includes('flv')) return 'flv'
  let path = source.pathname
  if (path.endsWith('/proxy') && source.searchParams.get('type')?.toLowerCase() === 'hls') return 'm3u8'
  if (path.endsWith('/api/library/stream') && source.searchParams.get('type') === 'm3u8') return 'm3u8'
  if (path.endsWith('/api/library/stream')) path = source.searchParams.get('path') || path
  if (path.endsWith('/api/proxy/stream')) path = source.searchParams.get('url') || path
  const ext = path.split(/[?#]/, 1)[0].match(/\.([a-z0-9]+)$/i)?.[1].toLowerCase()
  if ((!ext || ext === 'php') && /\.m3u8(?:[?&#]|$)/i.test(path)) return 'm3u8'
  return ext
}

export function canPlayVodNatively(v: HTMLVideoElement, url: string, format = '') {
  let ext: string | undefined
  try {
    ext = mediaExtension(new URL(url, location.href), format)
  } catch {
    return false
  }
  if (ext === 'm3u8' || ext === 'm3u') {
    return !!(v.canPlayType('application/vnd.apple.mpegurl') || v.canPlayType('application/x-mpegURL'))
  }
  if (ext === 'mkv' || ext === 'mpd' || ext === 'flv') return false
  const types: Record<string, string> = {
    mp4: 'video/mp4', m4v: 'video/mp4', mov: 'video/quicktime', webm: 'video/webm',
    ogv: 'video/ogg', ts: 'video/mp2t', avi: 'video/x-msvideo', wmv: 'video/x-ms-wmv',
  }
  const mime = /^(video|audio)\//i.test(format) ? format : types[ext || format.toLowerCase()]
  return !mime || !!v.canPlayType(mime)
}

export function bindScreenLock(v: HTMLVideoElement) {
  let active = false
  let screenLock: WakeLockSentinel | undefined
  let requestingLock = false
  const needsScreen = () => active && !document.hidden

  function releaseScreen() {
    void screenLock?.release().catch(() => {})
    screenLock = undefined
  }

  async function syncScreen() {
    if (!needsScreen()) return releaseScreen()
    if (!navigator.wakeLock || requestingLock || (screenLock && !screenLock.released)) return
    requestingLock = true
    try {
      screenLock = await navigator.wakeLock.request('screen')
      if (!needsScreen()) releaseScreen()
    } catch {
      // 低电量模式可能拒绝常亮，不能因此中断播放。
    } finally {
      requestingLock = false
    }
  }

  function onPlay() {
    active = true
    void syncScreen()
  }
  function onStop() {
    active = false
    releaseScreen()
  }
  v.addEventListener('play', onPlay)
  v.addEventListener('pause', onStop)
  v.addEventListener('ended', onStop)
  v.addEventListener('error', onStop)
  document.addEventListener('visibilitychange', syncScreen)
  window.addEventListener('pagehide', releaseScreen)
  window.addEventListener('pageshow', syncScreen)
  return () => {
    onStop()
    v.removeEventListener('play', onPlay)
    v.removeEventListener('pause', onStop)
    v.removeEventListener('ended', onStop)
    v.removeEventListener('error', onStop)
    document.removeEventListener('visibilitychange', syncScreen)
    window.removeEventListener('pagehide', releaseScreen)
    window.removeEventListener('pageshow', syncScreen)
  }
}

export function attachVod(v: HTMLVideoElement, host: HTMLDivElement, url: string, format: string | undefined,
  onError: (message: string) => void, hint: (message: string) => void,
  retry?: { paused: boolean; position: number }): () => void {
  // MSE 会再创建一个 video。隔离它的播放事件，避免页面的媒体互斥逻辑暂停同一播放器。
  const root = host.shadowRoot ?? host.attachShadow({ mode: 'open' })
  const container = document.createElement('div')
  container.style.cssText = 'position:relative;width:100%;height:100%'
  root.replaceChildren(container)
  let player: Player | undefined
  let disposed = false
  let paused = retry?.paused ?? true
  let selectedMSE = false
  let releaseFallback: (() => void) | undefined
  let ended = false
  let started = false
  let ready = false
  let audio = false
  let needsGesture = false
  let duration = NaN
  let target = retry?.position || undefined
  let width = 0, height = 0
  let message = '播放器资源加载失败，请刷新重试'
  const emit = (event: string) => { if (!disposed) v.dispatchEvent(new Event(event)) }
  const volume = () => player?.setVolume(v.muted ? 0 : v.volume, true)
  const speed = () => { if (started) player?.setPlaybackRate(v.playbackRate) }
  const resize = new ResizeObserver(() => {
    if (started && container.clientWidth) player?.resize(container.clientWidth, container.clientHeight)
  })
  const fail = () => {
    if (disposed) return
    destroy()
    onError(message)
  }

  function fallback() {
    if (disposed) return
    if (retry || !selectedMSE) return fail()
    const state = { paused, position: v.currentTime }
    destroy(true)
    releaseFallback = attachVod(v, host, url, format, onError, hint, state)
  }

  function playbackError(error: unknown) {
    const name = error instanceof DOMException || error instanceof Error ? error.name : undefined
    if (name === 'NotSupportedError' || name === 'EncodingError') fallback()
    else fail()
  }

  // AVPlayer 的播放、暂停、跳转互斥。续播和连续拖动只保留最后一个目标。
  let running = false
  let busy = false

  async function sync() {
    const p = player
    if (!p || !ready || disposed || busy) return
    busy = true
    try {
      while (!disposed) {
        if (started && target !== undefined) {
          const time = target
          target = undefined
          await p.seek(BigInt(Math.round(time * 1000)))
        } else if (!paused && !running) {
          if (!started) emit('waiting')
          await p.play({ video: true, audio, subtitle: false })
          if (disposed) break
          running = started = true
          volume()
          speed()
          if (audio && !v.muted && (needsGesture || (!p.isMSE() && p.isSuspended()))) {
            paused = true
            hint('请点播放以启用声音')
          }
          if (!paused) emit('play')
        } else if (paused && running) {
          await p.pause()
          running = false
          emit('pause')
          emit('canplay')
        } else break
      }
    } catch (error) { playbackError(error) }
    finally { busy = false }
  }

  // 控制栏、历史和弹幕共用同一个媒体元素。只在当前片源存活时接管这个实例。
  const bridge: PropertyDescriptorMap = {
    duration: { get: () => duration },
    paused: { get: () => paused },
    ended: { get: () => ended },
    videoWidth: { get: () => width },
    videoHeight: { get: () => height },
    readyState: { get: () => started ? 4 : ready ? 1 : 0 },
    currentTime: {
      get: () => target ?? (started ? Number(player?.currentTime) / 1000 : 0),
      set: (time: number) => {
        if (!Number.isFinite(time)) return
        target = Math.max(0, time)
        ended = false
        void sync()
      },
    },
    play: { value: async () => {
      if (audio && player && (needsGesture || player.isSuspended())) {
        await player.resume()
        needsGesture = false
      }
      if (disposed || !paused) return
      ended = paused = false
      await sync()
    } },
    pause: { value: () => {
      if (paused) return
      paused = true
      void sync()
    } },
  }
  for (const key in bridge) bridge[key].configurable = true
  Object.defineProperties(v, bridge)
  v.addEventListener('volumechange', volume)
  v.addEventListener('ratechange', speed)
  resize.observe(container)

  async function open() {
    const AV = await loadPlayer()
    if (disposed) return
    const source = new URL(url, location.href)
    const ext = mediaExtension(source, format)
    const p = player = new AV({
      container, wasmBaseUrl: new URL(assets, location.href).href, loop: v.loop,
      // AVPlayer 在浏览器和音视频轨检查通过后才调用这里。强制 MSE 的流不能改走解码器。
      checkUseMSE: () => {
        selectedMSE = !retry
        return selectedMSE
      },
      ...(ext === 'm3u8' ? { preLoadTime: 8 } : {}),
    })
    container.addEventListener('playing', () => emit('playing'), true)
    container.addEventListener('waiting', () => emit('waiting'), true)
    container.addEventListener('error', event => {
      const code = event.target instanceof HTMLMediaElement ? event.target.error?.code : undefined
      if (code === 3 || code === 4) fallback()
      else fail()
    }, true)
    container.addEventListener('webkitbeginfullscreen', () => emit('webkitbeginfullscreen'), true)
    container.addEventListener('webkitendfullscreen', () => emit('webkitendfullscreen'), true)
    p.on('resume', () => { needsGesture = true })
    volume()
    p.on('error', playbackError)
    p.on('timeout', fail)
    p.on('time', () => emit('timeupdate'))
    p.on('firstVideoRendered', () => emit('playing'))
    p.on('seeking', () => emit('seeking'))
    p.on('seeked', () => emit('seeked'))
    p.on('ended', () => {
      running = false
      ended = paused = true
      emit('ended')
    })
    message = '无法打开片源，请稍后重试或更换线路'
    const pipeline = AV.startAudioPipeline()
    void AV.audioContext?.resume().catch(() => {})
    await Promise.all([pipeline, p.load(source.href, {
      ext,
      ioLoaderOptions: { preload: 64 * 1024 * 1024 },
      http: { credentials: 'omit', referrerPolicy: 'no-referrer' },
    })])
    if (disposed) return
    const tracks = p.getStreams().map(s => s.codecparProxy)
    const video = tracks.find(t => t.codecType === 0)
    if (!video) {
      message = '片源中没有可播放的视频轨'
      return fail()
    }
    width = video.width
    height = video.height
    audio = tracks.some(t => t.codecType === 1)
    duration = Number(p.getDuration()) / 1000
    message = '当前设备无法播放此片源，请更换线路或使用外部播放器'
    ready = true
    if (!retry) emit('loadedmetadata')
    void sync()
  }

  async function release(p: Player) {
    // MSE 的取包循环和销毁分属不同线程。先停循环，避免读包途中关闭 IPC。
    try {
      if (running && p.isMSE()) await p.pause()
    } finally {
      await p.destroy()
    }
  }

  function destroy(replacing = false) {
    if (disposed) return
    if (running && !replacing) {
      paused = true
      emit('pause')
    }
    disposed = true
    resize.disconnect()
    v.removeEventListener('volumechange', volume)
    v.removeEventListener('ratechange', speed)
    for (const key in bridge) Reflect.deleteProperty(v, key)
    container.remove()
    if (player) void release(player).catch(() => {})
  }
  void open().catch(fail)
  return () => releaseFallback ? releaseFallback() : destroy()
}
