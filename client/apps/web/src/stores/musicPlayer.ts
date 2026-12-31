import { reactive } from 'vue'
import {
  addHistory,
  fetchLyrics,
  fetchOnlineMeta,
  musicStreamUrl,
  onlineResolve,
  saveLyrics,
  speakerControl,
  speakerPlay,
  speakerStatus,
  type MusicTrack,
  type SpeakerDevice,
} from '@/api/music'

export interface PlayableTrack extends MusicTrack {
  /** 在线曲目解析后的播放地址 / 本地曲目直接 streamUrl */
  resolvedUrl?: string
  resolvedExt?: string
  lyricText?: string
  lyricSource?: string
  online?: boolean
}

export type OutputState = 'idle' | 'connecting' | 'playing' | 'paused' | 'stopped' | 'error'

export const musicPlayer = reactive({
  current: null as PlayableTrack | null,
  queue: [] as PlayableTrack[],
  index: -1,
  playing: false,
  loading: false,
  positionMs: 0,
  durationMs: 0,
  volume: 1,
  muted: false,
  repeat: 'off' as 'off' | 'one' | 'all',
  shuffle: false,
  error: '',
  ready: false,
  lyricLoading: false,
  /** null = 本机播放；否则把播放输出路由到所选音响 */
  output: null as SpeakerDevice | null,
  outputState: 'idle' as OutputState,
  playbackRate: 1,
  sleepEndsAt: 0,
  sleepRemainingMs: 0,
})

let audio: HTMLAudioElement | null = null
let loadingToken = 0
let lastHistoryAt = 0
let lastPersist = 0
/** 后台/原生页盖上来时正在播：回前台要续上（对齐 VideoPlayer 的暂停-恢复意图） */
let bgResumeWanted = false
let bgResumePos = 0
let lastAudioPlayingAt = 0
let userPausedAt = 0
let bgHooksInstalled = false
let remotePollTimer: ReturnType<typeof setInterval> | null = null
let remotePollBusy = false
let remoteTickAt = 0
let remotePlayStartedAt = 0
let remoteEndNotifiedFor = ''
let remoteObservedPlaying = false
let remoteVolumeTimer: ReturnType<typeof setTimeout> | null = null
/** 小爱语音指令执行期间暂停远端状态轮询，避免后端打断小爱时把 Meow 播放误判为已结束而自动切歌。 */
let voiceHold = false
let fadeTimer: ReturnType<typeof setInterval> | null = null
let pauseFadeTimer: ReturnType<typeof setTimeout> | null = null
let sleepTick: ReturnType<typeof setInterval> | null = null

function stopAudioFade() {
  if (fadeTimer) {
    clearInterval(fadeTimer)
    fadeTimer = null
  }
}

/** 本机音频淡入：从当前音量滑到目标音量，减少起播爆音与突兀感。 */
function fadeAudioTo(target: number, ms = 260) {
  stopAudioFade()
  if (!audio) return
  const from = audio.volume
  const to = Math.max(0, Math.min(1, target))
  const steps = Math.max(1, Math.round(ms / 30))
  let i = 0
  fadeTimer = setInterval(() => {
    i++
    if (!audio) {
      stopAudioFade()
      return
    }
    audio.volume = Math.max(0, Math.min(1, from + ((to - from) * i) / steps))
    if (i >= steps) stopAudioFade()
  }, 30)
}

async function finishSleepTimer() {
  if (sleepTick) {
    clearInterval(sleepTick)
    sleepTick = null
  }
  musicPlayer.sleepEndsAt = 0
  musicPlayer.sleepRemainingMs = 0
  if (musicPlayer.playing) await togglePlay()
}

/** minutes=0 关闭定时；到时后停止/暂停当前播放（本机与音响输出都走同一 togglePlay）。 */
export function setSleepTimer(minutes: number) {
  if (sleepTick) {
    clearInterval(sleepTick)
    sleepTick = null
  }
  if (!minutes || minutes <= 0) {
    musicPlayer.sleepEndsAt = 0
    musicPlayer.sleepRemainingMs = 0
    return
  }
  const ms = Math.max(1, minutes) * 60000
  musicPlayer.sleepEndsAt = Date.now() + ms
  musicPlayer.sleepRemainingMs = ms
  sleepTick = setInterval(() => {
    musicPlayer.sleepRemainingMs = Math.max(0, musicPlayer.sleepEndsAt - Date.now())
    if (musicPlayer.sleepRemainingMs <= 0) void finishSleepTimer()
  }, 1000)
}

export function setPlaybackRate(rate: number) {
  const r = Math.max(0.5, Math.min(2, Number(rate) || 1))
  musicPlayer.playbackRate = r
  if (audio) audio.playbackRate = r
}

export function setVoiceHold(on: boolean) {
  voiceHold = !!on
}

function installBgHooks() {
  if (bgHooksInstalled || typeof document === 'undefined') return
  bgHooksInstalled = true
  const remember = () => {
    if (!audio || musicPlayer.output || !musicPlayer.current) return
    const recentlyPlaying = Date.now() - lastAudioPlayingAt < 3500 || (!audio.paused && !audio.ended)
    if (!recentlyPlaying) return
    if (userPausedAt && Date.now() - userPausedAt < 800) return
    bgResumeWanted = true
    bgResumePos = Math.max(audio.currentTime || 0, musicPlayer.positionMs / 1000)
  }
  const resume = () => {
    if (!bgResumeWanted || !audio || musicPlayer.output) return
    if (!audio.src || !musicPlayer.current) {
      bgResumeWanted = false
      return
    }
    if (userPausedAt && Date.now() - userPausedAt < 1500) {
      bgResumeWanted = false
      return
    }
    const target = bgResumePos
    const retry = (delay: number) => {
      window.setTimeout(() => {
        if (!bgResumeWanted || !audio || musicPlayer.output) return
        if (!audio.paused) {
          bgResumeWanted = false
          return
        }
        // 切后台被内核重置进度时拉回原位置；后台一直播的话不倒退
        if (target > 1 && audio.currentTime < target - 3) {
          try {
            audio.currentTime = target
          } catch {
            /* 元数据未就绪，下一次重试再说 */
          }
        }
        if (pauseFadeTimer) {
          clearTimeout(pauseFadeTimer)
          pauseFadeTimer = null
        }
        audio.volume = musicPlayer.volume
        void audio
          .play()
          .then(() => {
            bgResumeWanted = false
          })
          .catch(() => {})
      }, delay)
    }
    retry(80)
    retry(650)
  }
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'hidden') remember()
    else resume()
  })
  // TV 壳 onPause/onResume（mediaExclusive.__meowWebviewPause/Resume 广播）
  window.addEventListener('meow:webview-hidden', () => {
    remember()
    // 原生播放器盖上来 / 切后台：WebView 里的媒体要停，否则和 ExoPlayer 双出声
    if (bgResumeWanted && audio && !audio.paused) {
      try {
        audio.pause()
      } catch {
        /* 忽略 */
      }
    }
  })
  window.addEventListener('meow:webview-shown', resume)
}
/**
 * 后台/原生播放器盖上来时的暂停-续播意图：
 * 只有本机音频在播才记；音响输出由后端/设备自己维持。
 */

function ensureAudio(): HTMLAudioElement | null {
  if (typeof window === 'undefined') return null
  if (audio) return audio
  audio = new Audio()
  audio.preload = 'metadata'
  audio.volume = musicPlayer.volume
  audio.addEventListener('play', () => {
    if (musicPlayer.output) return
    bgResumeWanted = false
    lastAudioPlayingAt = Date.now()
    musicPlayer.playing = true
    musicPlayer.error = ''
  })
  audio.addEventListener('pause', () => {
    if (musicPlayer.output) return
    musicPlayer.playing = false
  })
  audio.addEventListener('timeupdate', () => {
    if (musicPlayer.output) return
    if (audio && !audio.paused) lastAudioPlayingAt = Date.now()
    musicPlayer.positionMs = Math.round((audio?.currentTime || 0) * 1000)
    maybePersist()
    const cur = musicPlayer.current
    if (cur && Date.now() - lastHistoryAt > 10000) {
      lastHistoryAt = Date.now()
      if (!cur.online) void addHistory(cur.id, musicPlayer.positionMs).catch(() => {})
    }
  })
  audio.addEventListener('durationchange', () => {
    if (musicPlayer.output) return
    const d = audio?.duration
    musicPlayer.durationMs = Number.isFinite(d) && d && d > 0 ? Math.round(d * 1000) : 0
  })
  audio.addEventListener('ended', () => {
    if (musicPlayer.output) return
    if (musicPlayer.repeat === 'one') {
      if (audio) {
        audio.currentTime = 0
        void audio.play().catch(() => {})
      }
      return
    }
    void nextTrack(true)
  })
  audio.addEventListener('error', () => {
    if (musicPlayer.output) return
    musicPlayer.playing = false
    musicPlayer.loading = false
    musicPlayer.error = '音频播放失败：格式不支持、文件丢失或链接已过期'
  })
  installBgHooks()
  musicPlayer.ready = true
  return audio
}

function persist() {
  try {
    if (typeof localStorage === 'undefined') return
    const cur = musicPlayer.current
    localStorage.setItem(
      'meow.music.session',
      JSON.stringify({
        current: cur,
        queue: musicPlayer.queue.slice(0, 200),
        index: musicPlayer.index,
        positionMs: musicPlayer.positionMs,
        volume: musicPlayer.volume,
        repeat: musicPlayer.repeat,
        shuffle: musicPlayer.shuffle,
        playbackRate: musicPlayer.playbackRate,
        output: musicPlayer.output,
      }),
    )
  } catch {
    /* 忽略配额/隐私模式 */
  }
}

function maybePersist() {
  const now = Date.now()
  if (now - lastPersist < 3000) return
  lastPersist = now
  persist()
}

export function restoreMusicSession() {
  if (musicPlayer.current) return
  try {
    if (typeof localStorage === 'undefined') return
    const raw = localStorage.getItem('meow.music.session')
    if (!raw) return
    const s = JSON.parse(raw) as {
      current?: PlayableTrack | null
      queue?: PlayableTrack[]
      index?: number
      positionMs?: number
      volume?: number
      repeat?: 'off' | 'one' | 'all'
      shuffle?: boolean
      playbackRate?: number
      output?: SpeakerDevice | null
    }
    if (!s || !s.current) return
    musicPlayer.queue = Array.isArray(s.queue) ? s.queue.slice(0, 200) : [s.current]
    musicPlayer.index = typeof s.index === 'number' ? s.index : Math.max(0, musicPlayer.queue.findIndex((t) => t.id === s.current?.id))
    if (musicPlayer.index < 0) musicPlayer.index = 0
    musicPlayer.current = s.current
    musicPlayer.positionMs = Math.max(0, s.positionMs || 0)
    musicPlayer.durationMs = s.current.durationMs || 0
    musicPlayer.volume = typeof s.volume === 'number' ? Math.min(1, Math.max(0, s.volume)) : 1
    musicPlayer.repeat = s.repeat === 'one' || s.repeat === 'all' ? s.repeat : 'off'
    musicPlayer.shuffle = !!s.shuffle
    musicPlayer.playbackRate = typeof s.playbackRate === 'number' ? Math.max(0.5, Math.min(2, s.playbackRate)) : 1
    // 输出设备也恢复；恢复后保持暂停，首次点播放会继续推到该音响（设备离线时可在正在播放里切回本机）。
    if (s.output && typeof s.output === 'object' && s.output.id) {
      musicPlayer.output = s.output
      musicPlayer.outputState = 'idle'
    } else {
      musicPlayer.output = null
      musicPlayer.outputState = 'idle'
    }
    // 恢复会话保持暂停、不自动抢播；首次点击播放时再加载地址
  } catch {
    /* 损坏会话忽略 */
  }
}

async function resolvePlayable(track: PlayableTrack): Promise<PlayableTrack> {
  if (track.streamUrl) {
    return { ...track, resolvedUrl: musicStreamUrl(track), online: false }
  }
  if (track.previewUrl) {
    return { ...track, resolvedUrl: track.previewUrl, online: true }
  }
  if (track.platform && track.remoteId) {
    const r = await onlineResolve(track)
    if (!r.ok || !r.url) throw new Error(r.msg || '在线播放地址解析失败')
    return {
      ...track,
      coverUrl: track.coverUrl || r.coverUrl || '',
      resolvedUrl: r.url,
      online: true,
      lyricText: r.lyric || track.lyricText || '',
      lyricSource: r.lyric ? 'online' : track.lyricSource,
      resolvedExt: r.format || 'mp3',
      streamFormat: r.format || track.streamFormat || '',
    }
  }
  throw new Error('该曲目没有可播放地址')
}

async function loadLyricsFor(track: PlayableTrack): Promise<void> {
  if (track.lyricText && (!track.online || track.coverUrl)) {
    musicPlayer.current = { ...track, lyricText: track.lyricText, lyricSource: track.lyricSource || 'online' }
    return
  }
  if (track.online && track.platform && track.remoteId) {
    const token = loadingToken
    musicPlayer.lyricLoading = true
    if (musicPlayer.current?.id === track.id && !track.lyricText) {
      musicPlayer.current = { ...musicPlayer.current, lyricText: '', lyricSource: 'none' }
    }
    try {
      const m = await fetchOnlineMeta(track)
      if (loadingToken === token && musicPlayer.current?.id === track.id) {
        const next = { ...musicPlayer.current }
        if (m.lyric && !next.lyricText) {
          next.lyricText = m.lyric
          next.lyricSource = 'online'
        }
        if (m.coverUrl && !next.coverUrl) next.coverUrl = m.coverUrl
        musicPlayer.current = next
      }
    } catch {
      /* 封面/歌词补全失败不影响播放 */
    } finally {
      if (loadingToken === token) musicPlayer.lyricLoading = false
    }
    return
  }
  if (track.online && !track.id.startsWith('tr-')) {
    musicPlayer.current = { ...track, lyricText: '', lyricSource: 'none' }
    return
  }
  try {
    const r = await fetchLyrics(track.id)
    const text = r.text || ''
    if (musicPlayer.current?.id === track.id) {
      musicPlayer.current = { ...musicPlayer.current, lyricText: text, lyricSource: r.source }
    }
    if (text) void saveLyrics(track.id, text).catch(() => {})
  } catch {
    if (musicPlayer.current?.id === track.id) {
      musicPlayer.current = { ...musicPlayer.current, lyricText: '', lyricSource: 'none' }
    }
  }
}

// ------------------------------------------------------------ 音响输出（DLNA / 小爱）

function speakerTrackPayload(track: PlayableTrack): MusicTrack {
  return {
    ...track,
    artist: (track.artists || []).join(' / '),
    online: !!track.online,
    resolvedUrl: track.resolvedUrl || '',
    resolvedExt: track.resolvedExt || track.ext || '',
  } as MusicTrack
}

function stopLocalAudio() {
  const a = audio
  if (!a) return
  bgResumeWanted = false
  try {
    a.pause()
    a.removeAttribute('src')
    a.load()
  } catch {
    /* ignore */
  }
}

function startRemotePoll() {
  if (remotePollTimer || typeof window === 'undefined') return
  remotePollTimer = window.setInterval(() => {
    void pollRemote()
  }, 1500)
}

function stopRemotePoll() {
  if (remotePollTimer) {
    clearInterval(remotePollTimer)
    remotePollTimer = null
  }
  remotePollBusy = false
}

async function pollRemote() {
  if (remotePollBusy) return
  if (voiceHold) return
  const out = musicPlayer.output
  if (!out) {
    stopRemotePoll()
    return
  }
  remotePollBusy = true
  try {
    const r = await speakerStatus(out)
    if (!musicPlayer.output || musicPlayer.output.id !== out.id) return
    if (!r.ok) return
    const now = Date.now()
    const prev = remoteTickAt || now
    // 音量以音响为准（用户用遥控器/语音/本机旋钮改过时同步回 UI）；正在拖动音量条时不覆盖。
    if (typeof r.volume === 'number' && !remoteVolumeTimer) {
      const v = Math.max(0, Math.min(1, r.volume / 100))
      if (Math.abs(v - musicPlayer.volume) > 0.01) musicPlayer.volume = v
    }
    const hasDevicePos =
      out.provider === 'dlna' && typeof r.position === 'number' && r.position >= 0 && typeof r.duration === 'number' && r.duration > 0
    if (hasDevicePos) {
      musicPlayer.positionMs = Math.round((r.position as number) * 1000)
      musicPlayer.durationMs = Math.round((r.duration as number) * 1000)
    } else if (musicPlayer.playing) {
      musicPlayer.positionMs += Math.max(0, now - prev)
    }
    remoteTickAt = now

    const startedFor = now - remotePlayStartedAt
    if (out.provider === 'dlna') {
      if (r.state === 'playing') {
        remoteObservedPlaying = true
        musicPlayer.outputState = 'playing'
      } else if (r.state === 'paused') {
        musicPlayer.outputState = 'paused'
      } else if (r.state === 'buffering') {
        musicPlayer.outputState = 'connecting'
      } else if (r.state === 'stopped' && musicPlayer.playing) {
        if (remoteObservedPlaying && startedFor > 2500) {
          void handleRemoteEnded()
          return
        }
        if (!remoteObservedPlaying && startedFor > 10000) {
          musicPlayer.playing = false
          musicPlayer.outputState = 'error'
          musicPlayer.error = 'DLNA 音响没有开始播放，请确认设备在线且与本机处于同一 Wi-Fi'
          return
        }
      }
      if (!remoteObservedPlaying && startedFor > 10000) {
        musicPlayer.playing = false
        musicPlayer.outputState = 'error'
        musicPlayer.error = 'DLNA 音响没有响应播放请求，请重新扫描设备后再试'
        return
      }
    } else {
      if (r.state === 'playing') {
        remoteObservedPlaying = true
        if (!musicPlayer.playing) {
          musicPlayer.playing = true
          remoteTickAt = now
          remotePlayStartedAt = now
        }
        musicPlayer.outputState = 'playing'
      } else if (r.state === 'paused') {
        // 小爱只有 0/1 两态：在确实起播过之后变为 0，可能是暂停或播完；暂停时同步 UI。
        if (remoteObservedPlaying && musicPlayer.playing && musicPlayer.positionMs < Math.max(0, musicPlayer.durationMs - 1000)) {
          musicPlayer.playing = false
          musicPlayer.outputState = 'paused'
        }
      }
      if (!remoteObservedPlaying && startedFor > 12000) {
        musicPlayer.playing = false
        musicPlayer.outputState = 'error'
        musicPlayer.error = '小爱音箱没有开始播放，请确认设备在线且能访问本机局域网地址'
        return
      }
    }
    const dur = musicPlayer.durationMs
    if (musicPlayer.playing && dur > 0 && musicPlayer.positionMs >= dur - 600) {
      void handleRemoteEnded()
    }
  } catch {
    /* 单次轮询失败忽略，下一次继续 */
  } finally {
    remotePollBusy = false
  }
}

async function handleRemoteEnded() {
  const cur = musicPlayer.current
  if (!cur || !musicPlayer.output) return
  if (remoteEndNotifiedFor === cur.id) return
  remoteEndNotifiedFor = cur.id
  if (musicPlayer.repeat === 'one') {
    await playTrack(cur)
    return
  }
  await nextTrack(true)
}

async function playOnRemote(out: SpeakerDevice, playable: PlayableTrack, token: number) {
  musicPlayer.loading = true
  musicPlayer.outputState = 'connecting'
  const r = await speakerPlay(out, speakerTrackPayload(playable))
  if (token !== loadingToken) return
  if (!r.ok) throw new Error(r.msg || '音响播放失败')
  musicPlayer.loading = false
  musicPlayer.playing = true
  musicPlayer.outputState = 'playing'
  musicPlayer.positionMs = 0
  remoteTickAt = Date.now()
  remotePlayStartedAt = Date.now()
  remoteEndNotifiedFor = ''
  remoteObservedPlaying = false
  startRemotePoll()
}

/**
 * 切换播放输出：传 null 回本机；传音响设备则把当前曲目推过去。
 * 只切设备不会打断当前正在进行的本地播放（停本机 → 推音响）。
 */
export async function setOutput(device: SpeakerDevice | null, opts: { attachOnly?: boolean } = {}) {
  const attachOnly = !!opts.attachOnly
  const prev = musicPlayer.output
  const same = (prev?.provider || '') === (device?.provider || '') && (prev?.id || '') === (device?.id || '')
  if (same) {
    if (attachOnly) return
    return
  }
  const cur = musicPlayer.current
  const wasPlaying = musicPlayer.playing
  const pos = musicPlayer.positionMs
  musicPlayer.output = device
  musicPlayer.outputState = device ? 'connecting' : 'idle'
  musicPlayer.error = ''
  remoteEndNotifiedFor = ''
  remoteObservedPlaying = false
  persist()
  if (prev && (!device || prev.id !== device.id)) {
    void speakerControl(prev, 'stop').catch(() => {})
  }
  if (remoteVolumeTimer) {
    clearTimeout(remoteVolumeTimer)
    remoteVolumeTimer = null
  }
  if (!device) {
    stopRemotePoll()
    musicPlayer.loading = false
    const a = ensureAudio()
    if (!cur || !a) {
      musicPlayer.playing = false
      return
    }
    const token = ++loadingToken
    musicPlayer.loading = true
    try {
      const playable = await resolvePlayable(cur)
      if (token !== loadingToken) return
      musicPlayer.current = playable
      a.src = playable.resolvedUrl || musicStreamUrl(playable)
      a.load()
      const dur = Number.isFinite(a.duration) && a.duration > 0 ? a.duration : (playable.durationMs || 0) / 1000
      const sec = Math.max(0, Math.min(dur || pos / 1000, pos / 1000))
      try {
        a.currentTime = sec
      } catch {
        /* metadata 未就绪时忽略 */
      }
      musicPlayer.loading = false
      musicPlayer.positionMs = Math.round(sec * 1000)
      if (wasPlaying) {
        await a.play()
        musicPlayer.playing = true
      } else {
        musicPlayer.playing = false
      }
    } catch (e) {
      musicPlayer.loading = false
      musicPlayer.playing = false
      musicPlayer.error = e instanceof Error ? e.message : String(e)
    }
    return
  }

  // 切到音响：停掉本机音频，避免双声道同时响
  stopLocalAudio()
  stopRemotePoll()
  musicPlayer.playing = false
  if (attachOnly) {
    // 只把输出设备挂到目标音响，不重推当前曲目；调用方随后会 playTrack 新曲目（语音点歌）。
    musicPlayer.loading = false
    musicPlayer.outputState = 'idle'
    return
  }
  if (!cur || !wasPlaying) {
    musicPlayer.loading = false
    musicPlayer.outputState = 'idle'
    return
  }
  const token = ++loadingToken
  musicPlayer.loading = true
  try {
    const playable = token === loadingToken ? await resolvePlayable(cur) : cur
    if (token !== loadingToken) return
    await playOnRemote(device, playable, token)
    if (token !== loadingToken) return
    musicPlayer.current = playable
    musicPlayer.durationMs = playable.durationMs || musicPlayer.durationMs || 0
    musicPlayer.positionMs = pos > 500 ? pos : 0
    if (pos > 500 && device.provider === 'dlna') {
      void speakerControl(device, 'seek', { seconds: Math.round(pos / 1000) }).catch(() => {})
    } else if (pos > 500 && device.provider === 'xiaomi') {
      musicPlayer.positionMs = 0
    }
    if (!playable.online) void addHistory(playable.id, 0).catch(() => {})
    persist()
    void loadLyricsFor(playable)
  } catch (e) {
    if (token !== loadingToken) return
    musicPlayer.loading = false
    musicPlayer.playing = false
    musicPlayer.outputState = 'error'
    musicPlayer.error = e instanceof Error ? e.message : String(e)
  }
}

// ------------------------------------------------------------ 播放控制

export async function playTrack(track: PlayableTrack, queue?: PlayableTrack[], index?: number) {
  const a = ensureAudio()
  if (!a) return
  const token = ++loadingToken
  bgResumeWanted = false
  userPausedAt = 0
  musicPlayer.error = ''
  musicPlayer.loading = true
  try {
    const playable = await resolvePlayable(track)
    if (token !== loadingToken) return
    if (queue && queue.length) {
      musicPlayer.queue = queue.map((t) => (t.id === track.id ? playable : { ...t }))
      const idx = typeof index === 'number' ? index : queue.findIndex((t) => t.id === track.id)
      musicPlayer.index = idx >= 0 ? idx : 0
    } else if (!musicPlayer.queue.some((t) => t.id === playable.id)) {
      musicPlayer.queue = [...musicPlayer.queue, playable]
      musicPlayer.index = musicPlayer.queue.length - 1
    } else {
      const idx = musicPlayer.queue.findIndex((t) => t.id === playable.id)
      musicPlayer.queue.splice(idx, 1, playable)
      musicPlayer.index = idx
    }
    musicPlayer.current = playable
    musicPlayer.positionMs = 0
    musicPlayer.durationMs = playable.durationMs || 0
    lastHistoryAt = Date.now()
    if (musicPlayer.output) {
      const out = musicPlayer.output
      stopLocalAudio()
      remoteEndNotifiedFor = ''
      remoteObservedPlaying = false
      await playOnRemote(out, playable, token)
      if (token !== loadingToken) return
      if (!playable.online) void addHistory(playable.id, 0).catch(() => {})
      persist()
      void loadLyricsFor(playable)
      return
    }
    a.src = playable.resolvedUrl || musicStreamUrl(playable)
    a.playbackRate = musicPlayer.playbackRate
    a.volume = 0
    if (pauseFadeTimer) {
      clearTimeout(pauseFadeTimer)
      pauseFadeTimer = null
    }
    a.load()
    await a.play()
    fadeAudioTo(musicPlayer.volume, 260)
    musicPlayer.playing = true
    musicPlayer.loading = false
    if (!playable.online) void addHistory(playable.id, 0).catch(() => {})
    persist()
    void loadLyricsFor(playable)
  } catch (e) {
    if (token !== loadingToken) return
    musicPlayer.loading = false
    musicPlayer.playing = false
    if (musicPlayer.output) musicPlayer.outputState = 'error'
    musicPlayer.error = e instanceof Error ? e.message : String(e)
    // 首次自动播放被浏览器拦截时仍加载歌词/封面，用户点播放后无需重新打开播放台
    if (musicPlayer.current?.id === track.id) void loadLyricsFor(musicPlayer.current)
  }
}

export async function togglePlay() {
  const a = ensureAudio()
  if (!a || !musicPlayer.current) return
  const out = musicPlayer.output
  if (out) {
    if (musicPlayer.loading) return
    if (musicPlayer.playing) {
      const prevState = musicPlayer.outputState
      musicPlayer.playing = false
      musicPlayer.outputState = 'paused'
      try {
        const r = await speakerControl(out, 'pause')
        if (!r.ok) {
          musicPlayer.playing = true
          musicPlayer.outputState = prevState
          musicPlayer.error = r.msg || '暂停音响失败'
        }
      } catch (e) {
        musicPlayer.playing = true
        musicPlayer.outputState = prevState
        musicPlayer.error = e instanceof Error ? e.message : String(e)
      }
      return
    }
    if (musicPlayer.outputState === 'paused' && musicPlayer.positionMs > 0) {
      musicPlayer.playing = true
      musicPlayer.outputState = 'playing'
      remoteTickAt = Date.now()
      remotePlayStartedAt = Date.now()
      try {
        const r = await speakerControl(out, 'resume')
        if (!r.ok) {
          musicPlayer.playing = false
          musicPlayer.outputState = 'paused'
          musicPlayer.error = r.msg || '继续播放音响失败'
        }
      } catch (e) {
        musicPlayer.playing = false
        musicPlayer.outputState = 'paused'
        musicPlayer.error = e instanceof Error ? e.message : String(e)
      }
      return
    }
    await playTrack(musicPlayer.current)
    return
  }
  if (!a.src) {
    await playTrack(musicPlayer.current)
    return
  }
  if (a.paused) {
    userPausedAt = 0
    bgResumeWanted = false
    a.playbackRate = musicPlayer.playbackRate
    a.volume = 0
    await a.play().catch((e) => {
      musicPlayer.error = e instanceof Error ? e.message : String(e)
    })
    fadeAudioTo(musicPlayer.volume, 220)
  } else {
    // 用户主动暂停：清掉后台续播意图，切后台再回来不要替用户续上
    userPausedAt = Date.now()
    bgResumeWanted = false
    stopAudioFade()
    fadeAudioTo(0, 120)
    if (pauseFadeTimer) clearTimeout(pauseFadeTimer)
    pauseFadeTimer = setTimeout(() => {
      pauseFadeTimer = null
      if (a && !a.paused) a.pause()
      if (a) a.volume = musicPlayer.volume
    }, 140)
  }
}

function nextIndex(auto: boolean): number {
  const n = musicPlayer.queue.length
  if (!n) return -1
  if (musicPlayer.shuffle && n > 1) {
    let i = musicPlayer.index
    for (let k = 0; k < 10 && i === musicPlayer.index; k++) i = Math.floor(Math.random() * n)
    return i
  }
  const i = musicPlayer.index + 1
  if (i < n) return i
  if (musicPlayer.repeat === 'all' || !auto) return 0
  return -1
}

export async function nextTrack(auto = false) {
  if (!musicPlayer.queue.length) return
  const idx = nextIndex(auto)
  if (idx < 0) {
    musicPlayer.playing = false
    if (musicPlayer.output) musicPlayer.outputState = 'stopped'
    return
  }
  await playTrack(musicPlayer.queue[idx], musicPlayer.queue, idx)
}

export async function prevTrack() {
  if (!musicPlayer.queue.length) return
  const n = musicPlayer.queue.length
  const curIdx = musicPlayer.index < 0 ? 0 : musicPlayer.index
  const idx = (curIdx - 1 + n) % n
  await playTrack(musicPlayer.queue[idx], musicPlayer.queue, idx)
}

export function seekToMs(ms: number) {
  const out = musicPlayer.output
  if (out) {
    if (out.provider === 'xiaomi') {
      musicPlayer.error = '小爱音箱暂不支持拖动进度，可切歌或暂停/继续'
      return
    }
    const dur = musicPlayer.durationMs / 1000
    const sec = Math.max(0, Math.min(dur || Number.MAX_SAFE_INTEGER, ms / 1000))
    musicPlayer.positionMs = Math.round(sec * 1000)
    remoteTickAt = Date.now()
    void speakerControl(out, 'seek', { seconds: Math.round(sec) })
      .then((r) => {
        if (!r.ok) musicPlayer.error = r.msg || '音响拖动进度失败'
      })
      .catch((e) => {
        musicPlayer.error = e instanceof Error ? e.message : String(e)
      })
    return
  }
  const a = ensureAudio()
  if (!a || !musicPlayer.current) return
  const dur = Number.isFinite(a.duration) && a.duration > 0 ? a.duration : musicPlayer.durationMs / 1000
  const sec = Math.max(0, Math.min(dur || 0, ms / 1000))
  try {
    a.currentTime = sec
  } catch {
    /* 尚未加载 metadata 时忽略 */
  }
  musicPlayer.positionMs = Math.round(sec * 1000)
}

export function setVolume(v: number) {
  const vol = Math.max(0, Math.min(1, v))
  musicPlayer.volume = vol
  const out = musicPlayer.output
  if (out) {
    if (remoteVolumeTimer) clearTimeout(remoteVolumeTimer)
    remoteVolumeTimer = setTimeout(() => {
      remoteVolumeTimer = null
      const dev = musicPlayer.output
      if (!dev) return
      void speakerControl(dev, 'volume', { volume: Math.round(musicPlayer.volume * 100) })
        .then((r) => {
          if (!r.ok) musicPlayer.error = r.msg || '音响调音量失败'
        })
        .catch((e) => {
          musicPlayer.error = e instanceof Error ? e.message : String(e)
        })
    }, 260)
  } else {
    stopAudioFade()
    const a = ensureAudio()
    if (a) a.volume = vol
  }
  persist()
}

export function setRepeat(mode: 'off' | 'one' | 'all') {
  musicPlayer.repeat = mode
  persist()
}

export function toggleShuffle() {
  musicPlayer.shuffle = !musicPlayer.shuffle
  persist()
}

export function playQueueItem(idx: number) {
  const t = musicPlayer.queue[idx]
  if (t) void playTrack(t, musicPlayer.queue, idx)
}

export function moveQueueItem(from: number, to: number) {
  const q = musicPlayer.queue
  if (from < 0 || from >= q.length || to < 0 || to >= q.length || from === to) return
  const cur = musicPlayer.current
  const [item] = q.splice(from, 1)
  if (!item) return
  q.splice(to, 0, item)
  if (cur) {
    const idx = q.indexOf(cur)
    if (idx >= 0) musicPlayer.index = idx
  }
  persist()
}

export function removeQueueItem(idx: number) {
  if (idx < 0 || idx >= musicPlayer.queue.length) return
  const removingCurrent = idx === musicPlayer.index
  musicPlayer.queue.splice(idx, 1)
  if (!musicPlayer.queue.length) {
    stopPlayer()
    return
  }
  if (removingCurrent) {
    musicPlayer.index = Math.min(idx, musicPlayer.queue.length - 1)
    musicPlayer.current = musicPlayer.queue[musicPlayer.index]
    musicPlayer.playing = false
    if (musicPlayer.output) {
      const out = musicPlayer.output
      musicPlayer.outputState = 'stopped'
      void speakerControl(out, 'stop').catch(() => {})
    } else {
      const a = ensureAudio()
      if (a) a.pause()
    }
  } else if (idx < musicPlayer.index) {
    musicPlayer.index -= 1
  }
  persist()
}

export function stopPlayer() {
  const out = musicPlayer.output
  if (out) {
    void speakerControl(out, 'stop').catch(() => {})
    stopRemotePoll()
    musicPlayer.outputState = 'idle'
  }
  const a = ensureAudio()
  if (a) {
    a.pause()
    a.removeAttribute('src')
    a.load()
  }
  musicPlayer.current = null
  musicPlayer.playing = false
  musicPlayer.positionMs = 0
  musicPlayer.durationMs = 0
  try {
    if (typeof localStorage !== 'undefined') localStorage.removeItem('meow.music.session')
  } catch {
    /* ignore */
  }
}

export function clearError() {
  musicPlayer.error = ''
}

/** KTV 房间播放端直接设置音频 URL（不走个人队列/历史） */
export function setDirectAudio(url: string, volume = 1) {
  const a = ensureAudio()
  if (!a) return
  loadingToken += 1
  musicPlayer.current = null
  musicPlayer.queue = []
  musicPlayer.index = -1
  musicPlayer.error = ''
  a.src = url
  a.volume = Math.max(0, Math.min(1, volume))
  a.load()
}

export function directAudioEl(): HTMLAudioElement | null {
  return ensureAudio()
}
