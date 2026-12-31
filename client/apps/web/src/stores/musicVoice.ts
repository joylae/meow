import { reactive } from 'vue'
import {
  ackSpeakerVoiceEvent,
  fetchSpeakerVoiceEvents,
  fetchSpeakerVoiceStatus,
  fetchTracks,
  onlineSearch,
  reportSpeakerVoiceState,
  setSpeakerVoiceEnabled,
  speakOnXiaomi,
  type MusicTrack,
  type SpeakerDevice,
  type SpeakerVoiceCommandInfo,
  type SpeakerVoiceEvent,
  type SpeakerVoiceHistoryEntry,
  type SpeakerVoiceStatus,
} from '@/api/music'
import {
  musicPlayer,
  nextTrack,
  playTrack,
  prevTrack,
  setOutput,
  setVoiceHold,
  stopPlayer,
  togglePlay,
  type PlayableTrack,
} from '@/stores/musicPlayer'

/**
 * 小爱语音指令桥（全局挂在 App.vue）。
 *
 * 后端 SpeakerVoice 轮询小爱对话记录并在命中音乐指令时打断小爱回答、排队事件；
 * 这里负责执行真正的 Meow 动作：搜索本地/在线曲目、切输出、播放、切歌、停止、TTS 回复。
 * 队列与播放态仍在 musicPlayer，避免把整个播放器搬到服务端。
 */
export const speakerVoiceUi = reactive({
  enabled: true,
  running: false,
  loggedIn: false,
  frontendActive: false,
  pendingEvents: 0,
  lastError: '',
  lastCommand: null as SpeakerVoiceCommandInfo | null,
  history: [] as SpeakerVoiceHistoryEntry[],
  deviceCount: 0,
})

let active = false
let eventTimer: ReturnType<typeof setInterval> | null = null
let heartbeatTimer: ReturnType<typeof setInterval> | null = null
let statusTimer: ReturnType<typeof setInterval> | null = null
let polling = false
let busy = false
let lastHeartbeatAt = 0
const seenIds = new Set<number>()

function applyStatus(st: SpeakerVoiceStatus) {
  speakerVoiceUi.enabled = !!st.enabled
  speakerVoiceUi.running = !!st.running
  speakerVoiceUi.loggedIn = !!st.loggedIn
  speakerVoiceUi.frontendActive = !!st.frontendActive
  speakerVoiceUi.pendingEvents = Number(st.pendingEvents || 0)
  speakerVoiceUi.lastError = st.lastError || ''
  speakerVoiceUi.lastCommand = st.lastCommand || null
  speakerVoiceUi.history = Array.isArray(st.history) ? st.history : []
  speakerVoiceUi.deviceCount = Number(st.deviceCount || 0)
  active = !!(st.enabled && st.loggedIn)
}

export async function refreshSpeakerVoiceBridgeStatus() {
  try {
    const st = await fetchSpeakerVoiceStatus()
    applyStatus(st)
    return st
  } catch {
    active = false
    return null
  }
}

function markSeen(id: number) {
  seenIds.add(id)
  if (seenIds.size > 80) {
    // 只需防重复执行，保留最近一批即可。
    const keep = Array.from(seenIds).slice(-40)
    seenIds.clear()
    for (const x of keep) seenIds.add(x)
  }
}

function deviceKey(d: SpeakerDevice): string {
  return d.deviceId || d.id || ''
}

function normalizeDevice(raw: SpeakerDevice): SpeakerDevice {
  const id = raw.deviceId || raw.id || ''
  return {
    ...raw,
    provider: 'xiaomi',
    id: raw.id || id,
    deviceId: id,
    online: raw.online !== false,
  }
}

function norm(s: string): string {
  return String(s || '')
    .toLowerCase()
    .replace(/[\s《》“”"'‘’·\-—_.,，。!！?？:：]/g, '')
}

interface VoiceIntent {
  raw: string
  title: string
  artist: string
  parts: string[]
}

/** 解析「歌手的歌」：周杰伦的晴天 → 歌手=周杰伦，歌名=晴天；避免把整句当歌名或命中错误翻唱。 */
function parseIntent(q: string): VoiceIntent {
  const raw = q.trim()
  const m = raw.match(/^(.+?)的(.+)$/)
  if (m) {
    const artist = m[1].trim()
    const title = m[2].replace(/^(?:一首歌|一首|首歌|首|歌曲)\s*/, '').trim()
    if (norm(artist) && norm(title)) {
      return { raw, title, artist, parts: [norm(title), norm(artist)].filter(Boolean) }
    }
  }
  return { raw, title: raw, artist: '', parts: raw.split(/[的\s]+/).map(norm).filter(Boolean) }
}

function scoreTrack(t: MusicTrack, intent: VoiceIntent, artistOnly: boolean): number {
  const title = norm(t.title)
  const artists = norm((t.artists || []).join(' '))
  const qn = norm(intent.raw)
  if (artistOnly) {
    if (artists && artists.includes(qn)) return 90
    if (title && title.includes(qn)) return 20
    return 0
  }
  const tq = norm(intent.title || intent.raw)
  const aq = norm(intent.artist)
  let sc = 0
  if (tq) {
    if (title && title === tq) sc += 100
    else if (title && title.includes(tq)) sc += 80
    else if (title && tq.includes(title)) sc += 55
  }
  if (aq) {
    if (artists && artists.includes(aq)) sc += 100
    else if (title && title.includes(aq)) sc += 35
    else if (artists && artists.length >= 2 && aq.includes(artists)) sc += 60
  } else if (qn) {
    if (artists && artists.includes(qn)) sc += 55
  }
  if (sc === 0) {
    for (const p of intent.parts) {
      if (!p) continue
      if (title && title.includes(p)) sc += 18
      if (artists && artists.includes(p)) sc += 14
    }
  }
  return sc
}

interface VoiceHit {
  track: PlayableTrack
  queue: PlayableTrack[]
  index: number
  score: number
}

function pickHit(items: MusicTrack[], intent: VoiceIntent, artistOnly: boolean): VoiceHit | null {
  let best = 0
  let idx = -1
  items.forEach((t, i) => {
    const sc = scoreTrack(t, intent, artistOnly)
    if (sc > best) {
      best = sc
      idx = i
    }
  })
  if (idx < 0) return null
  const queue = items.map((t) => ({ ...t }) as PlayableTrack)
  return { track: queue[idx], queue, index: idx, score: best }
}

async function findVoiceTrack(query: string, localOnly: boolean, artistOnly: boolean): Promise<VoiceHit | null> {
  const q = query.trim()
  if (!q) return null
  const intent = parseIntent(q)
  const localPromise = fetchTracks({ q: intent.title || q, pageSize: 12 })
    .then((r) => r.items || [])
    .catch(() => [] as MusicTrack[])
  if (localOnly) {
    const localItems = await localPromise
    return pickHit(localItems, intent, artistOnly)
  }
  const onlinePromise = onlineSearch(q)
    .then((r) => r.items || [])
    .catch(() => [] as MusicTrack[])
  const [localItems, onlineRaw] = await Promise.all([localPromise, onlinePromise])
  let onlineItems = onlineRaw.filter((t) => t && t.title).map((t) => ({ ...t, online: true }) as MusicTrack)
  if (artistOnly) {
    // 「播放周杰伦的歌」：只保留该歌手的歌，并把独唱曲排前面（各平台按关键词搜索时
    // 前几条常是合唱/Live；独唱优先能让歌单第一首更像用户想听的，同时整份结果继续连播）。
    const qn = norm(q)
    const belongs = (t: MusicTrack) => norm((t.artists || []).join(' ')).includes(qn)
    const rank = (t: MusicTrack) => {
      const artists = (t.artists || []).map(norm)
      if (artists.length === 1 && artists[0].includes(qn)) return 0
      if (artists.length > 0 && artists[0].includes(qn)) return 1
      return 2
    }
    onlineItems = onlineItems.filter(belongs).sort((a, b) => rank(a) - rank(b))
    localItems.splice(0, localItems.length, ...localItems.filter(belongs))
  }
  const localHit = pickHit(localItems, intent, artistOnly)
  const onlineHit = pickHit(onlineItems, intent, artistOnly)
  // 同分时优先在线：在线元数据更完整、时长/音质通常比本地测试曲更可靠；未命中再回退本地。
  if (localHit && onlineHit) return onlineHit.score >= localHit.score ? onlineHit : localHit
  return onlineHit || localHit
}

async function speakOnDevice(device: SpeakerDevice, text: string) {
  try {
    await speakOnXiaomi(device, text.slice(0, 160))
  } catch {
    /* TTS 是可选反馈，失败不阻塞指令结果 */
  }
}

async function replayCurrent() {
  const cur = musicPlayer.current
  if (!cur) return
  const q = musicPlayer.queue.length ? musicPlayer.queue : undefined
  const idx = musicPlayer.index >= 0 && musicPlayer.queue.length ? musicPlayer.index : undefined
  try {
    await playTrack(cur, q, idx)
  } catch {
    /* 恢复失败保持静默，避免覆盖主流程错误 */
  }
}

async function handlePlay(ev: SpeakerVoiceEvent, device: SpeakerDevice): Promise<{ ok: boolean; result: string }> {
  const query = (ev.query || '').trim()
  if (!query) return { ok: false, result: '没听清歌名' }
  const front = ev.front || {}
  const sameSpeaker = front.outputProvider === 'xiaomi' && front.outputDeviceId === deviceKey(device)
  const resumeOld = !!front.playing && !!musicPlayer.current && sameSpeaker
  const hit = await findVoiceTrack(query, !!ev.localOnly, !!ev.artistOnly)
  if (!hit) {
    const text = ev.localOnly ? `猫窝本地曲库没有找到${query}` : `猫窝没有找到${query}`
    await speakOnDevice(device, text)
    if (resumeOld) await replayCurrent()
    return { ok: false, result: text }
  }
  const artist = (hit.track.artists || []).join(' / ')
  // 后端已在小爱开口时立即打断它（阻止它播报“试听版”/云端曲库）；这里由猫窝用 TTS
  // 补一句确认再推流，避免点歌后完全没人说话、像被突然掐断。TTS 失败不阻塞播放。
  const say = ev.artistOnly
    ? `好的，在猫窝为你播放${query}的歌，从这里开始`
    : artist ? `好的，在猫窝为你播放，${artist}的${hit.track.title}` : `好的，在猫窝为你播放，${hit.track.title}`
  try {
    await speakOnDevice(device, say)
  } catch {
    /* TTS 失败直接出歌 */
  }
  await setOutput(device, { attachOnly: true })
  await playTrack(hit.track, hit.queue, hit.index)
  const queueNote = ev.artistOnly ? `（歌单 ${hit.queue.length} 首）` : ''
  return { ok: true, result: `播放 ${hit.track.title}${artist ? ' - ' + artist : ''}${queueNote}` }
}

async function handleStatus(ev: SpeakerVoiceEvent, device: SpeakerDevice): Promise<{ ok: boolean; result: string }> {
  const cur = musicPlayer.current
  const wasPlaying = !!ev.front?.playing && !!cur
  const artist = cur ? (cur.artists || []).join(' / ') : ''
  const text = cur ? `猫窝正在播放：${cur.title}${artist ? '，' + artist : ''}` : '猫窝当前没有在播放音乐'
  await speakOnDevice(device, text)
  if (wasPlaying && cur) await replayCurrent()
  return { ok: true, result: text }
}

async function handleVoiceEvent(ev: SpeakerVoiceEvent): Promise<{ ok: boolean; result: string }> {
  const device = normalizeDevice(ev.device)
  switch (ev.type) {
    case 'play':
      return handlePlay(ev, device)
    case 'next':
      if (!musicPlayer.queue.length) return { ok: false, result: '队列为空' }
      await nextTrack()
      return { ok: true, result: '下一首' }
    case 'prev':
      if (!musicPlayer.queue.length) return { ok: false, result: '队列为空' }
      await prevTrack()
      return { ok: true, result: '上一首' }
    case 'stop':
      stopPlayer()
      return { ok: true, result: '已停止播放' }
    case 'pause':
      if (!musicPlayer.playing) return { ok: true, result: '当前已是暂停' }
      await togglePlay()
      return { ok: true, result: '已暂停' }
    case 'resume':
      if (musicPlayer.playing) return { ok: true, result: '已在播放' }
      await togglePlay()
      return { ok: true, result: '继续播放' }
    case 'status':
      return handleStatus(ev, device)
    default:
      return { ok: false, result: '未知指令' }
  }
}

async function pollEvents() {
  if (!active || polling) return
  polling = true
  try {
    const r = await fetchSpeakerVoiceEvents()
    const events = r.events || []
    for (const ev of events) {
      if (seenIds.has(ev.id)) continue
      markSeen(ev.id)
      setVoiceHold(true)
      let ok = false
      let result = ''
      try {
        const res = await handleVoiceEvent(ev)
        ok = res.ok
        result = res.result
      } catch (e) {
        result = e instanceof Error ? e.message : String(e)
      } finally {
        setVoiceHold(false)
      }
      try {
        await ackSpeakerVoiceEvent(ev.id, ok, result)
      } catch {
        /* 下次轮询会重新拿到未 ack 的事件，已由 seenIds 去重 */
      }
      void refreshSpeakerVoiceBridgeStatus()
    }
  } catch {
    /* 后端暂不可用时保持静默，下一次轮询重试 */
  } finally {
    polling = false
  }
}

async function sendHeartbeat() {
  if (Date.now() - lastHeartbeatAt < 1500) return
  lastHeartbeatAt = Date.now()
  const out = musicPlayer.output
  const cur = musicPlayer.current
  try {
    await reportSpeakerVoiceState({
      outputProvider: out?.provider || 'local',
      outputDeviceId: out?.provider === 'xiaomi' ? out.deviceId || out.id || '' : '',
      outputName: out?.name || '',
      hasTrack: !!cur,
      playing: !!musicPlayer.playing,
      title: cur?.title || '',
      artist: (cur?.artists || []).join(' / '),
      queueLen: musicPlayer.queue.length,
      positionMs: Math.round(musicPlayer.positionMs || 0),
    })
  } catch {
    /* 心跳失败不影响播放，后端超时后自动暂停语音接管 */
  }
}

export function startMusicVoiceBridge() {
  if (typeof window === 'undefined') return
  if (eventTimer) return
  void refreshSpeakerVoiceBridgeStatus()
  void sendHeartbeat()
  eventTimer = window.setInterval(() => void pollEvents(), 700)
  heartbeatTimer = window.setInterval(() => void sendHeartbeat(), 3000)
  statusTimer = window.setInterval(() => void refreshSpeakerVoiceBridgeStatus(), 5000)
}

export function stopMusicVoiceBridge() {
  if (eventTimer) {
    clearInterval(eventTimer)
    eventTimer = null
  }
  if (heartbeatTimer) {
    clearInterval(heartbeatTimer)
    heartbeatTimer = null
  }
  if (statusTimer) {
    clearInterval(statusTimer)
    statusTimer = null
  }
  active = false
}

/** 供设置页切换开关后立即刷新桥接状态。 */
export async function setMusicVoiceEnabled(enabled: boolean) {
  try {
    const st = await setSpeakerVoiceEnabled(enabled)
    applyStatus(st)
    return st
  } catch {
    return null
  }
}
