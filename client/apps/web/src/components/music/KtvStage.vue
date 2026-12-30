<script setup lang="ts">
/**
 * TV/大屏 KTV 房间舞台：
 * - 创建/恢复房间，调用 TV 原生 LAN 桥（如果存在）拿手机可达地址
 * - 轮询房间快照，应用宿主的播放意图（播放/暂停/seek/原伴唱/音量）
 * - 播放端只负责实际播放与回报进度；队列由宿主权威维护
 * - 手机遥控页由宿主 `/ktv/remote` 提供，二维码用本地生成 SVG
 */
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import QRCode from 'qrcode'
import { apiBase, tauriInvoke } from '@/api'
import { isDesktopShell } from '@/api/appUpdate'
import {
  buildRemoteUrl,
  closeKtvRoom,
  createKtvRoom,
  getKtvRoom,
  ktvCommand,
  type KtvDanmaku,
  type KtvRoom,
  type KtvQueueEntry,
} from '@/api/ktv'
import { fetchLyrics, fetchTrack, musicStreamUrl, onlineResolve, type MusicTrack } from '@/api/music'
import { isTvShell } from '@/compat/shell'
import { findActiveLineIndex, formatTime, parseLyrics, type LyricLine } from '@/utils/lyrics'

const SESSION_KEY = 'meow.ktv.host'

const room = ref<KtvRoom | null>(null)
const playerToken = ref('')
const roomName = ref('Meow KTV 房间')
const busy = ref(false)
const error = ref('')
const toastMsg = ref('')
const remoteBase = ref('')
const remoteUrl = ref('')
const qrSvg = ref('')
const notesSeenAt = ref(0)

const audioEl = ref<HTMLAudioElement | null>(null)
const videoEl = ref<HTMLVideoElement | null>(null)
const mediaKind = ref<'audio' | 'mv'>('audio')
const currentEntryId = ref('')
const currentDetail = ref<MusicTrack | null>(null)
const originalTrack = ref<MusicTrack | null>(null)
const accompanimentTrack = ref<MusicTrack | null>(null)
const appliedVocal = ref<'original' | 'accompaniment'>('original')
const lyrics = ref<LyricLine[]>([])
const activeLine = ref(-1)
const positionMs = ref(0)
const durationMs = ref(0)
const needsTap = ref(false)
const mediaError = ref('')
const uploading = ref(false)
const stageEl = ref<HTMLElement | null>(null)
const fullscreen = ref(typeof document !== 'undefined' && !!document.fullscreenElement)
const pseudoFs = ref(false)
const isFullscreen = computed(() => fullscreen.value || pseudoFs.value)
const danmakuEnabled = ref(true)

interface ActiveDanmaku {
  id: string
  text: string
  color: string
  style: 'scroll' | 'top' | 'bottom'
  size: 'normal' | 'large'
  top: number
  bottom: number
  distance: number
  duration: number
}

const activeDanmaku = ref<ActiveDanmaku[]>([])
const DM_LANES: { scroll: number; top: number; bottom: number } = { scroll: 5, top: 2, bottom: 2 }
const dmFreeAt: Record<string, number[]> = {
  scroll: new Array<number>(DM_LANES.scroll).fill(0),
  top: new Array<number>(DM_LANES.top).fill(0),
  bottom: new Array<number>(DM_LANES.bottom).fill(0),
}
const dmTimers: Record<string, number> = {}
const dmAnims: Record<string, Animation> = {}
let pendingDanmaku: KtvDanmaku[] = []
let danmakuPumpTimer: number | undefined
let danmakuRoomId = ''
let danmakuSeenSeq = 0
let danmakuBootstrapped = false

let pollFails = 0
let pollBusy = false
let pollTimer: number | undefined
let reportTimer: number | undefined
let toastTimer: number | undefined
let lastSeekNonce = -1
let lastReportAt = 0
let loadToken = 0
let dashPlayer: any = null
let dashLoadToken = 0

const isMv = computed(() => mediaKind.value === 'mv')
const current = computed(() => room.value?.current || null)
const queue = computed(() => room.value?.queue || [])
const playing = computed(() => room.value?.playback?.state === 'playing' && !needsTap.value && !mediaError.value)
const progressPct = computed(() => (durationMs.value > 0 ? Math.min(100, (positionMs.value / durationMs.value) * 100) : 0))
const vocalMode = computed(() => appliedVocal.value)
const canAccompaniment = computed(() => !!accompanimentTrack.value?.id)
const lyricLines = computed(() => {
  if (!lyrics.value.length) return []
  if (activeLine.value < 0) return lyrics.value.slice(0, 3)
  return lyrics.value.slice(activeLine.value, activeLine.value + 4)
})
const roomCode = computed(() => room.value?.code || '')

function toast(msg: string) {
  toastMsg.value = msg
  if (toastTimer) window.clearTimeout(toastTimer)
  toastTimer = window.setTimeout(() => {
    toastMsg.value = ''
  }, 2800)
}

function mediaEl(): HTMLAudioElement | HTMLVideoElement | null {
  return mediaKind.value === 'mv' ? videoEl.value : audioEl.value
}

function reportState(stateOverride?: string) {
  const r = room.value
  const t = playerToken.value
  if (!r || !t) return
  const a = mediaEl()
  const actual = stateOverride || (a && !a.paused ? 'playing' : a && a.currentTime > 0 && a.ended ? 'ended' : 'paused')
  if (!stateOverride && !current.value) return
  lastReportAt = Date.now()
  void ktvCommand(r.id, t, 'state', {
    state: actual,
    entryId: current.value?.id || '',
    positionMs: Math.round((a?.currentTime || 0) * 1000),
    durationMs: Number.isFinite(a?.duration) && a?.duration ? Math.round(a!.duration * 1000) : durationMs.value,
    vocalMode: appliedVocal.value,
  }).catch(() => {})
}

function onMediaTime() {
  const a = mediaEl()
  if (!a) return
  positionMs.value = Math.round((a.currentTime || 0) * 1000)
  if (Number.isFinite(a.duration) && a.duration > 0) durationMs.value = Math.round(a.duration * 1000)
  if (lyrics.value.length) activeLine.value = findActiveLineIndex(lyrics.value, positionMs.value)
  if (room.value && current.value && Date.now() - lastReportAt > 1500) reportState()
}

function onLoadedMeta() {
  const a = mediaEl()
  if (!a) return
  if (Number.isFinite(a.duration) && a.duration > 0) durationMs.value = Math.round(a.duration * 1000)
  needsTap.value = false
}

function onMediaPlaying() {
  needsTap.value = false
  mediaError.value = ''
  reportState('playing')
}

function onMediaPaused() {
  if (mediaError.value || needsTap.value) return
  if (room.value?.playback?.state === 'paused') reportState('paused')
}

function onMediaEnded() {
  reportState('ended')
}

function onMediaError() {
  mediaError.value = '媒体加载失败：格式不支持或文件不可访问'
  needsTap.value = false
  reportState('paused')
}

function onUserTapPlay() {
  const a = mediaEl()
  if (!a) return
  needsTap.value = false
  void a.play().catch((e) => {
    mediaError.value = e instanceof Error ? e.message : '播放失败'
  })
}

async function loadLyricsFor(track: MusicTrack | null) {
  if (!track) {
    lyrics.value = []
    activeLine.value = -1
    return
  }
  try {
    const r = await fetchLyrics(track.id)
    const parsed = parseLyrics(r.text || '')
    lyrics.value = parsed.lines
    activeLine.value = findActiveLineIndex(parsed.lines, positionMs.value)
  } catch {
    lyrics.value = []
    activeLine.value = -1
  }
}

function destroyDash() {
  dashLoadToken += 1
  const p = dashPlayer
  dashPlayer = null
  if (p) {
    try {
      p.reset()
    } catch {
      /* ignore */
    }
  }
}

function stopMedia() {
  destroyDash()
  for (const el of [audioEl.value, videoEl.value]) {
    if (!el) continue
    try {
      el.pause()
      el.removeAttribute('src')
      el.load()
    } catch {
      /* ignore */
    }
  }
  positionMs.value = 0
  durationMs.value = 0
  activeLine.value = -1
  lyrics.value = []
  needsTap.value = false
  mediaError.value = ''
}

function pickMediaTrack(mode: 'original' | 'accompaniment'): MusicTrack | null {
  if (mode === 'accompaniment' && accompanimentTrack.value) return accompanimentTrack.value
  return originalTrack.value || currentDetail.value
}

async function setMediaSource(mode: 'original' | 'accompaniment', startAtMs = 0, autoplay = true) {
  const track = pickMediaTrack(mode)
  if (!track) return
  const url = musicStreamUrl(track)
  const isDash = track.streamFormat === 'dash' || /type=mpd|[?&]type=mpd|\.mpd(?:[?#]|$)/i.test(url)
  appliedVocal.value = mode
  const kind = track.mediaKind === 'mv' ? 'mv' : 'audio'
  mediaKind.value = kind
  destroyDash()
  await nextTick()
  const target = kind === 'mv' ? videoEl.value : audioEl.value
  if (!target) return
  const token = ++dashLoadToken
  target.volume = Math.max(0, Math.min(1, room.value?.playback?.volume ?? 1))
  needsTap.value = false
  mediaError.value = ''
  if (isDash) {
    try {
      const mod = await import('dashjs')
      if (token !== dashLoadToken) return
      const dashjs: any = (mod as any).default || mod
      const player = dashjs.MediaPlayer().create()
      dashPlayer = player
      player.on('error', () => {
        mediaError.value = '视频流加载失败：格式或网络不可用'
      })
      if (startAtMs > 0) {
        const seekOnce = () => {
          try {
            player.seek(startAtMs / 1000)
            target.currentTime = startAtMs / 1000
          } catch {
            /* ignore */
          }
        }
        player.on('playbackMetaDataLoaded', seekOnce)
      }
      player.initialize(target, url, autoplay)
      if (!autoplay) target.pause()
      return
    } catch (e) {
      needsTap.value = true
      mediaError.value = `视频播放器初始化失败：${e instanceof Error ? e.message : String(e)}`
      return
    }
  }
  target.src = url
  target.currentTime = 0
  target.load()
  if (startAtMs > 0) {
    const restore = () => {
      try {
        target.currentTime = startAtMs / 1000
      } catch {
        /* ignore */
      }
      target.removeEventListener('loadedmetadata', restore)
    }
    target.addEventListener('loadedmetadata', restore)
  }
  if (autoplay) {
    try {
      await target.play()
    } catch {
      needsTap.value = true
    }
  }
}

async function loadEntry(entry: KtvQueueEntry | null) {
  const token = ++loadToken
  if (!entry) {
    currentEntryId.value = ''
    currentDetail.value = null
    originalTrack.value = null
    accompanimentTrack.value = null
    stopMedia()
    return
  }
  currentEntryId.value = entry.id
  stopMedia()
  mediaError.value = ''
  if (entry.online && entry.online.platform && entry.online.remoteId) {
    const o = entry.online
    const kind = o.mediaKind === 'mv' ? 'mv' : 'audio'
    try {
      const r = await onlineResolve({
        id: entry.trackId,
        title: entry.title,
        artists: entry.artists || [],
        platform: o.platform,
        remoteId: o.remoteId,
        album: o.album || '',
        coverUrl: o.coverUrl || '',
        previewUrl: o.previewUrl || '',
        mediaKind: kind,
        sourceLabel: o.sourceLabel || '',
        extra: o.extra || {},
      })
      if (token !== loadToken) return
      if (!r.ok || !r.url) {
        mediaError.value = `在线曲目解析失败：${r.msg || '请检查洛雪源或网络'}`
        toast(mediaError.value)
        return
      }
      const pseudo: MusicTrack = {
        id: entry.trackId,
        title: entry.title,
        artists: entry.artists || [],
        mediaKind: kind,
        streamUrl: r.url,
        streamFormat: r.format || '',
        online: true,
        sourceLabel: o.sourceLabel || (o.platform === 'bili' ? 'B站视频' : '在线源'),
        hasLyrics: !!r.lyric,
        lyricText: r.lyric || '',
        ktv: { mediaKind: kind, vocalMode: 'mixed' },
      }
      currentDetail.value = pseudo
      originalTrack.value = pseudo
      accompanimentTrack.value = null
      const parsed = r.lyric ? parseLyrics(r.lyric) : { lines: [] }
      lyrics.value = parsed.lines || []
      activeLine.value = findActiveLineIndex(lyrics.value, 0)
      await setMediaSource('original', 0, true)
      if (token !== loadToken) return
    } catch (e) {
      if (token !== loadToken) return
      mediaError.value = `在线曲目解析失败：${e instanceof Error ? e.message : String(e)}`
      toast(mediaError.value)
    }
    return
  }
  const r = await fetchTrack(entry.trackId).catch(() => null)
  if (token !== loadToken) return
  const detail = r?.item || null
  if (!detail) {
    error.value = `歌曲 ${entry.title} 已不在曲库中`
    mediaError.value = `歌曲 ${entry.title} 已不在曲库中`
    toast(mediaError.value)
    return
  }
  currentDetail.value = detail
  originalTrack.value = detail
  const accId = detail.ktv?.accompanimentId || ''
  if (accId && accId !== detail.id) {
    const ar = await fetchTrack(accId).catch(() => null)
    accompanimentTrack.value = ar?.item || null
  } else {
    accompanimentTrack.value = null
  }
  if (token !== loadToken) return
  let mode: 'original' | 'accompaniment' = room.value?.playback?.vocalMode === 'accompaniment' ? 'accompaniment' : 'original'
  if (mode === 'accompaniment' && !accompanimentTrack.value) {
    mode = 'original'
    toast('该歌曲未提供伴奏音轨，已播放原唱')
  }
  await setMediaSource(mode, 0, true)
  void loadLyricsFor(pickMediaTrack(mode))
}

async function switchVocal(mode: 'original' | 'accompaniment') {
  if (mode === appliedVocal.value) return
  if (mode === 'accompaniment' && !accompanimentTrack.value) {
    toast('该歌曲未提供伴奏音轨')
    reportState()
    return
  }
  const a = mediaEl()
  const pos = Math.round((a?.currentTime || 0) * 1000)
  const wasPlaying = !!a && !a.paused
  await setMediaSource(mode, pos, wasPlaying)
  await loadLyricsFor(pickMediaTrack(mode))
  reportState(wasPlaying ? 'playing' : 'paused')
}

async function syncPlayback(r: KtvRoom) {
  const p = r.playback
  if (!p) return
  const a = mediaEl()
  if (!a || !current.value) return
  if (p.volume !== undefined && Math.abs(a.volume - p.volume) > 0.01) a.volume = Math.max(0, Math.min(1, p.volume))
  if (p.seekNonce !== lastSeekNonce) {
    lastSeekNonce = p.seekNonce
    const target = Math.max(0, p.positionMs || 0) / 1000
    if (Number.isFinite(target)) {
      try {
        a.currentTime = target
      } catch {
        /* metadata 未就绪时忽略 */
      }
    }
    if (p.state === 'playing') {
      try {
        await a.play()
        needsTap.value = false
      } catch {
        needsTap.value = true
      }
    } else if (p.state === 'paused') a.pause()
    return
  }
  if (p.vocalMode && p.vocalMode !== appliedVocal.value) {
    await switchVocal(p.vocalMode === 'accompaniment' ? 'accompaniment' : 'original')
    return
  }
  if (p.state === 'paused') {
    if (!a.paused) a.pause()
  } else if (p.state === 'playing' || p.state === 'idle') {
    if (a.paused && !needsTap.value && !mediaError.value) {
      try {
        await a.play()
      } catch {
        needsTap.value = true
      }
    }
  }
}

function clearDanmakuVisuals() {
  for (const id of Object.keys(dmTimers)) {
    window.clearTimeout(dmTimers[id])
    delete dmTimers[id]
  }
  for (const id of Object.keys(dmAnims)) {
    try {
      dmAnims[id].cancel()
    } catch {
      /* ignore */
    }
    delete dmAnims[id]
  }
  if (danmakuPumpTimer) {
    window.clearInterval(danmakuPumpTimer)
    danmakuPumpTimer = undefined
  }
  pendingDanmaku = []
  activeDanmaku.value = []
  for (const key of Object.keys(dmFreeAt)) {
    for (let i = 0; i < dmFreeAt[key].length; i++) dmFreeAt[key][i] = 0
  }
}

function resetDanmakuRuntime() {
  clearDanmakuVisuals()
  danmakuRoomId = ''
  danmakuSeenSeq = 0
  danmakuBootstrapped = false
}

function estimateDanmakuWidth(text: string, large: boolean): number {
  let w = 0
  for (const ch of Array.from(text)) {
    w += ch.charCodeAt(0) > 255 ? (large ? 30 : 24) : (large ? 17 : 13)
  }
  return w + 28
}

function ensureDanmakuPump() {
  if (danmakuPumpTimer || !pendingDanmaku.length) return
  danmakuPumpTimer = window.setInterval(() => pumpDanmaku(), 260)
}

function danmakuUsableLanes(style: 'scroll' | 'top' | 'bottom', mediaH: number): number {
  if (style === 'scroll') return mediaH >= 420 ? 5 : mediaH >= 320 ? 3 : 2
  if (style === 'bottom') return mediaH >= 380 ? 2 : 1
  return 2
}

function pumpDanmaku() {
  if (!danmakuEnabled.value) return
  if (!pendingDanmaku.length) {
    if (danmakuPumpTimer) {
      window.clearInterval(danmakuPumpTimer)
      danmakuPumpTimer = undefined
    }
    return
  }
  const now = Date.now()
  const media = document.querySelector('.ktv-media-wrap') as HTMLElement | null
  const mediaH = media?.clientHeight || 300
  const remain: KtvDanmaku[] = []
  for (const m of pendingDanmaku) {
    const style: 'scroll' | 'top' | 'bottom' = m.style === 'top' || m.style === 'bottom' ? m.style : 'scroll'
    const lanes = dmFreeAt[style]
    const usable = Math.min(lanes.length, danmakuUsableLanes(style, mediaH))
    let lane = -1
    for (let i = 0; i < usable; i++) {
      if (lanes[i] <= now) {
        lane = i
        break
      }
    }
    if (lane < 0) {
      remain.push(m)
      continue
    }
    mountDanmaku(m, style, lane, now)
  }
  pendingDanmaku = remain
  if (!pendingDanmaku.length && danmakuPumpTimer) {
    window.clearInterval(danmakuPumpTimer)
    danmakuPumpTimer = undefined
  }
}

function mountDanmaku(m: KtvDanmaku, style: 'scroll' | 'top' | 'bottom', lane: number, now: number) {
  const text = String(m.text || '').trim()
  if (!text) return
  const large = m.size === 'large'
  const item: ActiveDanmaku = {
    id: m.id || `dm-${m.seq}-${now}`,
    text,
    color: /^#[0-9a-fA-F]{6}$/.test(String(m.color || '')) ? String(m.color) : '#ffffff',
    style,
    size: large ? 'large' : 'normal',
    top: 0,
    bottom: 0,
    distance: 0,
    duration: 4.2,
  }
  if (style === 'scroll') {
    const media = document.querySelector('.ktv-media-wrap') as HTMLElement | null
    const mediaW = media?.clientWidth || Math.round(window.innerWidth * 0.6)
    const textW = estimateDanmakuWidth(text, large)
    const distance = Math.max(320, mediaW + textW + 40)
    const speed = large ? 138 : 122
    item.distance = Math.round(distance)
    item.duration = Math.max(5.5, Math.min(18, distance / speed))
    item.top = 86 + lane * 38
    dmFreeAt.scroll[lane] = now + 1150 + (large ? 260 : 0)
  } else if (style === 'top') {
    item.top = 10 + lane * 44
    dmFreeAt.top[lane] = now + 4200
  } else {
    item.bottom = 108 + lane * 46
    dmFreeAt.bottom[lane] = now + 4200
  }
  activeDanmaku.value.push(item)
  if (activeDanmaku.value.length > 32) activeDanmaku.value.splice(0, activeDanmaku.value.length - 32)
  // 用 WAAPI 驱动弹幕动画：Chromium 66 的 data-legacy-css 守卫会把 CSS animation
  // 一律压成 0.01ms，CSS 弹幕在投影仪上会瞬间跳到终点；WAAPI 不受该守卫影响。
  void nextTick(() => {
    const layer = document.querySelector('.ktv-dm-layer')
    const el = layer ? (layer.querySelector(`[data-dm-id="${item.id}"]`) as HTMLElement | null) : null
    if (!el) return
    if (typeof el.animate !== 'function') {
      el.style.opacity = '1'
      return
    }
    let anim: Animation | null = null
    if (style === 'scroll') {
      anim = el.animate(
        [{ transform: 'translate3d(0, 0, 0)' }, { transform: `translate3d(-${item.distance}px, 0, 0)` }],
        { duration: Math.round(item.duration * 1000), easing: 'linear', fill: 'forwards' },
      )
    } else {
      anim = el.animate(
        [
          { opacity: 0, transform: 'translateX(-50%) translateY(8px) scale(0.96)' },
          { opacity: 1, transform: 'translateX(-50%) translateY(0) scale(1)', offset: 0.08 },
          { opacity: 1, transform: 'translateX(-50%) translateY(0)', offset: 0.85 },
          { opacity: 0, transform: 'translateX(-50%) translateY(-6px)' },
        ],
        { duration: 4200, easing: 'ease', fill: 'forwards' },
      )
    }
    if (anim) dmAnims[item.id] = anim
  })
  dmTimers[item.id] = window.setTimeout(() => {
    activeDanmaku.value = activeDanmaku.value.filter((x) => x.id !== item.id)
    const anim = dmAnims[item.id]
    if (anim) {
      try {
        anim.cancel()
      } catch {
        /* ignore */
      }
      delete dmAnims[item.id]
    }
    delete dmTimers[item.id]
  }, Math.round(item.duration * 1000) + 180)
}

function ingestDanmaku(room: KtvRoom) {
  const list = room.danmaku || []
  if (danmakuRoomId !== room.id) {
    clearDanmakuVisuals()
    danmakuRoomId = room.id
    danmakuSeenSeq = 0
    danmakuBootstrapped = false
  }
  const maxSeq = Number(room.danmakuSeq || 0) || (list.length ? Number(list[list.length - 1].seq || 0) : 0)
  if (!danmakuBootstrapped) {
    danmakuBootstrapped = true
    danmakuSeenSeq = maxSeq
    return
  }
  if (!danmakuEnabled.value) {
    if (maxSeq > danmakuSeenSeq) danmakuSeenSeq = maxSeq
    return
  }
  for (const m of list) {
    if ((m.seq || 0) > danmakuSeenSeq) pendingDanmaku.push(m)
  }
  if (maxSeq > danmakuSeenSeq) danmakuSeenSeq = maxSeq
  while (pendingDanmaku.length > 24) pendingDanmaku.shift()
  if (pendingDanmaku.length) {
    pumpDanmaku()
    ensureDanmakuPump()
  }
}

function toggleDanmaku() {
  danmakuEnabled.value = !danmakuEnabled.value
  if (!danmakuEnabled.value) clearDanmakuVisuals()
}

function dmItemStyle(d: ActiveDanmaku): Record<string, string> {
  const out: Record<string, string> = { color: d.color }
  if (d.style === 'scroll') {
    out.top = `${d.top}px`
  } else if (d.style === 'top') {
    out.top = `${d.top}px`
  } else {
    out.bottom = `${d.bottom}px`
  }
  return out
}

async function applyRoom(r: KtvRoom) {
  room.value = r
  ingestDanmaku(r)
  const notes = r.notes || []
  if (notes.length) {
    const latest = notes[notes.length - 1]
    if (latest.at > notesSeenAt.value) {
      notesSeenAt.value = latest.at
      toast(latest.text)
    }
  }
  const entry = r.current || null
  if ((entry?.id || '') !== currentEntryId.value) {
    lastSeekNonce = -1
    await loadEntry(entry)
    if (entry && room.value) {
      // 新歌曲默认开始播放（宿主将 state 重置为 idle），同步一次播放意图
      await syncPlayback(room.value)
    }
    return
  }
  await syncPlayback(r)
}

async function poll() {
  const r = room.value
  const t = playerToken.value
  if (!r || !t || pollBusy) return
  pollBusy = true
  let res: Awaited<ReturnType<typeof getKtvRoom>> | null = null
  try {
    res = await getKtvRoom(r.id, t)
  } catch (e) {
    const msg = e instanceof Error ? e.message : String(e)
    if (/不存在|已关闭/.test(msg)) {
      pollFails += 1
      if (pollFails >= 3) leaveLocal('房间已关闭')
    } else {
      error.value = `连接房间失败：${msg}（自动重试中）`
    }
    pollBusy = false
    return
  }
  pollFails = 0
  error.value = ''
  try {
    if (res.ok && res.room) await applyRoom(res.room)
    // 冷启动时 Wi-Fi/网卡可能尚未就绪：局域网桥先绑端口但拿不到 IP，
    // 等后续轮询再取一次地址，拿到后补二维码并保存会话。
    if (!remoteBase.value && isTvShell()) {
      const base = computeRemoteBase()
      if (base) {
        remoteBase.value = base
        await refreshQr()
        saveSession()
      }
    }
  } catch (e) {
    error.value = `应用房间状态失败：${e instanceof Error ? e.message : String(e)}`
  } finally {
    pollBusy = false
  }
}

function computeRemoteBase(): string {
  try {
    const w = window as unknown as {
      meowTv?: {
        ktvBridgeStart?: () => string
        ktvBridgeStop?: () => void
      }
    }
    if (w.meowTv && typeof w.meowTv.ktvBridgeStart === 'function') {
      const raw = String(w.meowTv.ktvBridgeStart() || '')
      if (raw) {
        const o = JSON.parse(raw) as { ok?: boolean; baseUrl?: string }
        if (o.ok && o.baseUrl) return o.baseUrl.replace(/\/$/, '')
      }
    }
  } catch {
    /* 老壳没有桥，继续走共享后端地址 */
  }
  const b = apiBase()
  if (/^https?:\/\//i.test(b)) {
    try {
      const u = new URL(b)
      if (!/^(127\.0\.0\.1|localhost|\[::1\])$/i.test(u.hostname)) {
        const path = u.pathname.replace(/\/$/, '')
        return `${u.origin}${path === '/' ? '' : path}`
      }
    } catch {
      /* ignore */
    }
  }
  // TV 本机模式没有 LAN 桥时，apiBase 是 127.0.0.1:9978，页面源是 meow.local，
  // 两者手机都不可达；不要再回退 location.origin 生成假地址。
  if (isTvShell()) return ''
  if (typeof location !== 'undefined' && /^https?:$/.test(location.protocol)) {
    try {
      return new URL('.', location.href).href.replace(/\/$/, '')
    } catch {
      return location.origin
    }
  }
  return ''
}

async function refreshQr() {
  const r = room.value
  if (!r) return
  if (!remoteBase.value) {
    remoteUrl.value = ''
    qrSvg.value = ''
    return
  }
  const url = buildRemoteUrl(r, remoteBase.value)
  remoteUrl.value = url
  try {
    qrSvg.value = await QRCode.toString(url, {
      type: 'svg',
      margin: 1,
      width: 230,
      errorCorrectionLevel: 'M',
    })
  } catch {
    qrSvg.value = ''
  }
}

async function startRoom() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    remoteBase.value = computeRemoteBase()
    const res = await createKtvRoom(roomName.value.trim() || 'Meow KTV 房间', isTvShell() ? 'tv' : 'web')
    room.value = res.room
    playerToken.value = res.playerToken
    await refreshQr()
    saveSession()
    notesSeenAt.value = 0
    lastSeekNonce = -1
    if (pollTimer) window.clearInterval(pollTimer)
    pollTimer = window.setInterval(() => void poll(), 800)
    if (reportTimer) window.clearInterval(reportTimer)
    reportTimer = window.setInterval(() => {
      if (room.value?.current && !needsTap.value && !mediaError.value) reportState()
    }, 1800)
    toast('房间已开启，手机扫码点歌')
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  } finally {
    busy.value = false
  }
}

function saveSession() {
  if (!room.value) return
  try {
    localStorage.setItem(
      SESSION_KEY,
      JSON.stringify({
        roomId: room.value.id,
        playerToken: playerToken.value,
        remoteBase: remoteBase.value,
      }),
    )
  } catch {
    /* ignore */
  }
}

function stopTimers() {
  if (pollTimer) window.clearInterval(pollTimer)
  if (reportTimer) window.clearInterval(reportTimer)
  pollTimer = undefined
  reportTimer = undefined
}

function stopBridge() {
  try {
    const w = window as unknown as { meowTv?: { ktvBridgeStop?: () => void } }
    if (w.meowTv && typeof w.meowTv.ktvBridgeStop === 'function') w.meowTv.ktvBridgeStop()
  } catch {
    /* ignore */
  }
}

function clearSession() {
  try {
    localStorage.removeItem(SESSION_KEY)
  } catch {
    /* ignore */
  }
}

function leaveLocal(msg = '') {
  stopTimers()
  stopMedia()
  stopBridge()
  clearSession()
  resetDanmakuRuntime()
  void exitFullscreen()
  room.value = null
  playerToken.value = ''
  currentEntryId.value = ''
  remoteUrl.value = ''
  qrSvg.value = ''
  if (msg) toast(msg)
}

async function restoreRoom() {
  try {
    const raw = localStorage.getItem(SESSION_KEY)
    if (!raw) return
    const s = JSON.parse(raw) as { roomId?: string; playerToken?: string; remoteBase?: string }
    if (!s.roomId || !s.playerToken) return
    playerToken.value = s.playerToken
    remoteBase.value = computeRemoteBase()
    pollFails = 0
    const res = await getKtvRoom(s.roomId, s.playerToken)
    if (!res.ok || !res.room) {
      clearSession()
      playerToken.value = ''
      return
    }
    room.value = res.room
    await refreshQr()
    if (pollTimer) window.clearInterval(pollTimer)
    pollTimer = window.setInterval(() => void poll(), 800)
    if (reportTimer) window.clearInterval(reportTimer)
    reportTimer = window.setInterval(() => {
      if (room.value?.current && !needsTap.value && !mediaError.value) reportState()
    }, 1800)
    await applyRoom(res.room)
    saveSession()
  } catch {
    clearSession()
  }
}

async function closeRoom() {
  if (!room.value) return
  try {
    await closeKtvRoom(room.value.id, playerToken.value)
  } catch {
    /* 即使请求失败也本地收起 */
  }
  leaveLocal('房间已关闭')
}

async function tvControl(type: string, payload: Record<string, unknown> = {}) {
  const r = room.value
  const t = playerToken.value
  if (!r || !t) return
  try {
    const res = await ktvCommand(r.id, t, type, payload)
    if (res.room) await applyRoom(res.room)
  } catch (e) {
    toast(e instanceof Error ? e.message : '操作失败')
  }
}

function seekTo(ms: number) {
  void tvControl('seek', { positionMs: Math.max(0, Math.round(ms)) })
}

function seekBy(deltaMs: number) {
  if (!current.value) return
  const max = durationMs.value > 0 ? durationMs.value : Number.MAX_SAFE_INTEGER
  seekTo(Math.max(0, Math.min(max, positionMs.value + deltaMs)))
}

/** 与点播播放器一致：PC 伪全屏时补一次窗口全屏（WebView2 只撑满 WebView 不够） */
let winFsOn = false
async function setWindowFullscreen(on: boolean) {
  if (!isDesktopShell() || winFsOn === on) return
  try {
    await tauriInvoke('desktop_set_fullscreen', { enabled: on })
    winFsOn = on
  } catch {
    /* 老版本桌面壳没有这条命令：保持伪全屏即可 */
  }
}

async function exitFullscreen() {
  if (isDesktopShell()) void setWindowFullscreen(false)
  pseudoFs.value = false
  if (document.fullscreenElement) await document.exitFullscreen().catch(() => {})
  fullscreen.value = !!document.fullscreenElement
}

/**
 * 对齐点播播放器（VideoPlayer.toggleFullscreen）：
 * 容器级 requestFullscreen，成功即真全屏；被拒（TV WebView 没有
 * onShowCustomView）时降级为 fixed 撑满视口的伪全屏，并通过
 * meow:pseudofs 通知 App 收起悬浮入口。
 */
async function toggleFullscreen() {
  const el = stageEl.value
  if (!el) return
  if (pseudoFs.value || document.fullscreenElement) {
    await exitFullscreen()
    return
  }
  try {
    await el.requestFullscreen()
    fullscreen.value = true
    if (isDesktopShell()) void setWindowFullscreen(true)
  } catch {
    pseudoFs.value = true
    fullscreen.value = true
    if (isDesktopShell()) void setWindowFullscreen(true)
  }
}

function onFullscreenChange() {
  fullscreen.value = !!document.fullscreenElement
  if (document.fullscreenElement) pseudoFs.value = false
}

watch(pseudoFs, (v) => {
  window.dispatchEvent(new CustomEvent('meow:pseudofs', { detail: v }))
})

let fsFocusTimer: number | undefined
function focusFsToggle() {
  const w = window as unknown as { __meowTvFocus?: (el: Element, pin?: boolean) => void }
  const btn = stageEl.value?.querySelector('[data-tv-fs-toggle]') as HTMLElement | null
  if (btn && typeof w.__meowTvFocus === 'function') w.__meowTvFocus(btn, true)
}

watch(
  isFullscreen,
  (on) => {
    document.documentElement.classList.toggle('ktv-fullscreen-open', on)
    // Vue 重渲染会重写 className，遥控器焦点要在下一拍补回全屏切换按钮；
    // 退出时 App 的 scope 关闭逻辑可能晚一拍清焦点，稍等再落一次。
    if (isTvShell()) {
      if (fsFocusTimer) window.clearTimeout(fsFocusTimer)
      if (on) void nextTick(focusFsToggle)
      else fsFocusTimer = window.setTimeout(focusFsToggle, 80)
    }
  },
  { immediate: true },
)

function onKtvKey(e: KeyboardEvent) {
  if (e.key === 'Escape' && isFullscreen.value) {
    e.preventDefault()
    void exitFullscreen()
  }
}

function onProgressClick(e: MouseEvent) {
  const target = e.currentTarget as HTMLElement | null
  if (!target || !durationMs.value) return
  const rect = target.getBoundingClientRect()
  const ratio = Math.min(1, Math.max(0, (e.clientX - rect.left) / rect.width))
  seekTo(ratio * durationMs.value)
}

onMounted(() => {
  window.addEventListener('keydown', onKtvKey)
  document.addEventListener('fullscreenchange', onFullscreenChange)
  void restoreRoom()
})

onBeforeUnmount(() => {
  if (fsFocusTimer) {
    window.clearTimeout(fsFocusTimer)
    fsFocusTimer = undefined
  }
  window.removeEventListener('keydown', onKtvKey)
  document.removeEventListener('fullscreenchange', onFullscreenChange)
  if (pseudoFs.value) {
    pseudoFs.value = false
    window.dispatchEvent(new CustomEvent('meow:pseudofs', { detail: false }))
  }
  if (document.fullscreenElement && stageEl.value?.contains(document.fullscreenElement)) {
    void document.exitFullscreen().catch(() => {})
  }
  if (isDesktopShell()) void setWindowFullscreen(false)
  document.documentElement.classList.remove('ktv-fullscreen-open')
  resetDanmakuRuntime()
  stopTimers()
  stopMedia()
  stopBridge()
})
</script>

<template>
  <div
    ref="stageEl"
    class="ktv-stage"
    :class="{ 'is-fullscreen': isFullscreen }"
    :data-tv-scope="isFullscreen ? '' : undefined"
    :data-tv-keep-open="isFullscreen ? '' : undefined"
  >
    <div v-if="!room" class="ktv-setup card-panel">
      <div class="ktv-setup-icon" aria-hidden="true">🎤</div>
      <h2 class="ktv-setup-title">KTV 房间模式</h2>
      <p class="ktv-setup-hint">
        在电视上开一个房间，手机扫码即可搜索歌曲、点歌、切歌、切原唱/伴奏。曲库支持本地/NAS 音乐与 MV、在线音乐（需洛雪源）以及 B 站 KTV 视频（需 Node 运行时）。
      </p>
      <div class="ktv-setup-row">
        <input
          v-model="roomName"
          class="ktv-input"
          maxlength="24"
          placeholder="房间名称（如：客厅 KTV）"
          @keydown.enter="startRoom()"
        />
        <button type="button" class="ktv-btn accent" :disabled="busy" @click="startRoom()">
          {{ busy ? '开启中…' : '开启 KTV 房间' }}
        </button>
      </div>
      <p v-if="error" class="ktv-err">{{ error }}</p>
      <p class="ktv-setup-tip">
        提示：手机遥控页由当前设备提供；如果电视本机模式没有局域网自动桥接，请改用「设置 → 后端地址」连接家庭 NAS / PC / Docker 后端后再开房。
      </p>
    </div>

    <template v-else>
      <div class="ktv-head">
        <div class="ktv-head-main">
          <div class="ktv-head-title">{{ room.name }}</div>
          <div class="ktv-head-sub">
            房间码 <b>{{ roomCode }}</b> · {{ queue.length + (current ? 1 : 0) }} 首 · 手机扫码点歌
          </div>
        </div>
        <div class="ktv-head-actions">
          <button
            type="button"
            class="ktv-btn"
            data-tv-fs-toggle
            :class="{ accent: isFullscreen }"
            :data-tv-first="isFullscreen ? '' : undefined"
            @click="toggleFullscreen()"
          >
            {{ isFullscreen ? '退出全屏' : '全屏 KTV' }}
          </button>
          <button
            type="button"
            class="ktv-btn"
            :class="{ on: danmakuEnabled }"
            :aria-pressed="danmakuEnabled"
            @click="toggleDanmaku()"
          >
            {{ danmakuEnabled ? '弹幕 开' : '弹幕 关' }}
          </button>
          <button type="button" class="ktv-btn" @click="tvControl('replay')">重唱</button>
          <button type="button" class="ktv-btn" @click="tvControl('skip')">切歌</button>
          <button type="button" class="ktv-btn danger" @click="closeRoom()">关闭房间</button>
        </div>
      </div>

      <div class="ktv-grid">
        <section class="ktv-player card-panel">
          <div class="ktv-media-wrap" :class="{ 'is-mv': isMv, 'is-playing': playing }">
            <audio
              ref="audioEl"
              class="ktv-audio-hidden"
              preload="metadata"
              @timeupdate="onMediaTime"
              @durationchange="onLoadedMeta"
              @loadedmetadata="onLoadedMeta"
              @play="onMediaPlaying"
              @pause="onMediaPaused"
              @ended="onMediaEnded"
              @error="onMediaError"
            />
            <video
              ref="videoEl"
              v-show="isMv"
              class="ktv-video"
              playsinline
              preload="metadata"
              @timeupdate="onMediaTime"
              @durationchange="onLoadedMeta"
              @loadedmetadata="onLoadedMeta"
              @play="onMediaPlaying"
              @pause="onMediaPaused"
              @ended="onMediaEnded"
              @error="onMediaError"
            />
            <div v-if="!isMv" class="ktv-audio-bg" :class="{ 'has-lyrics': lyricLines.length }" aria-hidden="true">
              <span class="ktv-bg-orb" />
              <span class="ktv-bg-orb second" />
              <div class="ktv-disc" :class="{ spinning: playing }">♪</div>
              <div class="ktv-eq" :class="{ on: playing }">
                <i v-for="n in 6" :key="n" />
              </div>
              <template v-if="current && !lyricLines.length">
                <div class="ktv-audio-title">{{ current.title }}</div>
                <div class="ktv-audio-artist">{{ (current.artists || []).join(' / ') }}</div>
              </template>
            </div>

            <div v-if="!current" class="ktv-idle">
              <div class="ktv-idle-title">等待手机点歌</div>
              <div class="ktv-idle-sub">用手机扫描右侧二维码，或打开遥控页输入房间码 {{ roomCode }}</div>
            </div>
            <div v-else-if="lyricLines.length" class="ktv-media-lyrics">
              <div v-for="(ln, i) in lyricLines" :key="ln.timeMs + '-' + i" class="ktv-lyric-line" :class="{ active: i === 0 }">
                {{ ln.text }}
              </div>
            </div>
            <div v-else-if="!isMv" class="ktv-no-lyric-overlay">暂无歌词</div>
            <div v-if="danmakuEnabled && activeDanmaku.length" class="ktv-dm-layer" aria-hidden="true">
              <div
                v-for="d in activeDanmaku"
                :key="d.id"
                :data-dm-id="d.id"
                class="ktv-dm-item"
                :class="['dm-' + d.style, { 'dm-large': d.size === 'large' }]"
                :style="dmItemStyle(d)"
              >
                <span class="ktv-dm-text">{{ d.text }}</span>
              </div>
            </div>
            <div v-if="needsTap" class="ktv-tap-cover">
              <button type="button" class="ktv-btn accent big" @click="onUserTapPlay()">点按开始播放</button>
            </div>
            <div v-if="mediaError" class="ktv-media-error">{{ mediaError }}</div>
          </div>

          <div class="ktv-now">
            <div class="ktv-now-main">
              <div class="ktv-now-title">{{ current?.title || '等待点歌' }}</div>
              <div class="ktv-now-sub">
                {{ (current?.artists || []).join(' / ') || '本地曲库' }}
                <span v-if="current?.singer"> · {{ current.singer }} 点</span>
                <span v-if="current?.online" class="ktv-badge">{{ canAccompaniment ? (vocalMode === 'accompaniment' ? '伴奏' : '原唱') : '在线混音' }}</span>
                <span v-else-if="vocalMode === 'accompaniment'" class="ktv-badge">伴奏</span>
                <span v-else class="ktv-badge">原唱</span>
              </div>
            </div>
            <div class="ktv-controls">
              <button type="button" class="ktv-btn" :disabled="!current" @click="tvControl(playing ? 'pause' : 'play')">
                {{ playing ? '暂停' : '播放' }}
              </button>
              <button type="button" class="ktv-btn" :disabled="!current" @click="tvControl('replay')">重唱</button>
              <button type="button" class="ktv-btn" :disabled="!current" @click="tvControl('skip')">切歌</button>
              <button
                type="button"
                class="ktv-btn"
                :disabled="!current || !canAccompaniment"
                :title="canAccompaniment ? '切换原唱/伴奏' : '当前歌曲未提供伴奏音轨'"
                @click="tvControl('vocal', { mode: vocalMode === 'accompaniment' ? 'original' : 'accompaniment' })"
              >
                {{ vocalMode === 'accompaniment' ? '切回原唱' : '切伴奏' }}
              </button>
            </div>
          </div>

          <div class="ktv-progress-row">
            <span>{{ formatTime(positionMs) }}</span>
            <div class="ktv-progress" role="slider" aria-label="播放进度" @click="onProgressClick">
              <i :style="{ width: progressPct + '%' }" />
            </div>
            <span>{{ formatTime(durationMs) }}</span>
            <div class="ktv-seek-actions">
              <button type="button" class="ktv-btn small" :disabled="!current" aria-label="后退 10 秒" @click="seekBy(-10000)">-10秒</button>
              <button type="button" class="ktv-btn small" :disabled="!current" aria-label="前进 10 秒" @click="seekBy(10000)">+10秒</button>
            </div>
          </div>
        </section>

        <aside class="ktv-side">
          <section class="card-panel ktv-qr-card">
            <div class="ktv-qr-title">手机扫码点歌</div>
            <!-- eslint-disable-next-line vue/no-v-html -->
            <div v-if="qrSvg" class="ktv-qr" v-html="qrSvg" />
            <div v-else class="ktv-qr-fallback">请用手机浏览器打开下方地址</div>
            <div class="ktv-qr-code">房间码 <b>{{ roomCode }}</b></div>
            <div class="ktv-qr-url">{{ remoteUrl || '当前无法生成手机可达地址：请在设置配置共享后端，或检查 TV 局域网桥' }}</div>
            <div v-if="!qrSvg && roomCode" class="ktv-qr-hint">也可在手机遥控页手动输入房间码 {{ roomCode }}（需共享后端模式）</div>
            <div class="ktv-qr-hint">手机和电视需在同一局域网；扫码后可直接点歌、切歌、切换原伴唱</div>
          </section>

          <section class="card-panel ktv-queue-card">
            <div class="ktv-queue-head">
              <span>已点队列</span>
              <span class="ktv-queue-count">{{ queue.length }} 首</span>
            </div>
            <div v-if="!queue.length" class="ktv-queue-empty">还没有待唱歌曲，手机点歌后会出现在这里</div>
            <div v-for="(e, i) in queue" :key="e.id" class="ktv-queue-item">
              <div class="ktv-queue-index">{{ i + 1 }}</div>
              <div class="ktv-queue-main">
                <div class="ktv-queue-title">{{ e.title }}</div>
                <div class="ktv-queue-sub">
                  {{ (e.artists || []).join(' / ') }}<span v-if="e.singer"> · {{ e.singer }}</span>
                </div>
              </div>
              <button type="button" class="ktv-btn small" @click="tvControl('top', { entryId: e.id })">置顶</button>
              <button type="button" class="ktv-btn small" @click="tvControl('remove', { entryId: e.id })">删</button>
            </div>
          </section>
        </aside>
      </div>
    </template>

    <Transition name="dlg-fade">
      <div v-if="toastMsg" class="ktv-toast" role="status">{{ toastMsg }}</div>
    </Transition>
  </div>
</template>

<style scoped>
.ktv-stage {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 0.9rem;
}
.card-panel {
  background: var(--color-card);
  border: 1px solid var(--color-line);
  border-radius: 1rem;
  padding: 1rem;
  box-shadow: 0 10px 30px -22px rgba(0, 0, 0, 0.7);
}
.ktv-setup {
  max-width: 46rem;
  margin: 1rem auto;
  text-align: center;
  padding: 1.8rem 1.4rem;
  background: linear-gradient(180deg, var(--color-card), var(--color-surface));
}
.ktv-setup-icon {
  width: 4.2rem;
  height: 4.2rem;
  margin: 0 auto;
  display: grid;
  place-items: center;
  border-radius: 50%;
  background: var(--color-field);
  border: 1px solid var(--color-line);
  font-size: 2rem;
  box-shadow: 0 16px 38px -22px var(--color-accent);
}
.ktv-setup-title {
  font-size: var(--fs-title);
  font-weight: 700;
  color: var(--color-ink);
  margin-top: 0.6rem;
}
.ktv-setup-hint {
  font-size: var(--fs-base);
  color: var(--color-ink-2);
  line-height: 1.7;
  margin: 0.6rem auto 1.2rem;
  max-width: 34rem;
}
.ktv-setup-row {
  display: flex;
  gap: 0.6rem;
  justify-content: center;
  flex-wrap: wrap;
}
.ktv-input {
  min-width: 16rem;
  flex: 1;
  max-width: 24rem;
  padding: 0.65rem 0.85rem;
  border-radius: 0.75rem;
  border: 1px solid var(--color-line);
  background: var(--color-surface);
  color: var(--color-ink);
  font-size: var(--fs-base);
  outline: none;
}
.ktv-input:focus {
  border-color: var(--color-accent);
}
.ktv-setup-tip {
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
  line-height: 1.6;
  margin-top: 1.1rem;
}
.ktv-err {
  color: #ff6b6b;
  font-size: var(--fs-sm);
  margin-top: 0.6rem;
}
.ktv-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 0.55rem 0.8rem;
  border-radius: 0.7rem;
  border: 1px solid var(--color-line);
  background: var(--color-surface);
  color: var(--color-ink);
  font-size: var(--fs-sm);
  cursor: pointer;
  white-space: nowrap;
  transition: background-color 0.16s ease, border-color 0.16s ease, color 0.16s ease, transform 0.1s ease;
}
.ktv-btn:hover:not(:disabled) {
  background: var(--color-card-hover);
  border-color: var(--color-accent);
}
.ktv-btn:active:not(:disabled) {
  transform: scale(0.97);
}
.ktv-btn:focus-visible {
  outline: 2px solid var(--color-accent);
  outline-offset: 2px;
}
.ktv-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}
.ktv-btn.accent {
  background: var(--color-accent);
  border-color: transparent;
  color: var(--color-on-accent);
  font-weight: 600;
  box-shadow: 0 8px 20px -12px var(--color-accent);
}
.ktv-btn.accent:hover:not(:disabled) {
  background: var(--color-accent);
  opacity: 0.92;
}
.ktv-btn.on {
  color: var(--color-accent);
  border-color: var(--color-accent);
}
.ktv-btn.danger {
  color: #ff7b7b;
}
.ktv-btn.small {
  padding: 0.32rem 0.55rem;
  font-size: var(--fs-mini);
}
.ktv-btn.big {
  padding: 0.9rem 1.4rem;
  font-size: var(--fs-lg);
}
.ktv-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 0.75rem;
  flex-wrap: wrap;
}
.ktv-head-title {
  font-size: var(--fs-title);
  font-weight: 700;
  color: var(--color-ink);
}
.ktv-head-sub {
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
  margin-top: 0.15rem;
}
.ktv-head-actions {
  display: flex;
  gap: 0.45rem;
  flex-wrap: wrap;
}
.ktv-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 21rem;
  gap: 0.9rem;
  align-items: start;
}
@media (max-width: 960px) {
  .ktv-grid {
    grid-template-columns: 1fr;
  }
}
.ktv-player {
  padding: 0.8rem;
  background: linear-gradient(180deg, var(--color-card), var(--color-surface));
}
.ktv-media-wrap {
  position: relative;
  width: 100%;
  aspect-ratio: 16 / 9;
  border-radius: 0.8rem;
  overflow: hidden;
  background: radial-gradient(circle at 30% 20%, #2b2f45, #0c0e15 70%);
  display: flex;
  align-items: center;
  justify-content: center;
  box-shadow: inset 0 0 0 1px rgba(255, 255, 255, 0.035);
}
.ktv-media-wrap.is-playing {
  box-shadow: inset 0 0 0 1px rgba(255, 255, 255, 0.05), 0 22px 55px -28px var(--color-accent);
}
.ktv-audio-bg {
  position: absolute;
  top: 0;
  left: 0;
  width: 100%;
  height: 100%;
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 0.3rem;
  padding: 1rem;
  text-align: center;
  overflow: hidden;
  background: radial-gradient(120% 120% at 25% 10%, #27304c 0%, #111524 52%, #070910 100%);
}
.ktv-audio-bg.has-lyrics {
  padding-bottom: 7rem;
}
.ktv-bg-orb {
  position: absolute;
  width: 72%;
  padding-bottom: 72%;
  left: -18%;
  top: -38%;
  border-radius: 50%;
  background: radial-gradient(circle, var(--color-accent), transparent 65%);
  opacity: 0.22;
  filter: blur(28px);
  animation: ktv-orb-drift 12s ease-in-out infinite alternate;
  pointer-events: none;
}
.ktv-bg-orb.second {
  left: 56%;
  top: 54%;
  opacity: 0.16;
  animation-delay: -5s;
}
.ktv-disc {
  position: relative;
  width: 5.4rem;
  height: 5.4rem;
  border-radius: 50%;
  background: radial-gradient(circle at 35% 30%, #fff4e2 0%, var(--color-accent) 38%, #141824 72%);
  display: grid;
  place-items: center;
  color: #1a1208;
  font-size: 2rem;
  font-weight: 800;
  box-shadow: 0 0 0 0.42rem rgba(255, 255, 255, 0.04), 0 18px 42px -18px var(--color-accent);
  z-index: 1;
}
.ktv-disc::after {
  content: '';
  position: absolute;
  top: -0.42rem;
  left: -0.42rem;
  width: calc(100% + 0.84rem);
  height: calc(100% + 0.84rem);
  border-radius: 50%;
  border: 2px dashed rgba(255, 255, 255, 0.22);
  opacity: 0;
  pointer-events: none;
}
.ktv-disc.spinning::after {
  opacity: 1;
  animation: ktv-disc-spin 18s linear infinite;
}
.ktv-eq {
  display: flex;
  align-items: flex-end;
  height: 1.35rem;
  margin-top: 0.35rem;
  z-index: 1;
}
.ktv-eq i {
  width: 0.24rem;
  height: 45%;
  margin: 0 2px;
  border-radius: 999px;
  background: var(--color-accent);
  opacity: 0.72;
  transform-origin: bottom;
}
.ktv-eq i:nth-child(2) { height: 80%; }
.ktv-eq i:nth-child(3) { height: 58%; }
.ktv-eq i:nth-child(4) { height: 100%; }
.ktv-eq i:nth-child(5) { height: 68%; }
.ktv-eq i:nth-child(6) { height: 42%; }
.ktv-eq.on i {
  animation: ktv-eq-pulse 0.86s ease-in-out infinite alternate;
}
.ktv-eq.on i:nth-child(2) { animation-delay: -0.22s; }
.ktv-eq.on i:nth-child(3) { animation-delay: -0.45s; }
.ktv-eq.on i:nth-child(4) { animation-delay: -0.12s; }
.ktv-eq.on i:nth-child(5) { animation-delay: -0.34s; }
.ktv-eq.on i:nth-child(6) { animation-delay: -0.56s; }
.ktv-audio-title {
  position: relative;
  z-index: 1;
  font-size: var(--fs-title);
  font-weight: 700;
  color: #fff;
  margin-top: 0.25rem;
  max-width: 90%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.ktv-audio-artist {
  position: relative;
  z-index: 1;
  font-size: var(--fs-base);
  color: rgba(255, 255, 255, 0.72);
}
.ktv-audio-hidden {
  display: none;
}
.ktv-video {
  width: 100%;
  height: 100%;
  object-fit: contain;
  background: #000;
}
.ktv-media-lyrics {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  z-index: 2;
  padding: 2.2rem 1rem 0.75rem;
  text-align: center;
  pointer-events: none;
  background: linear-gradient(to top, rgba(0, 0, 0, 0.82), rgba(0, 0, 0, 0.38) 58%, transparent);
}
.ktv-media-lyrics .ktv-lyric-line {
  color: rgba(255, 255, 255, 0.78);
  text-shadow: 0 2px 10px rgba(0, 0, 0, 0.95);
}
.ktv-media-lyrics .ktv-lyric-line.active {
  color: var(--color-accent);
  text-shadow: 0 2px 14px rgba(0, 0, 0, 0.95);
}
.ktv-no-lyric-overlay {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0.65rem;
  z-index: 2;
  text-align: center;
  font-size: var(--fs-mini);
  color: rgba(255, 255, 255, 0.55);
  pointer-events: none;
}
.ktv-dm-layer {
  position: absolute;
  top: 0;
  left: 0;
  width: 100%;
  height: 100%;
  z-index: 3;
  overflow: hidden;
  pointer-events: none;
}
.ktv-dm-item {
  position: absolute;
  color: #fff;
  pointer-events: none;
}
.ktv-dm-text {
  font-weight: 700;
  letter-spacing: 0.02em;
  line-height: 1.25;
  text-shadow: 0 2px 8px rgba(0, 0, 0, 0.95), 0 0 2px rgba(0, 0, 0, 0.9);
}
.ktv-dm-item.dm-scroll {
  left: 100%;
  white-space: nowrap;
  padding: 2px 4px;
  will-change: transform;
}
.ktv-dm-item.dm-scroll .ktv-dm-text {
  font-size: var(--fs-lg);
}
.ktv-dm-item.dm-scroll.dm-large .ktv-dm-text {
  font-size: var(--fs-title);
}
.ktv-dm-item.dm-top,
.ktv-dm-item.dm-bottom {
  left: 50%;
  max-width: 88%;
  padding: 0.2em 0.7em;
  border-radius: 999px;
  background: rgba(0, 0, 0, 0.52);
  border: 1px solid rgba(255, 255, 255, 0.2);
  white-space: normal;
  text-align: center;
  opacity: 0;
  transform: translateX(-50%);
}
.ktv-dm-item.dm-top .ktv-dm-text,
.ktv-dm-item.dm-bottom .ktv-dm-text {
  font-size: var(--fs-base);
}
.ktv-dm-item.dm-top.dm-large .ktv-dm-text,
.ktv-dm-item.dm-bottom.dm-large .ktv-dm-text {
  font-size: var(--fs-lg);
}
.ktv-idle {
  position: absolute;
  top: 0;
  left: 0;
  width: 100%;
  height: 100%;
  box-sizing: border-box;
  z-index: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  text-align: center;
  padding: 1rem;
  background: rgba(8, 9, 14, 0.55);
}
.ktv-idle-title {
  font-size: var(--fs-title);
  font-weight: 700;
  color: #fff;
}
.ktv-idle-sub {
  font-size: var(--fs-sm);
  color: rgba(255, 255, 255, 0.72);
  margin-top: 0.4rem;
}
.ktv-tap-cover {
  position: absolute;
  top: 0;
  left: 0;
  width: 100%;
  height: 100%;
  box-sizing: border-box;
  z-index: 4;
  background: rgba(0, 0, 0, 0.62);
  display: grid;
  place-items: center;
}
.ktv-media-error {
  position: absolute;
  left: 0.5rem;
  right: 0.5rem;
  bottom: 0.5rem;
  z-index: 5;
  background: rgba(120, 20, 20, 0.88);
  color: #fff;
  padding: 0.45rem 0.6rem;
  border-radius: 0.5rem;
  font-size: var(--fs-mini);
  text-align: center;
}
.ktv-lyric-line {
  font-size: var(--fs-sm);
  color: var(--color-ink-3);
  line-height: 1.55;
  text-align: center;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.ktv-lyric-line.active {
  font-size: var(--fs-title);
  font-weight: 700;
  color: var(--color-accent);
}
.ktv-now {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 0.6rem;
  margin-top: 0.55rem;
  flex-wrap: wrap;
}
.ktv-now-main {
  flex: 1;
  min-width: 0;
}
.ktv-now-title {
  font-size: var(--fs-lg);
  font-weight: 700;
  color: var(--color-ink);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 100%;
}
.ktv-now-sub {
  font-size: var(--fs-sm);
  color: var(--color-ink-2);
  margin-top: 0.15rem;
}
.ktv-badge {
  display: inline-block;
  margin-left: 0.4rem;
  padding: 1px 7px;
  border-radius: 999px;
  border: 1px solid var(--color-line);
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
}
.ktv-controls {
  display: flex;
  gap: 0.4rem;
  flex-wrap: wrap;
}
.ktv-progress-row {
  display: flex;
  align-items: center;
  gap: 0.5rem;
  margin-top: 0.55rem;
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
  font-variant-numeric: tabular-nums;
  flex-wrap: wrap;
}
.ktv-progress {
  flex: 1;
  min-width: 6rem;
  height: 0.45rem;
  background: var(--color-line);
  border-radius: 999px;
  overflow: hidden;
  cursor: pointer;
}
.ktv-seek-actions {
  display: flex;
  align-items: center;
  gap: 0.3rem;
  flex: 0 0 auto;
}
.ktv-progress > i {
  display: block;
  height: 100%;
  background: var(--color-accent);
}
.ktv-side {
  display: flex;
  flex-direction: column;
  gap: 0.8rem;
}
.ktv-qr-card {
  text-align: center;
}
.ktv-qr-title {
  font-size: var(--fs-base);
  font-weight: 700;
  color: var(--color-ink);
  margin-bottom: 0.5rem;
}
.ktv-qr {
  width: 13rem;
  height: 13rem;
  margin: 0 auto;
  background: #fff;
  padding: 0.35rem;
  border-radius: 0.6rem;
  display: grid;
  place-items: center;
}
.ktv-qr :deep(svg) {
  width: 100%;
  height: 100%;
  display: block;
}
.ktv-qr-fallback {
  padding: 2rem 0.5rem;
  color: var(--color-ink-3);
  font-size: var(--fs-sm);
}
.ktv-qr-code {
  margin-top: 0.5rem;
  font-size: var(--fs-sm);
  color: var(--color-ink-2);
}
.ktv-qr-code b {
  font-size: var(--fs-title);
  color: var(--color-accent);
  letter-spacing: 0.12em;
}
.ktv-qr-url {
  margin-top: 0.35rem;
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
  word-break: break-all;
  line-height: 1.4;
}
.ktv-qr-hint {
  margin-top: 0.45rem;
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
  line-height: 1.5;
}
.ktv-queue-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: var(--fs-base);
  font-weight: 700;
  color: var(--color-ink);
  margin-bottom: 0.35rem;
}
.ktv-queue-count {
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
  font-weight: 400;
}
.ktv-queue-empty {
  font-size: var(--fs-sm);
  color: var(--color-ink-3);
  padding: 0.6rem 0;
  line-height: 1.5;
}
.ktv-queue-item {
  display: flex;
  align-items: center;
  gap: 0.4rem;
  padding: 0.42rem 0;
  border-bottom: 1px solid var(--color-line);
}
.ktv-queue-item:last-child {
  border-bottom: 0;
}
.ktv-queue-index {
  width: 1.3rem;
  text-align: center;
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
  flex-shrink: 0;
}
.ktv-queue-main {
  flex: 1;
  min-width: 0;
}
.ktv-queue-title {
  font-size: var(--fs-sm);
  color: var(--color-ink);
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.ktv-queue-sub {
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.ktv-toast {
  position: fixed;
  left: 50%;
  top: 4.3rem;
  transform: translateX(-50%);
  background: rgba(0, 0, 0, 0.84);
  color: #fff;
  padding: 0.55rem 1rem;
  border-radius: 999px;
  font-size: var(--fs-sm);
  z-index: 60;
  max-width: 86vw;
  text-align: center;
}

@keyframes ktv-orb-drift {
  from {
    transform: translate3d(0, 0, 0) scale(1);
  }
  to {
    transform: translate3d(8%, 6%, 0) scale(1.08);
  }
}
@keyframes ktv-disc-spin {
  to {
    transform: rotate(360deg);
  }
}
@keyframes ktv-eq-pulse {
  0% {
    transform: scaleY(0.32);
  }
  100% {
    transform: scaleY(1);
  }
}
/* TV / 大屏：让主舞台、队列和遥控焦点目标尽量一屏可见 */
html[data-tv='1'] .ktv-stage {
  gap: 0.6rem;
}
html[data-tv='1'] .ktv-head-title {
  font-size: var(--fs-lg);
}
html[data-tv='1'] .ktv-head-sub {
  font-size: var(--fs-mini);
}
html[data-tv='1'] .ktv-grid {
  grid-template-columns: minmax(0, 1fr) 20rem;
  gap: 0.75rem;
}
html[data-tv='1'] .ktv-player {
  padding: 0.65rem;
}
html[data-tv='1'] .ktv-media-wrap {
  aspect-ratio: auto;
  height: 46vh;
  min-height: 14rem;
  max-height: 26rem;
}
html[data-tv='1'] .ktv-btn {
  min-height: 2.6rem;
  padding: 0.5rem 0.85rem;
  font-size: var(--fs-sm);
}
html[data-tv='1'] .ktv-btn.small {
  min-height: 2.2rem;
  padding: 0.3rem 0.55rem;
  font-size: var(--fs-mini);
}
html[data-tv='1'] .ktv-btn.big {
  min-height: 3.2rem;
  padding: 0.8rem 1.4rem;
  font-size: var(--fs-lg);
}
html[data-tv='1'] .ktv-now {
  flex-wrap: nowrap;
  align-items: flex-end;
}
html[data-tv='1'] .ktv-controls {
  flex-wrap: nowrap;
  flex-shrink: 0;
}
html[data-tv='1'] .ktv-qr {
  width: 8.6rem;
  height: 8.6rem;
}
html[data-tv='1'] .ktv-qr-card {
  padding: 0.7rem;
}
html[data-tv='1'] .ktv-qr-title {
  font-size: var(--fs-sm);
  margin-bottom: 0.35rem;
}
html[data-tv='1'] .ktv-qr-code {
  margin-top: 0.35rem;
}
html[data-tv='1'] .ktv-qr-url {
  max-height: 2.8em;
  overflow: hidden;
}
html[data-tv='1'] .ktv-qr-hint {
  margin-top: 0.25rem;
}
html[data-tv='1'] .ktv-queue-item {
  padding: 0.36rem 0;
}
html[data-tv='1'] .ktv-queue-title {
  font-size: var(--fs-sm);
}

/* 应用内沉浸全屏：覆盖应用头部，只保留舞台与队列 */
.ktv-stage.is-fullscreen {
  position: fixed;
  top: 0;
  left: 0;
  width: 100%;
  height: 100%;
  box-sizing: border-box;
  z-index: 100;
  padding: 0.7rem 1rem 1rem;
  gap: 0.55rem;
  overflow: hidden;
  background-color: var(--color-base);
  background-image: radial-gradient(120% 120% at 50% 0%, var(--color-surface) 0%, var(--color-base) 72%);
}
.ktv-stage.is-fullscreen .ktv-head {
  flex: 0 0 auto;
}
.ktv-stage.is-fullscreen .ktv-grid {
  display: flex;
  flex-direction: row;
  align-items: stretch;
  flex: 1 1 auto;
  min-height: 0;
  gap: 0.8rem;
}
.ktv-stage.is-fullscreen .ktv-player {
  display: flex;
  flex-direction: column;
  flex: 1 1 auto;
  min-width: 0;
  height: auto;
  min-height: 0;
  padding: 0.5rem;
  background: #000;
  border-color: rgba(255, 255, 255, 0.08);
}
.ktv-stage.is-fullscreen .ktv-media-wrap {
  flex: 1 1 auto;
  min-height: 0;
  height: auto;
  aspect-ratio: auto;
  border-radius: 0.75rem;
}
.ktv-stage.is-fullscreen .ktv-video {
  width: 100%;
  height: 100%;
  object-fit: contain;
}
.ktv-stage.is-fullscreen .ktv-now {
  padding: 0.1rem 0.25rem 0;
}
.ktv-stage.is-fullscreen .ktv-now-title {
  color: #fff;
}
.ktv-stage.is-fullscreen .ktv-now-sub {
  color: rgba(255, 255, 255, 0.68);
}
.ktv-stage.is-fullscreen .ktv-badge {
  border-color: rgba(255, 255, 255, 0.22);
  color: rgba(255, 255, 255, 0.78);
}
.ktv-stage.is-fullscreen .ktv-btn {
  background: rgba(255, 255, 255, 0.08);
  border-color: rgba(255, 255, 255, 0.16);
  color: #fff;
}
.ktv-stage.is-fullscreen .ktv-btn:hover:not(:disabled) {
  background: rgba(255, 255, 255, 0.15);
  border-color: var(--color-accent);
}
.ktv-stage.is-fullscreen .ktv-btn.accent {
  background: var(--color-accent);
  border-color: transparent;
  color: var(--color-on-accent);
}
.ktv-stage.is-fullscreen .ktv-btn.on {
  color: var(--color-accent);
  border-color: var(--color-accent);
}
.ktv-stage.is-fullscreen .ktv-progress-row {
  color: rgba(255, 255, 255, 0.62);
  padding: 0 0.25rem;
}
.ktv-stage.is-fullscreen .ktv-progress {
  background: rgba(255, 255, 255, 0.18);
}
.ktv-stage.is-fullscreen .ktv-qr-card {
  display: none;
}
.ktv-stage.is-fullscreen .ktv-side {
  display: flex;
  flex-direction: column;
  flex: 0 0 19rem;
  min-height: 0;
}
.ktv-stage.is-fullscreen .ktv-queue-card {
  flex: 1 1 auto;
  min-height: 0;
  overflow: auto;
}

@media (max-width: 720px) {
  .ktv-audio-bg.has-lyrics {
    padding-bottom: 5.2rem;
  }
  .ktv-audio-bg.has-lyrics .ktv-disc {
    width: 3.4rem;
    height: 3.4rem;
    font-size: 1.3rem;
  }
  .ktv-audio-bg.has-lyrics .ktv-eq {
    display: none;
  }
  .ktv-media-lyrics {
    padding: 1.5rem 0.8rem 0.55rem;
  }
}
@media (max-width: 960px) {
  .ktv-stage.is-fullscreen .ktv-grid {
    grid-template-columns: 1fr;
  }
  .ktv-stage.is-fullscreen .ktv-side {
    display: none;
  }
}
@media (prefers-reduced-motion: reduce) {
  .ktv-bg-orb,
  .ktv-disc.spinning::after,
  .ktv-eq.on i {
    animation: none !important;
  }
}
</style>

<style>
/* 沉浸全屏需越过 App 主内容的 z-10 与 page-fade 层叠上下文，才能盖住 sticky 顶栏 */
html.ktv-fullscreen-open main {
  z-index: auto !important;
}
html.ktv-fullscreen-open .music-page {
  animation: none !important;
  opacity: 1 !important;
}
html.ktv-fullscreen-open body {
  overflow: hidden;
}
</style>