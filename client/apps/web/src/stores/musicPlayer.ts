import { reactive } from 'vue'
import {
  addHistory,
  fetchLyrics,
  fetchOnlineMeta,
  musicStreamUrl,
  onlineResolve,
  saveLyrics,
  type MusicTrack,
} from '@/api/music'

export interface PlayableTrack extends MusicTrack {
  /** 在线曲目解析后的播放地址 / 本地曲目直接 streamUrl */
  resolvedUrl?: string
  resolvedExt?: string
  lyricText?: string
  lyricSource?: string
  online?: boolean
}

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
})

let audio: HTMLAudioElement | null = null
let loadingToken = 0
let lastHistoryAt = 0
let lastPersist = 0

function ensureAudio(): HTMLAudioElement | null {
  if (typeof window === 'undefined') return null
  if (audio) return audio
  audio = new Audio()
  audio.preload = 'metadata'
  audio.volume = musicPlayer.volume
  audio.addEventListener('play', () => {
    musicPlayer.playing = true
    musicPlayer.error = ''
  })
  audio.addEventListener('pause', () => {
    musicPlayer.playing = false
  })
  audio.addEventListener('timeupdate', () => {
    musicPlayer.positionMs = Math.round((audio?.currentTime || 0) * 1000)
    maybePersist()
    const cur = musicPlayer.current
    if (cur && Date.now() - lastHistoryAt > 10000) {
      lastHistoryAt = Date.now()
      if (!cur.online) void addHistory(cur.id, musicPlayer.positionMs).catch(() => {})
    }
  })
  audio.addEventListener('durationchange', () => {
    const d = audio?.duration
    musicPlayer.durationMs = Number.isFinite(d) && d && d > 0 ? Math.round(d * 1000) : 0
  })
  audio.addEventListener('ended', () => {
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
    musicPlayer.playing = false
    musicPlayer.loading = false
    musicPlayer.error = '音频播放失败：格式不支持、文件丢失或链接已过期'
  })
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

export async function playTrack(track: PlayableTrack, queue?: PlayableTrack[], index?: number) {
  const a = ensureAudio()
  if (!a) return
  const token = ++loadingToken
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
    a.src = playable.resolvedUrl || musicStreamUrl(playable)
    a.load()
    await a.play()
    musicPlayer.playing = true
    musicPlayer.loading = false
    lastHistoryAt = Date.now()
    if (!playable.online) void addHistory(playable.id, 0).catch(() => {})
    persist()
    void loadLyricsFor(playable)
  } catch (e) {
    if (token !== loadingToken) return
    musicPlayer.loading = false
    musicPlayer.playing = false
    musicPlayer.error = e instanceof Error ? e.message : String(e)
  }
}

export function togglePlay() {
  const a = ensureAudio()
  if (!a || !musicPlayer.current) return
  if (!a.src) {
    void playTrack(musicPlayer.current)
    return
  }
  if (a.paused) {
    void a.play().catch((e) => {
      musicPlayer.error = e instanceof Error ? e.message : String(e)
    })
  } else {
    a.pause()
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
  const a = ensureAudio()
  if (a) a.volume = vol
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
    const a = ensureAudio()
    if (a) a.pause()
  } else if (idx < musicPlayer.index) {
    musicPlayer.index -= 1
  }
  persist()
}

export function stopPlayer() {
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