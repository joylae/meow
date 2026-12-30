<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  addFavorite,
  addLxSource,
  addMusicSource,
  addToPlaylist,
  createPlaylist,
  deleteDownload,
  deleteLxSource,
  deleteMusicSource,
  deletePlaylist,
  downloadFileUrl,
  fetchDownloads,
  fetchFavorites,
  fetchHistory,
  fetchLxFromUrl,
  fetchLxSources,
  fetchMusicDiagnostics,
  testLxSource,
  updateLxSource,
  fetchMusicSources,
  fetchPlaylists,
  fetchTrack,
  fetchTracks,
  onlineSearch,
  removeFavorite,
  removeFromPlaylist,
  scanMusic,
  startDownload,
  type LxSource,
  type MusicDownload,
  type MusicPlaylist,
  type MusicRuntimeInfo,
  type MusicSource,
  type MusicTrack,
} from '@/api/music'
import {
  musicPlayer,
  nextTrack,
  playQueueItem,
  playTrack,
  prevTrack,
  removeQueueItem,
  restoreMusicSession,
  seekToMs,
  setRepeat,
  setVolume,
  togglePlay,
  toggleShuffle,
  type PlayableTrack,
} from '@/stores/musicPlayer'
import { findActiveLineIndex, formatTime, parseLyrics } from '@/utils/lyrics'
import KtvStage from '@/components/music/KtvStage.vue'

type Tab = 'library' | 'online' | 'playlists' | 'ktv' | 'settings'
const TABS: { id: Tab; label: string }[] = [
  { id: 'library', label: '曲库' },
  { id: 'online', label: '在线' },
  { id: 'playlists', label: '歌单' },
  { id: 'ktv', label: 'KTV' },
  { id: 'settings', label: '来源与设置' },
]

const route = useRoute()
const router = useRouter()

const tab = ref<Tab>(normalizeTab(route.query.tab))

function normalizeTab(v: unknown): Tab {
  const s = String(v || '')
  if (s === 'online' || s === 'playlists' || s === 'ktv' || s === 'settings') return s
  return 'library'
}

function setTab(t: Tab) {
  tab.value = t
  const q: Record<string, string> = {}
  if (t !== 'library') q.tab = t
  if (route.query.now === '1') q.now = '1'
  void router.replace({ path: '/music', query: q })
}

watch(
  () => route.query.tab,
  (v) => {
    const t = normalizeTab(v)
    if (t !== tab.value) tab.value = t
  },
)

const toastMsg = ref('')
let toastTimer: number | undefined
function toast(msg: string) {
  toastMsg.value = msg
  if (toastTimer) window.clearTimeout(toastTimer)
  toastTimer = window.setTimeout(() => {
    toastMsg.value = ''
  }, 2600)
}

// ------------------------------------------------------------ 曲库

const sources = ref<MusicSource[]>([])
const runtime = ref<MusicRuntimeInfo | null>(null)
const tracks = ref<MusicTrack[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 80
const libQuery = ref('')
const sourceFilter = ref('')
const kindFilter = ref<'all' | 'audio' | 'mv'>('all')
const loadingTracks = ref(false)
const scanning = ref(false)
const libError = ref('')
let queryTimer: number | undefined
const trackCache = reactive(new Map<string, MusicTrack>())

async function loadLibrary() {
  loadingTracks.value = true
  libError.value = ''
  try {
    const r = await fetchTracks({
      q: libQuery.value.trim(),
      source: sourceFilter.value,
      kind: kindFilter.value === 'all' ? '' : kindFilter.value,
      page: page.value,
      pageSize,
    })
    tracks.value = r.items || []
    total.value = r.total || 0
    for (const t of tracks.value) trackCache.set(t.id, t)
  } catch (e) {
    libError.value = e instanceof Error ? e.message : String(e)
    tracks.value = []
    total.value = 0
  } finally {
    loadingTracks.value = false
  }
}

function onQueryInput() {
  if (queryTimer) window.clearTimeout(queryTimer)
  queryTimer = window.setTimeout(() => {
    page.value = 1
    void loadLibrary()
  }, 280)
}

function changePage(delta: number) {
  const pages = Math.max(1, Math.ceil(total.value / pageSize))
  const next = Math.min(pages, Math.max(1, page.value + delta))
  if (next === page.value) return
  page.value = next
  void loadLibrary()
}

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / pageSize)))

async function loadSources() {
  try {
    const r = await fetchMusicSources()
    sources.value = r.sources || []
    runtime.value = r.runtime || null
  } catch {
    /* 页面其他区仍可用 */
  }
}

const newSourcePath = ref('')
const newSourceName = ref('')
const addingSource = ref(false)
async function onAddSource() {
  const p = newSourcePath.value.trim()
  if (!p || addingSource.value) return
  addingSource.value = true
  try {
    const r = await addMusicSource(p, newSourceName.value.trim())
    if (!r.ok) throw new Error(r.msg || '添加失败')
    newSourcePath.value = ''
    newSourceName.value = ''
    toast('已添加音乐目录，开始扫描…')
    await loadSources()
    await onScan()
  } catch (e) {
    toast(e instanceof Error ? e.message : '添加失败')
  } finally {
    addingSource.value = false
  }
}

async function onRemoveSource(id: string, name: string) {
  if (!window.confirm(`移除音乐目录「${name}」？已扫描的该目录曲目会从曲库移除，歌单里的引用保留。`)) return
  try {
    await deleteMusicSource(id)
    await loadSources()
    await loadLibrary()
    toast('已移除来源')
  } catch (e) {
    toast(e instanceof Error ? e.message : '移除失败')
  }
}

async function onScan() {
  if (scanning.value) return
  scanning.value = true
  try {
    const r = await scanMusic()
    toast(`扫描完成：${r.tracks} 首${r.errors ? `，${r.errors} 个文件跳过` : ''}（${r.elapsedMs || 0}ms）`)
    page.value = 1
    await loadLibrary()
  } catch (e) {
    toast(e instanceof Error ? e.message : '扫描失败')
  } finally {
    scanning.value = false
  }
}

function isFav(id: string) {
  return favorites.value.includes(id)
}

async function toggleFav(track: MusicTrack) {
  try {
    if (isFav(track.id)) {
      const r = await removeFavorite(track.id)
      favorites.value = r.favorites || []
    } else {
      const r = await addFavorite(track.id)
      favorites.value = r.favorites || []
    }
  } catch (e) {
    toast(e instanceof Error ? e.message : '收藏失败')
  }
}

// ------------------------------------------------------------ 收藏/歌单/历史/下载

const favorites = ref<string[]>([])
const playlists = ref<MusicPlaylist[]>([])
const history = ref<{ trackId: string; at: number; posMs: number }[]>([])
const historyTracks = ref<MusicTrack[]>([])
const downloads = ref<MusicDownload[]>([])
const lxSources = ref<LxSource[]>([])
const diag = ref<Record<string, unknown> | null>(null)
const activePlaylistId = ref('')
const playlistTracks = ref<MusicTrack[]>([])

const favoriteTracks = computed(() => {
  const ids = favorites.value
  const found: MusicTrack[] = []
  for (const id of ids) {
    const t = trackCache.get(id)
    if (t) found.push(t)
  }
  return found
})

const activePlaylist = computed(() => playlists.value.find((p) => p.id === activePlaylistId.value) || null)

async function resolveTracks(ids: string[]): Promise<MusicTrack[]> {
  const out: MusicTrack[] = []
  const seen = new Set<string>()
  for (const id of ids.slice(0, 500)) {
    if (!id || seen.has(id)) continue
    seen.add(id)
    let t = trackCache.get(id)
    if (!t) {
      try {
        const r = await fetchTrack(id)
        if (r.item) {
          t = r.item
          trackCache.set(id, t)
        }
      } catch {
        /* 曲目可能已删除 */
      }
    }
    if (t) out.push(t)
  }
  return out
}

async function loadPlaylists() {
  try {
    const r = await fetchPlaylists()
    playlists.value = r.playlists || []
    if (!activePlaylistId.value && playlists.value.length) activePlaylistId.value = playlists.value[0].id
    await loadActivePlaylist()
  } catch {
    /* ignore */
  }
}

async function loadActivePlaylist() {
  if (!activePlaylistId.value) {
    playlistTracks.value = []
    return
  }
  const p = playlists.value.find((x) => x.id === activePlaylistId.value)
  if (!p) {
    playlistTracks.value = []
    return
  }
  playlistTracks.value = await resolveTracks(p.trackIds || [])
}

async function selectPlaylist(id: string) {
  activePlaylistId.value = id
  await loadActivePlaylist()
}

const newPlaylistName = ref('')
async function onCreatePlaylist() {
  const name = newPlaylistName.value.trim()
  if (!name) return
  try {
    const r = await createPlaylist(name)
    playlists.value = r.playlists || []
    newPlaylistName.value = ''
    const created = playlists.value[playlists.value.length - 1]
    if (created) activePlaylistId.value = created.id
    toast('已创建歌单')
  } catch (e) {
    toast(e instanceof Error ? e.message : '创建失败')
  }
}

async function onDeletePlaylist(id: string) {
  if (!window.confirm('删除这个歌单？曲库里的歌曲不受影响。')) return
  try {
    const r = await deletePlaylist(id)
    playlists.value = r.playlists || []
    if (activePlaylistId.value === id) activePlaylistId.value = playlists.value[0]?.id || ''
    await loadActivePlaylist()
  } catch (e) {
    toast(e instanceof Error ? e.message : '删除失败')
  }
}

async function loadHistory() {
  try {
    const r = await fetchHistory()
    history.value = r.items || []
    const ids = history.value.slice(0, 50).map((h) => h.trackId)
    const fetched = await resolveTracks(ids)
    const map = new Map(fetched.map((t) => [t.id, t]))
    historyTracks.value = ids.map((id) => map.get(id)).filter((t): t is MusicTrack => !!t)
  } catch {
    /* ignore */
  }
}

async function loadDownloads() {
  try {
    const r = await fetchDownloads()
    downloads.value = r.items || []
  } catch {
    /* ignore */
  }
}

async function loadLx() {
  try {
    const r = await fetchLxSources()
    lxSources.value = r.sources || []
    if (r.runtime) runtime.value = r.runtime
  } catch {
    /* ignore */
  }
}

async function loadDiagnostics() {
  try {
    diag.value = await fetchMusicDiagnostics()
  } catch {
    /* ignore */
  }
}

const diagLxEnabled = computed(() => lxSources.value.filter((s) => s.enabled).length)
const diagPlatforms = computed(() => {
  const set = new Set<string>()
  for (const s of lxSources.value) {
    if (s.enabled) for (const p of s.platforms || []) set.add(p)
  }
  return Array.from(set)
})
const diagRecentLogs = computed(() => {
  const r = (diag.value?.recentLogs || {}) as Record<string, { at: number; level: string; text: string }[]>
  const rows = [...(r.music || []), ...(r.lx || []), ...(r.ktv || [])]
  return rows.slice(-8).reverse()
})
const diagMetrics = computed(() => (diag.value?.metrics || {}) as Record<string, number>)
async function copyDiagnostics() {
  try {
    await navigator.clipboard.writeText(JSON.stringify(diag.value || {}, null, 2))
    toast('诊断信息已复制')
  } catch {
    toast('复制失败，可长按下方诊断内容选择复制')
  }
}

async function onDeleteDownload(d: MusicDownload) {
  try {
    await deleteDownload(d.id)
    await loadDownloads()
  } catch (e) {
    toast(e instanceof Error ? e.message : '删除失败')
  }
}

// 加入歌单弹框
const playlistTarget = ref<MusicTrack | null>(null)
const addToPlaylistBusy = ref(false)
async function addTargetToPlaylist(id: string) {
  const t = playlistTarget.value
  if (!t || addToPlaylistBusy.value) return
  addToPlaylistBusy.value = true
  try {
    const r = await addToPlaylist(id, t.id)
    if (!r.ok) throw new Error('加入失败')
    playlists.value = playlists.value.map((p) => (p.id === id && r.playlist ? r.playlist : p))
    await loadActivePlaylist()
    toast(`已加入歌单「${playlists.value.find((p) => p.id === id)?.name || ''}」`)
    playlistTarget.value = null
  } catch (e) {
    toast(e instanceof Error ? e.message : '加入失败')
  } finally {
    addToPlaylistBusy.value = false
  }
}

async function removeTrackFromActive(track: MusicTrack) {
  const p = activePlaylist.value
  if (!p) return
  try {
    await removeFromPlaylist(p.id, track.id)
    await loadPlaylists()
    if (activePlaylistId.value) await selectPlaylist(activePlaylistId.value)
  } catch (e) {
    toast(e instanceof Error ? e.message : '移除失败')
  }
}

// ------------------------------------------------------------ 在线

const onlineKeyword = ref('')
const onlineItems = ref<MusicTrack[]>([])
const onlineErrors = ref<string[]>([])
const onlineLoading = ref(false)
const onlineSearched = ref(false)
const onlineInfo = ref('')
const onlineStats = ref<{ kind: string; label: string; count: number }[]>([])

async function doOnlineSearch() {
  const kw = onlineKeyword.value.trim()
  if (!kw || onlineLoading.value) return
  onlineLoading.value = true
  onlineSearched.value = true
  onlineErrors.value = []
  onlineInfo.value = ''
  onlineStats.value = []
  try {
    const r = await onlineSearch(kw)
    onlineItems.value = r.items || []
    onlineErrors.value = r.errors || []
    const c = r.counts || {}
    const parts: string[] = []
    const stats: { kind: string; label: string; count: number }[] = []
    if (c.wy) {
      parts.push(`网易云 ${c.wy}`)
      stats.push({ kind: 'wy', label: '网易云', count: c.wy })
    }
    if (c.tx) {
      parts.push(`QQ 音乐 ${c.tx}`)
      stats.push({ kind: 'tx', label: 'QQ 音乐', count: c.tx })
    }
    if (c.kg) {
      parts.push(`酷狗 ${c.kg}`)
      stats.push({ kind: 'kg', label: '酷狗', count: c.kg })
    }
    if (c.itunes) {
      parts.push(`公开试听 ${c.itunes}`)
      stats.push({ kind: 'itunes', label: '公开试听', count: c.itunes })
    }
    onlineStats.value = stats
    onlineInfo.value = parts.length
      ? parts.join(' · ')
      : `网易云 ${r.netease || 0} 首 · 公开试听 ${r.itunes || 0} 首`
    if (!onlineItems.value.length) {
      toast(r.errors?.length ? '在线源暂不可用，请检查网络或稍后重试' : '没有搜索到在线歌曲')
    }
  } catch (e) {
    onlineItems.value = []
    toast(e instanceof Error ? e.message : '在线搜索失败')
  } finally {
    onlineLoading.value = false
  }
}

function lxCan(platform: string): boolean {
  const enabled = lxSources.value.filter((s) => s.enabled)
  if (!enabled.length) return false
  if (platform === 'wy' || platform === 'tx' || platform === 'kg' || platform === 'kw' || platform === 'mg') {
    const known = enabled.some((s) => (s.platforms || []).length > 0)
    if (!known) return true
    return enabled.some((s) => (s.platforms || []).includes(platform))
  }
  return false
}

function playOnline(track: MusicTrack) {
  if (track.lxCapable && !track.previewUrl && !lxCan(track.platform || 'wy')) {
    if (!lxSources.value.some((s) => s.enabled)) {
      toast('播放在线曲目需要先导入并启用洛雪源（来源与设置 → 洛雪源）')
    } else {
      const label = track.platform === 'tx' ? 'QQ 音乐' : track.platform === 'kg' ? '酷狗' : '该平台'
      toast(`当前洛雪源不支持 ${label}，请导入支持该平台的源或切换其他结果`)
    }
  }
  void playTrack({ ...track, online: true })
}

// ------------------------------------------------------------ 洛雪源导入

const lxName = ref('')
const lxScript = ref('')
const lxUrl = ref('')
const lxBusy = ref(false)
const lxPlatforms = ref('')
const lxImportMode = ref<'file' | 'url' | 'paste'>('url')
const lxFileName = ref('')
const lxFileInput = ref<HTMLInputElement | null>(null)

function lxStatusLabel(status: string): string {
  if (status === 'ready') return '可用'
  if (status === 'error') return '校验失败'
  if (status === 'saved') return '已保存'
  return status || '未校验'
}

function lxStatusClass(status: string): string {
  if (status === 'ready') return 'ok'
  if (status === 'error') return 'bad'
  return 'warn'
}

function inspectMessage(insp?: { ok?: boolean; platforms?: string[]; msg?: string }) {
  if (insp?.ok) return `已识别平台：${(insp.platforms || []).join(', ') || '无'}`
  return insp?.msg || '源已保存，但运行时未就绪（需要 Node 运行时）'
}

function applyLxFileText(name: string, text: string) {
  const cleaned = String(text || '').replace(/^\uFEFF/, '')
  if (!cleaned.trim()) {
    toast('源文件是空的')
    return
  }
  lxScript.value = cleaned
  lxFileName.value = name
  if (!lxName.value.trim()) lxName.value = name.replace(/\.(js|mjs|txt)$/i, '')
  lxPlatforms.value = ''
  toast(`已读取 ${name}，点击「导入并校验」完成导入`)
}

function readLxFile(file: File) {
  const reader = new FileReader()
  reader.onload = () => applyLxFileText(file.name, String(reader.result || ''))
  reader.onerror = () => toast('读取文件失败')
  reader.readAsText(file, 'utf-8')
}

function onLxFileChange(e: Event) {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (file) readLxFile(file)
}

function pickLxFile() {
  const bridge = (window as unknown as { meowTv?: { pickFile?: () => void } }).meowTv
  // TV 遥控器 OK 是合成 click，input.click() 不会弹系统选择器；新壳走原生 pickFile。
  if (bridge && typeof bridge.pickFile === 'function') {
    ;(window as unknown as { __meowTvFilePicked?: (raw: string) => void }).__meowTvFilePicked = (raw: string) => {
      let r: { ok?: boolean; cancelled?: boolean; name?: string; data?: string; error?: string } | null = null
      try {
        r = typeof raw === 'string' ? JSON.parse(raw) : (raw as typeof r)
      } catch {
        r = null
      }
      if (!r || r.cancelled) return
      if (!r.ok) {
        toast(r.error || '读取文件失败')
        return
      }
      try {
        const bin = atob(String(r.data || ''))
        const bytes = new Uint8Array(bin.length)
        for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i)
        applyLxFileText(String(r.name || 'LX 源.js'), new TextDecoder('utf-8').decode(bytes))
      } catch (err) {
        toast(err instanceof Error ? err.message : '读取文件失败')
      }
    }
    try {
      bridge.pickFile()
      return
    } catch {
      /* 老壳没有原生选择器时退回 input */
    }
  }
  lxFileInput.value?.click()
}

async function onAddLxSource() {
  if (!lxScript.value.trim() || lxBusy.value) return
  lxBusy.value = true
  try {
    const r = await addLxSource(lxName.value.trim() || 'LX 源', lxScript.value)
    if (!r.ok) throw new Error(r.msg || '导入失败')
    lxName.value = ''
    lxScript.value = ''
    lxFileName.value = ''
    await loadLx()
    lxPlatforms.value = inspectMessage(r.inspect)
    toast(r.inspect?.ok ? '洛雪源已导入并可用' : lxPlatforms.value)
    await loadDiagnostics()
  } catch (e) {
    toast(e instanceof Error ? e.message : '导入失败')
  } finally {
    lxBusy.value = false
  }
}

async function onFetchLxUrl() {
  const url = lxUrl.value.trim()
  if (!url || lxBusy.value) return
  lxBusy.value = true
  try {
    const r = await fetchLxFromUrl(url, lxName.value.trim())
    if (!r.ok) throw new Error(r.msg || '拉取失败')
    lxUrl.value = ''
    lxName.value = ''
    await loadLx()
    lxPlatforms.value = inspectMessage(r.inspect)
    toast(r.inspect?.ok ? '远程洛雪源已导入并可用' : lxPlatforms.value)
    await loadDiagnostics()
  } catch (e) {
    toast(e instanceof Error ? e.message : '拉取失败')
  } finally {
    lxBusy.value = false
  }
}

async function onTestLx(s: LxSource) {
  try {
    const r = await testLxSource(s.id)
    await loadLx()
    lxPlatforms.value = `${s.name}：${inspectMessage(r.inspect)}`
    toast(r.ok ? `校验通过：${(r.inspect?.platforms || []).join(', ') || '无平台'}` : r.msg || '校验失败')
    await loadDiagnostics()
  } catch (e) {
    toast(e instanceof Error ? e.message : '校验失败')
  }
}

async function onToggleLx(s: LxSource) {
  try {
    const r = await updateLxSource('toggle', s.id, { enabled: !s.enabled })
    if (!r.ok) throw new Error(r.msg || '操作失败')
    lxSources.value = r.sources || []
    toast(s.enabled ? `已停用 ${s.name}` : `已启用 ${s.name}`)
  } catch (e) {
    toast(e instanceof Error ? e.message : '操作失败')
  }
}

async function onMoveLx(s: LxSource, direction: number) {
  try {
    const r = await updateLxSource('move', s.id, { direction })
    if (!r.ok) throw new Error(r.msg || '移动失败')
    lxSources.value = r.sources || []
  } catch (e) {
    toast(e instanceof Error ? e.message : '移动失败')
  }
}

async function onDeleteLx(id: string, name: string) {
  if (!window.confirm(`删除洛雪源「${name}」？`)) return
  try {
    await deleteLxSource(id)
    await loadLx()
    toast('已删除洛雪源')
    await loadDiagnostics()
  } catch (e) {
    toast(e instanceof Error ? e.message : '删除失败')
  }
}

// ------------------------------------------------------------ 正在播放

const nowOpen = ref(route.query.now === '1')
const nowLyric = computed(() => parseLyrics(musicPlayer.current?.lyricText || ''))
const nowActiveLine = computed(() => findActiveLineIndex(nowLyric.value.lines, musicPlayer.positionMs))
const nowLyricWindow = computed(() => {
  const lines = nowLyric.value.lines
  if (!lines.length) return []
  const idx = nowActiveLine.value
  const start = Math.max(0, idx - 1)
  const end = Math.min(lines.length, start + 8)
  return lines.slice(start, Math.max(end, start + 1))
})
const nowProgressPct = computed(() => {
  const d = musicPlayer.durationMs || 0
  return d > 0 ? Math.min(100, Math.max(0, (musicPlayer.positionMs / d) * 100)) : 0
})
const viaText = computed(() => {
  const c = musicPlayer.current
  if (!c) return ''
  return c.online ? c.sourceLabel || '在线源' : c.sourceName || '本地曲库'
})

function openNow() {
  nowOpen.value = true
}
function closeNow() {
  nowOpen.value = false
  if (route.query.now === '1') {
    const q = { ...route.query }
    delete q.now
    void router.replace({ path: '/music', query: q })
  }
}

const showRawDiag = ref(false)

function onNowKey(e: KeyboardEvent) {
  if (e.key !== 'Escape') return
  if (playlistTarget.value) {
    playlistTarget.value = null
    return
  }
  if (nowOpen.value) closeNow()
}

function onSeekInput(e: Event) {
  const v = Number((e.target as HTMLInputElement).value || 0)
  seekToMs(v)
}

function onVolumeInput(e: Event) {
  const v = Number((e.target as HTMLInputElement).value || 0)
  setVolume(v / 100)
}

function toggleRepeatMode() {
  const cur = musicPlayer.repeat
  setRepeat(cur === 'off' ? 'all' : cur === 'all' ? 'one' : 'off')
}

function repeatLabel(): string {
  if (musicPlayer.repeat === 'one') return '单曲循环'
  if (musicPlayer.repeat === 'all') return '列表循环'
  return '顺序播放'
}

async function downloadCurrent() {
  const c = musicPlayer.current
  if (!c) return
  if (!c.online) {
    toast('本地曲库文件已在设备上，无需下载')
    return
  }
  if (!c.resolvedUrl) {
    toast('请先播放一次以解析在线地址')
    return
  }
  try {
    const r = await startDownload({
      url: c.resolvedUrl,
      title: c.title,
      artist: (c.artists || []).join(' / '),
      ext: c.resolvedExt || 'mp3',
    })
    if (!r.ok) throw new Error(r.msg || '下载失败')
    toast('已加入下载队列，可在 来源与设置 查看')
    await loadDownloads()
  } catch (e) {
    toast(e instanceof Error ? e.message : '下载失败')
  }
}

function playFromLibrary(track: MusicTrack, list: MusicTrack[] = tracks.value) {
  const idx = list.findIndex((t) => t.id === track.id)
  const queue: PlayableTrack[] = list.map((t) => ({ ...t }))
  void playTrack({ ...track }, queue, idx >= 0 ? idx : 0)
}

function playFavorites() {
  if (!favoriteTracks.value.length) return
  const list = favoriteTracks.value
  playFromLibrary(list[0], list)
}

function playPlaylist() {
  if (!playlistTracks.value.length) return
  playFromLibrary(playlistTracks.value[0], playlistTracks.value)
}

function onNowEvent() {
  openNow()
}

function downloadUrl(d: MusicDownload) {
  return downloadFileUrl(d.id)
}

function fmtBytes(n?: number) {
  if (!n) return ''
  if (n > 1024 * 1024) return `${(n / 1024 / 1024).toFixed(1)} MB`
  if (n > 1024) return `${(n / 1024).toFixed(0)} KB`
  return `${n} B`
}

let refreshTimer: number | undefined
onMounted(async () => {
  window.addEventListener('keydown', onNowKey)
  window.addEventListener('meow:music-now', onNowEvent)
  restoreMusicSession()
  await loadSources()
  await Promise.all([
    loadLibrary(),
    fetchFavorites()
      .then((r) => {
        favorites.value = r.favorites || []
      })
      .catch(() => {}),
    loadPlaylists(),
    loadHistory(),
    loadDownloads(),
    loadLx(),
    loadDiagnostics(),
  ])
  refreshTimer = window.setInterval(() => {
    if (tab.value === 'settings' || tab.value === 'playlists') {
      void loadDownloads()
    }
  }, 3000)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onNowKey)
  window.removeEventListener('meow:music-now', onNowEvent)
  if (refreshTimer) window.clearInterval(refreshTimer)
  if (queryTimer) window.clearTimeout(queryTimer)
  if (toastTimer) window.clearTimeout(toastTimer)
})
</script>

<template>
  <div class="music-page">
    <div class="music-head">
      <div class="music-head-title">
        <span class="music-logo" aria-hidden="true">♪</span>
        <span>音乐</span>
      </div>
      <div class="music-tabs" role="tablist" aria-label="音乐分区">
        <button
          v-for="t in TABS"
          :key="t.id"
          type="button"
          role="tab"
          class="music-tab"
          :class="{ on: tab === t.id }"
          :aria-selected="tab === t.id"
          @click="setTab(t.id)"
        >
          {{ t.label }}
        </button>
      </div>
    </div>

    <!-- 曲库 -->
    <section v-if="tab === 'library'" class="music-section">
      <div class="music-toolbar">
        <input
          v-model="libQuery"
          class="music-input grow"
          placeholder="搜索本地曲库：歌名、歌手、专辑"
          @input="onQueryInput"
          @keydown.enter="loadLibrary()"
        />
        <select v-model="sourceFilter" class="music-select" @change="page = 1; loadLibrary()">
          <option value="">全部来源</option>
          <option v-for="s in sources" :key="s.id" :value="s.id">{{ s.name }}</option>
        </select>
        <select v-model="kindFilter" class="music-select" @change="page = 1; loadLibrary()">
          <option value="all">音频 + MV</option>
          <option value="audio">仅音频</option>
          <option value="mv">仅 MV</option>
        </select>
        <button type="button" class="music-btn accent" :disabled="scanning" @click="onScan()">
          {{ scanning ? '扫描中…' : '重新扫描' }}
        </button>
      </div>

      <div v-if="!sources.length" class="music-empty card-panel">
        <div class="music-empty-title">还没有音乐目录</div>
        <p class="music-empty-hint">
          添加一个本机/设备上可访问的音乐文件夹，扫描后即可在这里听歌、看歌词，KTV 也会复用同一份曲库。
        </p>
        <button type="button" class="music-btn accent" @click="setTab('settings')">去添加音乐目录</button>
      </div>

      <template v-else>
        <div class="music-meta-row">
          <span>共 {{ total }} 首</span>
          <span v-if="page > 1 || totalPages > 1">第 {{ page }} / {{ totalPages }} 页</span>
          <span v-if="libError" class="music-err">{{ libError }}</span>
          <span class="grow" />
          <button type="button" class="music-btn small" @click="loadLibrary()">刷新</button>
        </div>

        <div v-if="loadingTracks" class="music-loading">正在读取曲库…</div>
        <div v-else-if="!tracks.length" class="music-empty card-panel">
          <div class="music-empty-title">曲库为空</div>
          <p class="music-empty-hint">检查音乐目录里是否有 mp3 / flac / m4a / wav 等文件，然后点「重新扫描」。</p>
        </div>
        <div v-else class="music-list card-panel">
          <div v-for="(t, i) in tracks" :key="t.id" class="music-row" :class="{ playing: musicPlayer.current?.id === t.id }">
            <button type="button" class="music-row-play" title="播放" @click="playFromLibrary(t)">▶</button>
            <div class="music-row-main">
              <div class="music-row-title">
                {{ t.title }}
                <span v-if="t.mediaKind === 'mv'" class="music-badge">MV</span>
                <span v-if="t.ktv?.vocalMode === 'separate'" class="music-badge">分轨</span>
                <span v-if="t.hasLyrics" class="music-badge">歌词</span>
              </div>
              <div class="music-row-sub">
                {{ (t.artists || []).join(' / ') || '未知歌手' }}
                <span v-if="t.sourceName"> · {{ t.sourceName }}</span>
                <span v-if="t.ext"> · {{ t.ext.toUpperCase() }}</span>
              </div>
            </div>
            <button type="button" class="music-icon-btn" :class="{ on: isFav(t.id) }" :title="isFav(t.id) ? '取消收藏' : '收藏'" @click="toggleFav(t)">
              {{ isFav(t.id) ? '★' : '☆' }}
            </button>
            <button type="button" class="music-icon-btn" title="加入歌单" @click="playlistTarget = t">＋</button>
            <span class="music-row-index">{{ (page - 1) * pageSize + i + 1 }}</span>
          </div>
        </div>

        <div v-if="totalPages > 1" class="music-pager">
          <button type="button" class="music-btn small" :disabled="page <= 1" @click="changePage(-1)">上一页</button>
          <span>{{ page }} / {{ totalPages }}</span>
          <button type="button" class="music-btn small" :disabled="page >= totalPages" @click="changePage(1)">下一页</button>
        </div>
      </template>
    </section>

    <!-- 在线 -->
    <section v-else-if="tab === 'online'" class="music-section">
      <div class="music-toolbar">
        <input
          v-model="onlineKeyword"
          class="music-input grow"
          placeholder="搜索歌名 / 歌手：网易云 · QQ 音乐 · 酷狗 · 公开试听"
          @keydown.enter="doOnlineSearch()"
        />
        <button type="button" class="music-btn accent" :disabled="onlineLoading" @click="doOnlineSearch()">
          {{ onlineLoading ? '搜索中…' : '搜索' }}
        </button>
      </div>
      <div class="music-online-bar">
        <template v-if="onlineStats.length">
          <span v-for="st in onlineStats" :key="st.kind" class="music-stat-chip" :class="`st-${st.kind}`">
            {{ st.label }} <b>{{ st.count }}</b>
          </span>
        </template>
        <span v-else-if="onlineInfo" class="music-note">{{ onlineInfo }}</span>
        <span v-if="onlineErrors.length" class="music-err">部分源失败：{{ onlineErrors.join('；') }}</span>
        <span v-if="!lxSources.length" class="music-note">
          还没导入洛雪源：
          <button type="button" class="music-link" @click="setTab('settings')">去导入</button>
        </span>
      </div>
      <div v-if="onlineLoading" class="music-loading">正在搜索在线源…</div>
      <div v-else-if="onlineSearched && !onlineItems.length" class="music-empty card-panel">
        <div class="music-empty-title">没有结果</div>
        <p class="music-empty-hint">换一个关键词，或检查当前网络与 Node 运行时 / 洛雪源状态。</p>
      </div>
      <div v-else-if="onlineItems.length" class="music-list card-panel">
        <div v-for="t in onlineItems" :key="t.id" class="music-row">
          <button type="button" class="music-row-play" title="播放" @click="playOnline(t)">▶</button>
          <img v-if="t.coverUrl" :src="t.coverUrl" class="music-cover-sm" alt="" loading="lazy" />
          <div v-else class="music-cover-sm music-cover-ph" aria-hidden="true">♪</div>
          <div class="music-row-main">
            <div class="music-row-title">
              {{ t.title }}
              <span class="music-badge">{{ t.sourceLabel || t.platform }}</span>
            </div>
            <div class="music-row-sub">{{ (t.artists || []).join(' / ') }}<span v-if="t.album"> · {{ t.album }}</span></div>
          </div>
          <span v-if="t.durationMs" class="music-row-dur">{{ formatTime(t.durationMs) }}</span>
          <button type="button" class="music-btn small" @click="playlistTarget = t">＋歌单</button>
        </div>
      </div>
    </section>

    <!-- 歌单 / 收藏 / 历史 -->
    <section v-else-if="tab === 'playlists'" class="music-section">
      <div class="music-playlist-grid">
        <aside class="card-panel music-playlist-side">
          <div class="music-side-title">歌单</div>
          <button
            v-for="p in playlists"
            :key="p.id"
            type="button"
            class="music-pl-item"
            :class="{ on: activePlaylistId === p.id }"
            @click="selectPlaylist(p.id)"
          >
            <span class="grow">{{ p.name }}</span>
            <span class="music-count">{{ p.trackIds?.length || 0 }}</span>
          </button>
          <div v-if="!playlists.length" class="music-side-empty">还没有歌单</div>
          <div class="music-pl-create">
            <input v-model="newPlaylistName" class="music-input" placeholder="新歌单名称" @keydown.enter="onCreatePlaylist()" />
            <button type="button" class="music-btn small accent" @click="onCreatePlaylist()">新建</button>
          </div>

          <div class="music-side-title" style="margin-top: 1rem">收藏</div>
          <button type="button" class="music-pl-item" @click="playFavorites()">
            <span class="grow">我的收藏</span>
            <span class="music-count">{{ favorites.length }}</span>
          </button>
          <div class="music-side-title" style="margin-top: 1rem">最近播放</div>
          <div class="music-side-empty">{{ history.length ? `最近 ${history.length} 首` : '暂无记录' }}</div>
        </aside>

        <div class="card-panel">
          <template v-if="activePlaylist">
            <div class="music-section-head">
              <div class="music-section-title">{{ activePlaylist.name }}</div>
              <div class="music-section-actions">
                <button type="button" class="music-btn small" :disabled="!playlistTracks.length" @click="playPlaylist()">播放歌单</button>
                <button type="button" class="music-btn small danger" @click="onDeletePlaylist(activePlaylist.id)">删除歌单</button>
              </div>
            </div>
            <div v-if="!playlistTracks.length" class="music-empty-inline">歌单还没有歌曲，在曲库/在线列表点「＋」加入。</div>
            <div v-for="t in playlistTracks" :key="t.id" class="music-row">
              <button type="button" class="music-row-play" @click="playFromLibrary(t, playlistTracks)">▶</button>
              <div class="music-row-main">
                <div class="music-row-title">{{ t.title }}</div>
                <div class="music-row-sub">{{ (t.artists || []).join(' / ') }}</div>
              </div>
              <button type="button" class="music-btn small" @click="removeTrackFromActive(t)">移除</button>
            </div>
          </template>
          <div v-else class="music-empty-inline">选择或创建一个歌单</div>
        </div>
      </div>

      <div class="music-two-col">
        <div class="card-panel">
          <div class="music-section-head">
            <div class="music-section-title">我的收藏</div>
            <button type="button" class="music-btn small" :disabled="!favoriteTracks.length" @click="playFavorites()">播放</button>
          </div>
          <div v-if="!favorites.length" class="music-empty-inline">还没收藏歌曲，在曲库或在线列表点星标。</div>
          <div v-for="t in favoriteTracks" :key="t.id" class="music-row">
            <button type="button" class="music-row-play" @click="playFromLibrary(t, favoriteTracks)">▶</button>
            <div class="music-row-main">
              <div class="music-row-title">{{ t.title }}</div>
              <div class="music-row-sub">{{ (t.artists || []).join(' / ') }}</div>
            </div>
            <button type="button" class="music-icon-btn on" title="取消收藏" @click="toggleFav(t)">★</button>
          </div>
        </div>
        <div class="card-panel">
          <div class="music-section-head">
            <div class="music-section-title">最近播放</div>
            <button type="button" class="music-btn small" @click="loadHistory()">刷新</button>
          </div>
          <div v-if="!historyTracks.length" class="music-empty-inline">暂无播放记录</div>
          <div v-for="t in historyTracks" :key="t.id" class="music-row">
            <button type="button" class="music-row-play" @click="playFromLibrary(t, historyTracks)">▶</button>
            <div class="music-row-main">
              <div class="music-row-title">{{ t.title }}</div>
              <div class="music-row-sub">{{ (t.artists || []).join(' / ') }}</div>
            </div>
          </div>
        </div>
      </div>
    </section>

    <!-- KTV -->
    <section v-else-if="tab === 'ktv'" class="music-section">
      <KtvStage />
    </section>

    <!-- 来源与设置 -->
    <section v-else class="music-section">
      <div class="music-two-col">
        <div class="card-panel">
          <div class="music-section-head">
            <div>
              <div class="music-section-title">音乐目录</div>
              <p class="music-note music-card-hint">
                填写当前设备/宿主能访问到的绝对路径；TV 本机通常是应用可访问目录或外接存储挂载路径，Docker 是容器内路径。
              </p>
            </div>
            <span class="music-count-pill">{{ sources.length }} 个目录</span>
          </div>
          <div class="music-toolbar">
            <input v-model="newSourcePath" class="music-input grow" placeholder="例如 /storage/emulated/0/Music 或 D:\\Music" @keydown.enter="onAddSource()" />
            <input v-model="newSourceName" class="music-input music-input-name" placeholder="名称（可选）" />
            <button type="button" class="music-btn accent" :disabled="addingSource" @click="onAddSource()">添加</button>
          </div>
          <div v-if="sources.length" class="music-source-list">
            <div v-for="s in sources" :key="s.id" class="music-source-item">
              <div class="grow">
                <div class="music-source-name">{{ s.name }}</div>
                <div class="music-source-path">{{ s.path }}</div>
              </div>
              <button type="button" class="music-btn small danger" @click="onRemoveSource(s.id, s.name)">移除</button>
            </div>
          </div>
          <div v-else class="music-empty-inline">尚未配置音乐目录</div>
          <div class="music-section-actions" style="margin-top: 0.75rem">
            <button type="button" class="music-btn accent" :disabled="scanning || !sources.length" @click="onScan()">
              {{ scanning ? '扫描中…' : '扫描全部目录' }}
            </button>
          </div>
          <p v-if="runtime" class="music-note music-runtime-note">
            Node 运行时：<b>{{ runtime.nodeRuntime ? '已就绪' : '未就绪' }}</b>
            <span v-if="!runtime.nodeRuntime">（洛雪源需要 Node 运行时；本地音乐与 KTV 曲库不受影响）</span>
          </p>
        </div>

        <div class="card-panel">
          <div class="music-section-head">
            <div>
              <div class="music-section-title">洛雪（LX）音乐源</div>
              <p class="music-note music-card-hint">
                支持洛雪自定义源脚本（.js）。可导入本地文件、拉取公网直链或粘贴脚本；多个源按顺序回退，解析失败自动尝试下一个。
              </p>
            </div>
            <span class="music-count-pill">{{ lxSources.filter((s) => s.enabled).length }} / {{ lxSources.length }} 启用</span>
          </div>
          <div class="music-lx-import">
            <div class="music-mode-tabs" role="tablist" aria-label="洛雪源导入方式">
              <button type="button" role="tab" :aria-selected="lxImportMode === 'file'" class="music-mode-tab" :class="{ on: lxImportMode === 'file' }" @click="lxImportMode = 'file'">本地文件</button>
              <button type="button" role="tab" :aria-selected="lxImportMode === 'url'" class="music-mode-tab" :class="{ on: lxImportMode === 'url' }" @click="lxImportMode = 'url'">链接导入</button>
              <button type="button" role="tab" :aria-selected="lxImportMode === 'paste'" class="music-mode-tab" :class="{ on: lxImportMode === 'paste' }" @click="lxImportMode = 'paste'">粘贴脚本</button>
            </div>
            <input v-model="lxName" class="music-input" placeholder="源名称（可选，默认取文件名 / 域名）" />
            <template v-if="lxImportMode === 'file'">
              <input ref="lxFileInput" class="music-file-input" type="file" accept=".js,.mjs,.txt" @change="onLxFileChange" />
              <div class="music-file-pick">
                <button type="button" class="music-btn accent" data-lx-pick @click="pickLxFile()">选择洛雪源文件</button>
                <span class="music-note">{{ lxFileName ? `已读取：${lxFileName}（${lxScript.length} 字符）` : '通常为洛雪「自定义源」导出的 .js 文件' }}</span>
              </div>
              <div v-if="lxScript && lxFileName" class="music-file-preview">{{ lxScript.slice(0, 120) }}…</div>
              <div class="music-section-actions">
                <button type="button" class="music-btn accent" :disabled="lxBusy || !lxScript.trim()" @click="onAddLxSource()">
                  {{ lxBusy ? '导入中…' : '导入并校验' }}
                </button>
              </div>
            </template>
            <template v-else-if="lxImportMode === 'url'">
              <div class="music-toolbar music-toolbar-tight">
                <input v-model="lxUrl" class="music-input grow" placeholder="https://…/source.js（脚本直链）" @keydown.enter="onFetchLxUrl()" />
                <button type="button" class="music-btn accent" :disabled="lxBusy || !lxUrl.trim()" @click="onFetchLxUrl()">
                  {{ lxBusy ? '拉取中…' : '拉取并导入' }}
                </button>
              </div>
              <p class="music-note">支持公网 http/https 直链，自动拦截本机与内网地址；拉取后同样会隔离执行并校验平台。</p>
            </template>
            <template v-else>
              <textarea v-model="lxScript" class="music-textarea" rows="5" placeholder="粘贴洛雪自定义源脚本内容（通常以 lx.on(...) 开头）…" />
              <div class="music-section-actions">
                <button type="button" class="music-btn accent" :disabled="lxBusy || !lxScript.trim()" @click="onAddLxSource()">
                  {{ lxBusy ? '导入中…' : '导入并校验' }}
                </button>
              </div>
            </template>
            <div v-if="lxPlatforms" class="music-import-result">{{ lxPlatforms }}</div>
          </div>
          <div v-if="lxSources.length" class="music-source-list">
            <div v-for="(s, idx) in lxSources" :key="s.id" class="music-source-item music-lx-item">
              <div class="grow">
                <div class="music-source-name">
                  {{ idx + 1 }}. {{ s.name }}
                  <span class="music-badge" :class="s.enabled ? 'ok' : 'off'">{{ s.enabled ? '已启用' : '已停用' }}</span>
                  <span class="music-badge" :class="lxStatusClass(s.status)">{{ lxStatusLabel(s.status) }}</span>
                </div>
                <div class="music-source-path">
                  平台：{{ (s.platforms || []).join(', ') || '未识别' }} · {{ s.scriptLength || 0 }} 字符
                  <span v-if="s.sourceUrl"> · 远程源</span>
                </div>
                <div v-if="s.lastError" class="music-err">最近错误：{{ s.lastError }}</div>
              </div>
              <div class="music-lx-actions">
                <button type="button" class="music-btn small" :disabled="idx === 0" @click="onMoveLx(s, -1)">上移</button>
                <button type="button" class="music-btn small" :disabled="idx === lxSources.length - 1" @click="onMoveLx(s, 1)">下移</button>
                <button type="button" class="music-btn small" @click="onTestLx(s)">校验</button>
                <button type="button" class="music-btn small" @click="onToggleLx(s)">{{ s.enabled ? '停用' : '启用' }}</button>
                <button type="button" class="music-btn small danger" @click="onDeleteLx(s.id, s.name)">删除</button>
              </div>
            </div>
          </div>
          <div v-else class="music-empty-inline">尚未导入洛雪源</div>
        </div>
      </div>

      <div class="music-two-col">
        <div class="card-panel">
          <div class="music-section-head">
            <div class="music-section-title">离线下载</div>
            <button type="button" class="music-btn small" @click="loadDownloads()">刷新</button>
          </div>
          <div v-if="!downloads.length" class="music-empty-inline">暂无下载任务。在线播放时可在「正在播放」点下载。</div>
          <div v-for="d in downloads" :key="d.id" class="music-source-item">
            <div class="grow">
              <div class="music-source-name">{{ d.title }} <span class="music-badge">{{ d.status }}</span></div>
              <div class="music-source-path">
                {{ d.artist || '' }}
                <span v-if="d.total"> · {{ fmtBytes(d.received) }} / {{ fmtBytes(d.total) }}</span>
                <span v-if="d.error" class="music-err"> · {{ d.error }}</span>
              </div>
            </div>
            <a v-if="d.status === 'done'" class="music-btn small" :href="downloadUrl(d)" target="_blank" rel="noopener">打开</a>
            <button type="button" class="music-btn small danger" @click="onDeleteDownload(d)">删除</button>
          </div>
        </div>

        <div class="card-panel">
          <div class="music-section-head">
            <div class="music-section-title">音乐诊断</div>
            <div class="music-section-actions">
              <button type="button" class="music-btn small" @click="copyDiagnostics()">复制诊断</button>
              <button type="button" class="music-btn small" @click="loadDiagnostics(); loadLx()">刷新</button>
            </div>
          </div>
          <div class="music-diag-grid">
            <div class="music-diag-cell">
              <span>Node 运行时</span>
              <b :class="{ 'music-diag-bad': !runtime?.nodeRuntime }">{{ runtime?.nodeRuntime ? '已就绪' : '未就绪' }}</b>
            </div>
            <div class="music-diag-cell">
              <span>洛雪源</span>
              <b>{{ diagLxEnabled }} / {{ lxSources.length }} 启用</b>
            </div>
            <div class="music-diag-cell">
              <span>可用平台</span>
              <b>{{ diagPlatforms.join(' / ') || '无' }}</b>
            </div>
          </div>
          <div v-if="diagMetrics['music.search.total'] || diagMetrics['music.resolve.total'] || diagMetrics['ktv.enqueue.total'] || diagMetrics['ktv.danmaku.total']" class="music-diag-metrics">
            <span>搜索 <b>{{ diagMetrics['music.search.ok'] || 0 }}/{{ diagMetrics['music.search.total'] || 0 }}</b></span>
            <span>解析 <b>{{ diagMetrics['music.resolve.ok'] || 0 }}/{{ diagMetrics['music.resolve.total'] || 0 }}</b></span>
            <span>KTV 点歌 <b>{{ diagMetrics['ktv.enqueue.ok'] || 0 }}/{{ diagMetrics['ktv.enqueue.total'] || 0 }}</b></span>
            <span v-if="diagMetrics['ktv.danmaku.total']">弹幕 <b>{{ diagMetrics['ktv.danmaku.ok'] || 0 }}/{{ diagMetrics['ktv.danmaku.total'] || 0 }}</b></span>
          </div>
          <div v-if="diagRecentLogs.length" class="music-diag-logs">
            <div v-for="(l, i) in diagRecentLogs" :key="i" class="music-diag-line" :class="{ 'music-err': l.level === 'error' }">
              [{{ l.level }}] {{ l.text }}
            </div>
          </div>
          <div class="music-section-actions music-diag-toggle">
            <button type="button" class="music-btn small" @click="showRawDiag = !showRawDiag">
              {{ showRawDiag ? '收起原始 JSON' : '查看原始 JSON' }}
            </button>
          </div>
          <pre v-if="showRawDiag" class="music-diag">{{ diag ? JSON.stringify(diag, null, 2) : '加载中…' }}</pre>
        </div>
      </div>
    </section>

    <!-- 加入歌单弹框 -->
    <Teleport to="body">
      <div v-if="playlistTarget" class="music-modal-mask" data-tv-scope data-tv-keep-open @click.self="playlistTarget = null">
        <div class="music-modal" role="dialog" aria-modal="true" aria-label="加入歌单">
          <div class="music-modal-head">
            <div class="music-section-title">加入歌单</div>
            <button type="button" class="music-icon-btn" data-tv-first aria-label="关闭" @click="playlistTarget = null">✕</button>
          </div>
          <div class="music-note">歌曲：{{ playlistTarget.title }} — {{ (playlistTarget.artists || []).join(' / ') }}</div>
          <div v-if="!playlists.length" class="music-empty-inline">先新建一个歌单</div>
          <div v-for="p in playlists" :key="p.id" class="music-source-item">
            <div class="grow">
              <div class="music-source-name">{{ p.name }}</div>
              <div class="music-source-path">{{ p.trackIds?.length || 0 }} 首</div>
            </div>
            <button type="button" class="music-btn small accent" :disabled="addToPlaylistBusy" @click="addTargetToPlaylist(p.id)">加入</button>
          </div>
          <div class="music-pl-create" style="margin-top: 0.75rem">
            <input v-model="newPlaylistName" class="music-input" placeholder="新歌单名称" @keydown.enter="onCreatePlaylist()" />
            <button type="button" class="music-btn small accent" @click="onCreatePlaylist()">新建并保留弹框</button>
          </div>
        </div>
      </div>
    </Teleport>

    <!-- Now Playing 全屏浮层 -->
    <Teleport to="body">
      <div v-if="nowOpen && musicPlayer.current" class="now-mask" role="dialog" aria-modal="true" aria-label="正在播放" data-tv-scope data-tv-keep-open @click.self="closeNow">
        <div class="now-panel">
          <div class="now-head">
            <div class="now-head-title">正在播放</div>
            <button type="button" class="music-btn" data-tv-first @click="closeNow">收起</button>
          </div>
          <div class="now-body">
            <div class="now-left">
              <div class="now-cover" :class="{ playing: musicPlayer.playing }">
                <img v-if="musicPlayer.current.coverUrl" :src="musicPlayer.current.coverUrl" alt="" />
                <span v-else class="now-cover-icon">♪</span>
              </div>
              <div class="now-title">{{ musicPlayer.current.title }}</div>
              <div class="now-artist">{{ (musicPlayer.current.artists || []).join(' / ') || '未知歌手' }}</div>
              <div class="now-source">{{ viaText }}{{ musicPlayer.current.ext ? ` · ${musicPlayer.current.ext.toUpperCase()}` : '' }}</div>
            </div>
            <div class="now-lyrics">
              <div class="now-lyrics-title">歌词</div>
              <div v-if="!nowLyric.lines.length" class="music-empty-inline">
                {{ musicPlayer.current.online ? '在线曲目暂无歌词（可导入含 lyric 动作的洛雪源）' : '暂无歌词，可把同名 .lrc 放在歌曲旁后重新扫描' }}
              </div>
              <div v-for="ln in nowLyricWindow" :key="ln.timeMs + ln.text" class="now-lyric-line" :class="{ active: ln.timeMs === nowLyric.lines[nowActiveLine]?.timeMs }">
                {{ ln.text }}
              </div>
            </div>
          </div>
          <div class="now-progress-row">
            <span>{{ formatTime(musicPlayer.positionMs) }}</span>
            <div class="now-progress">
              <i :style="{ width: nowProgressPct + '%' }" />
              <input
                type="range"
                min="0"
                :max="Math.max(1000, musicPlayer.durationMs || 1000)"
                :value="musicPlayer.positionMs"
                aria-label="播放进度"
                @change="onSeekInput"
              />
            </div>
            <span>{{ formatTime(musicPlayer.durationMs) }}</span>
          </div>
          <div v-if="musicPlayer.error" class="music-err">{{ musicPlayer.error }}</div>
          <div class="now-controls">
            <button type="button" class="music-btn" :class="{ on: musicPlayer.shuffle }" title="随机播放" @click="toggleShuffle()">随机</button>
            <button type="button" class="music-btn" @click="prevTrack()">上一首</button>
            <button type="button" class="music-btn accent big" :disabled="musicPlayer.loading" @click="togglePlay()">
              {{ musicPlayer.loading ? '加载中…' : musicPlayer.playing ? '暂停' : '播放' }}
            </button>
            <button type="button" class="music-btn" @click="nextTrack()">下一首</button>
            <button type="button" class="music-btn" @click="toggleRepeatMode()">{{ repeatLabel() }}</button>
            <span class="grow" />
            <button type="button" class="music-btn" :class="{ on: isFav(musicPlayer.current.id) }" @click="toggleFav(musicPlayer.current)">
              {{ isFav(musicPlayer.current.id) ? '★ 已收藏' : '☆ 收藏' }}
            </button>
            <button v-if="musicPlayer.current.online" type="button" class="music-btn" @click="downloadCurrent()">下载</button>
          </div>
          <div class="now-volume">
            <span>音量</span>
            <input type="range" min="0" max="100" :value="Math.round(musicPlayer.volume * 100)" aria-label="音量" @input="onVolumeInput" />
          </div>
          <div class="now-queue">
            <div class="music-section-head">
              <div class="music-section-title">播放队列（{{ musicPlayer.queue.length }}）</div>
              <button type="button" class="music-btn small" :disabled="!musicPlayer.queue.length" @click="playQueueItem(0)">从头播放</button>
            </div>
            <div v-if="!musicPlayer.queue.length" class="music-empty-inline">队列为空</div>
            <div v-for="(q, qi) in musicPlayer.queue" :key="q.id + '-' + qi" class="music-row" :class="{ playing: qi === musicPlayer.index }">
              <button type="button" class="music-row-play" @click="playQueueItem(qi)">▶</button>
              <div class="music-row-main">
                <div class="music-row-title">{{ q.title }}</div>
                <div class="music-row-sub">{{ (q.artists || []).join(' / ') }}</div>
              </div>
              <button type="button" class="music-icon-btn" title="移出队列" @click="removeQueueItem(qi)">✕</button>
            </div>
          </div>
        </div>
      </div>
    </Teleport>

    <Transition name="dlg-fade">
      <div v-if="toastMsg" class="music-toast" role="status">{{ toastMsg }}</div>
    </Transition>
  </div>
</template>

<style scoped>
.music-page {
  max-width: 90rem;
  margin: 0 auto;
  padding: 0.9rem 1rem 6.5rem;
}
.music-head {
  display: flex;
  align-items: center;
  gap: 0.8rem;
  flex-wrap: wrap;
  margin-bottom: 0.75rem;
  padding-bottom: 0.65rem;
  border-bottom: 1px solid var(--color-line);
}
.music-head-title {
  display: flex;
  align-items: center;
  gap: 0.55rem;
  font-size: var(--fs-title);
  font-weight: 700;
  letter-spacing: 0.015em;
  color: var(--color-ink);
}
.music-logo {
  width: 2.15rem;
  height: 2.15rem;
  border-radius: 0.72rem;
  background: var(--color-accent);
  color: var(--color-on-accent);
  display: grid;
  place-items: center;
  font-weight: 800;
  box-shadow: 0 10px 24px -12px var(--color-accent), inset 0 1px 0 rgba(255, 255, 255, 0.25);
}
.music-tabs {
  display: flex;
  gap: 0.3rem;
  flex-wrap: wrap;
  background: var(--color-card);
  border: 1px solid var(--color-line);
  padding: 0.25rem;
  border-radius: 999px;
}
@media (min-width: 720px) {
  .music-tabs {
    margin-left: auto;
  }
}
.music-tab {
  border: 0;
  background: transparent;
  color: var(--color-ink-2);
  padding: 0.44rem 0.88rem;
  border-radius: 999px;
  font-size: var(--fs-sm);
  cursor: pointer;
  white-space: nowrap;
  transition: background-color 0.16s ease, color 0.16s ease;
}
.music-tab:hover {
  color: var(--color-ink);
}
.music-tab.on {
  background: var(--color-accent);
  color: var(--color-on-accent);
  font-weight: 600;
}
.music-section {
  display: flex;
  flex-direction: column;
  gap: 0.8rem;
}
.music-toolbar {
  display: flex;
  gap: 0.5rem;
  flex-wrap: wrap;
  align-items: center;
}
.grow {
  flex: 1;
  min-width: 0;
}
.music-input,
.music-select,
.music-textarea {
  border: 1px solid var(--color-line);
  background: var(--color-card);
  color: var(--color-ink);
  border-radius: 0.7rem;
  padding: 0.55rem 0.75rem;
  font-size: var(--fs-sm);
  outline: none;
  min-height: 2.4rem;
}
.music-input:focus,
.music-select:focus,
.music-textarea:focus {
  border-color: var(--color-accent);
  box-shadow: 0 0 0 2px rgba(0, 0, 0, 0.01);
}
.music-input::placeholder,
.music-textarea::placeholder {
  color: var(--color-ink-3);
  opacity: 0.78;
}
.music-input-name {
  max-width: 9rem;
  flex: 0 1 9rem;
}
.music-textarea {
  width: 100%;
  resize: vertical;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: var(--fs-mini);
  line-height: 1.5;
}
.music-select {
  max-width: 10rem;
}
.music-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 0.3rem;
  border: 1px solid var(--color-line);
  background: var(--color-card);
  color: var(--color-ink);
  border-radius: 0.7rem;
  padding: 0.5rem 0.75rem;
  font-size: var(--fs-sm);
  cursor: pointer;
  text-decoration: none;
  white-space: nowrap;
  transition: background-color 0.16s ease, border-color 0.16s ease, color 0.16s ease, transform 0.1s ease;
}
.music-btn:hover:not(:disabled) {
  background: var(--color-card-hover);
  border-color: var(--color-accent);
}
.music-btn:active:not(:disabled) {
  transform: scale(0.98);
}
.music-btn:focus-visible,
.music-tab:focus-visible,
.music-mode-tab:focus-visible,
.music-row-play:focus-visible,
.music-icon-btn:focus-visible,
.music-link:focus-visible {
  outline: 2px solid var(--color-accent);
  outline-offset: 2px;
}
.music-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}
.music-btn.accent {
  background: var(--color-accent);
  border-color: transparent;
  color: var(--color-on-accent);
  font-weight: 600;
  box-shadow: 0 8px 20px -12px var(--color-accent);
}
.music-btn.accent:hover:not(:disabled) {
  background: var(--color-accent);
  opacity: 0.92;
}
.music-btn.danger {
  color: #ff7b7b;
}
.music-btn.small {
  padding: 0.32rem 0.55rem;
  font-size: var(--fs-mini);
  border-radius: 0.55rem;
}
.music-btn.big {
  padding: 0.65rem 1.4rem;
  font-size: var(--fs-md);
}
.music-btn.on,
.music-icon-btn.on {
  color: var(--color-accent);
  border-color: var(--color-accent);
}
.music-link {
  background: transparent;
  border: 0;
  color: var(--color-accent);
  cursor: pointer;
  padding: 0;
  font: inherit;
  text-decoration: underline;
}
.music-icon-btn {
  width: 2.1rem;
  height: 2.1rem;
  border-radius: 0.6rem;
  border: 1px solid transparent;
  background: transparent;
  color: var(--color-ink-3);
  cursor: pointer;
  font-size: var(--fs-base);
  flex-shrink: 0;
  display: grid;
  place-items: center;
}
.music-icon-btn:hover {
  background: var(--color-card-hover);
  color: var(--color-ink);
}
.card-panel {
  background: var(--color-card);
  border: 1px solid var(--color-line);
  border-radius: 1rem;
  padding: 0.95rem 1rem;
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.025), 0 16px 32px -28px rgba(0, 0, 0, 0.85);
}
.music-empty {
  text-align: center;
  padding: 2rem 1rem;
}
.music-empty-title {
  font-size: var(--fs-lg);
  font-weight: 700;
  color: var(--color-ink);
}
.music-empty-hint {
  font-size: var(--fs-sm);
  color: var(--color-ink-2);
  line-height: 1.7;
  max-width: 34rem;
  margin: 0.5rem auto 0.9rem;
}
.music-empty-inline {
  font-size: var(--fs-sm);
  color: var(--color-ink-3);
  padding: 0.75rem 0.2rem;
  line-height: 1.6;
}
.music-loading {
  font-size: var(--fs-sm);
  color: var(--color-ink-3);
  padding: 1.2rem;
  text-align: center;
}
.music-meta-row {
  display: flex;
  align-items: center;
  gap: 0.6rem;
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
  flex-wrap: wrap;
}
.music-err {
  color: #ff7b7b;
  font-size: var(--fs-mini);
}
.music-list {
  padding: 0.25rem 0.75rem;
}
.music-row {
  display: flex;
  align-items: center;
  gap: 0.55rem;
  padding: 0.55rem 0.25rem;
  border-bottom: 1px solid var(--color-line);
  border-radius: 0.55rem;
  transition: background-color 0.14s ease;
}
.music-row:hover {
  background: var(--color-card-hover);
}
.music-row:last-child {
  border-bottom: 0;
}
.music-row.playing .music-row-title {
  color: var(--color-accent);
}
.music-row.playing .music-row-play {
  background: var(--color-accent);
  color: var(--color-on-accent);
}
.music-row-play {
  width: 2.1rem;
  height: 2.1rem;
  border-radius: 999px;
  border: 0;
  background: var(--color-surface);
  color: var(--color-ink);
  cursor: pointer;
  font-size: var(--fs-xs);
  flex-shrink: 0;
  display: grid;
  place-items: center;
  transition: background-color 0.15s ease, color 0.15s ease, transform 0.1s ease;
}
.music-row-play:hover {
  background: var(--color-accent);
  color: var(--color-on-accent);
}
.music-row-play:active {
  transform: scale(0.94);
}
.music-row-main {
  flex: 1;
  min-width: 0;
}
.music-row-title {
  font-size: var(--fs-sm);
  font-weight: 600;
  color: var(--color-ink);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.music-row-sub {
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  margin-top: 1px;
}
.music-row-index,
.music-row-dur {
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
  font-variant-numeric: tabular-nums;
  flex-shrink: 0;
}
.music-cover-sm {
  width: 2.3rem;
  height: 2.3rem;
  border-radius: 0.55rem;
  object-fit: cover;
  flex-shrink: 0;
}
.music-cover-ph {
  display: grid;
  place-items: center;
  background: var(--color-surface);
  border: 1px solid var(--color-line);
  color: var(--color-accent);
  font-size: var(--fs-sm);
}
.music-badge {
  display: inline-block;
  margin-left: 0.35rem;
  padding: 1px 6px;
  border-radius: 999px;
  border: 1px solid var(--color-line);
  font-size: 0.65rem;
  font-weight: 400;
  color: var(--color-ink-3);
  vertical-align: middle;
}
.music-badge.ok {
  color: var(--color-accent);
  border-color: var(--color-accent);
}
.music-badge.bad {
  color: #ff7b7b;
  border-color: rgba(255, 123, 123, 0.45);
}
.music-badge.warn {
  color: #e8b25b;
  border-color: rgba(232, 178, 91, 0.45);
}
.music-badge.off {
  opacity: 0.6;
}
.music-pager {
  display: flex;
  justify-content: center;
  align-items: center;
  gap: 0.8rem;
  font-size: var(--fs-sm);
  color: var(--color-ink-2);
}
.music-note {
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
  line-height: 1.6;
}
.music-section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 0.5rem;
  margin-bottom: 0.45rem;
  flex-wrap: wrap;
}
.music-section-head > div:first-child {
  flex: 1 1 0;
  min-width: 0;
}
.music-section-title {
  font-size: var(--fs-base);
  font-weight: 700;
  color: var(--color-ink);
}
.music-section-actions {
  display: flex;
  align-items: center;
  gap: 0.45rem;
  flex-wrap: wrap;
}
.music-two-col {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 0.75rem;
  align-items: start;
}
.music-playlist-grid {
  display: grid;
  grid-template-columns: 15rem minmax(0, 1fr);
  gap: 0.75rem;
  align-items: start;
}
@media (max-width: 860px) {
  .music-two-col,
  .music-playlist-grid {
    grid-template-columns: 1fr;
  }
}
.music-side-title {
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
  margin-bottom: 0.35rem;
}
.music-pl-item {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 0.4rem;
  padding: 0.45rem 0.55rem;
  border: 0;
  background: transparent;
  color: var(--color-ink-2);
  border-radius: 0.55rem;
  cursor: pointer;
  font-size: var(--fs-sm);
  text-align: left;
}
.music-pl-item:hover,
.music-pl-item.on {
  background: var(--color-card-hover);
  color: var(--color-ink);
}
.music-pl-item.on {
  color: var(--color-accent);
  font-weight: 600;
}
.music-count {
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
}
.music-pl-create {
  display: flex;
  gap: 0.35rem;
  margin-top: 0.55rem;
}
.music-pl-create .music-input {
  min-width: 0;
  flex: 1;
  padding: 0.35rem 0.5rem;
  min-height: 2rem;
  font-size: var(--fs-mini);
}
.music-side-empty {
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
  padding: 0.25rem 0;
}
.music-source-list {
  display: flex;
  flex-direction: column;
  gap: 0.4rem;
  margin-top: 0.7rem;
}
.music-source-item {
  display: flex;
  align-items: center;
  gap: 0.5rem;
  padding: 0.5rem 0.6rem;
  border-radius: 0.65rem;
  background: var(--color-surface);
  border: 1px solid var(--color-line);
}
.music-source-name {
  font-size: var(--fs-sm);
  font-weight: 600;
  color: var(--color-ink);
}
.music-source-path {
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
  word-break: break-all;
  line-height: 1.45;
  margin-top: 1px;
}
.music-diag-logs {
  margin-top: 0.5rem;
  max-height: 8rem;
  overflow: auto;
  padding: 0.45rem 0.6rem;
  border: 1px solid var(--color-line);
  border-radius: 0.5rem;
  background: var(--color-field);
  font-size: var(--fs-mini);
  line-height: 1.5;
}
.music-diag-line {
  color: var(--color-ink-2);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.music-diag {
  margin: 0;
  max-height: 18rem;
  overflow: auto;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: var(--fs-mini);
  line-height: 1.5;
  color: var(--color-ink-2);
  white-space: pre-wrap;
  word-break: break-all;
}
.music-modal-mask,
.now-mask {
  position: fixed;
  top: 0;
  left: 0;
  width: 100%;
  height: 100%;
  box-sizing: border-box;
  z-index: 70;
  background: rgba(0, 0, 0, 0.62);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 1rem;
}
.music-modal {
  width: 30rem;
  max-width: 100%;
  max-height: 80vh;
  overflow: auto;
  background: var(--color-surface);
  border: 1px solid var(--color-line);
  border-radius: 1rem;
  padding: 1rem;
}
.music-modal-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 0.4rem;
}
.now-panel {
  width: 58rem;
  max-width: 100%;
  max-height: 88vh;
  overflow: auto;
  background: var(--color-surface);
  border: 1px solid var(--color-line);
  border-radius: 1.2rem;
  padding: 1rem 1.1rem 1.2rem;
  box-shadow: 0 24px 60px -20px rgba(0, 0, 0, 0.9);
}
.now-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 0.7rem;
}
.now-head-title {
  font-size: var(--fs-base);
  font-weight: 700;
  color: var(--color-ink);
}
.now-body {
  display: grid;
  grid-template-columns: 15rem minmax(0, 1fr);
  gap: 1rem;
  align-items: center;
}
@media (max-width: 720px) {
  .now-body {
    grid-template-columns: 1fr;
  }
}
.now-left {
  text-align: center;
}
.now-cover {
  width: 11rem;
  height: 11rem;
  margin: 0 auto 0.7rem;
  border-radius: 1.2rem;
  background: radial-gradient(circle at 35% 30%, var(--color-accent), var(--color-surface) 75%);
  display: grid;
  place-items: center;
  overflow: hidden;
  border: 1px solid var(--color-line);
}
.now-cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.now-cover-icon {
  font-size: 4rem;
  color: var(--color-on-accent);
  font-weight: 800;
}
.now-title {
  font-size: var(--fs-title);
  font-weight: 700;
  color: var(--color-ink);
  word-break: break-word;
}
.now-artist {
  font-size: var(--fs-base);
  color: var(--color-ink-2);
  margin-top: 0.25rem;
}
.now-source {
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
  margin-top: 0.25rem;
}
.now-lyrics {
  min-height: 10rem;
  max-height: 16rem;
  overflow: auto;
  padding: 0.4rem 0.2rem;
}
.now-lyrics-title {
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
  margin-bottom: 0.3rem;
}
.now-lyric-line {
  font-size: var(--fs-base);
  color: var(--color-ink-3);
  line-height: 2;
  text-align: center;
}
.now-lyric-line.active {
  font-size: var(--fs-lg);
  font-weight: 700;
  color: var(--color-accent);
}
.now-progress-row {
  display: flex;
  align-items: center;
  gap: 0.55rem;
  margin-top: 0.8rem;
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
  font-variant-numeric: tabular-nums;
}
.now-progress {
  position: relative;
  flex: 1;
  height: 1.4rem;
  display: flex;
  align-items: center;
}
.now-progress::before {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  height: 0.35rem;
  background: var(--color-line);
  border-radius: 999px;
}
.now-progress > i {
  position: relative;
  display: block;
  height: 0.35rem;
  background: var(--color-accent);
  border-radius: 999px;
  pointer-events: none;
}
.now-progress > input {
  position: absolute;
  top: 0;
  left: 0;
  width: 100%;
  height: 100%;
  opacity: 0;
  cursor: pointer;
}
.now-controls {
  display: flex;
  align-items: center;
  gap: 0.45rem;
  flex-wrap: wrap;
  margin-top: 0.6rem;
}
.now-volume {
  display: flex;
  align-items: center;
  gap: 0.5rem;
  margin-top: 0.5rem;
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
}
.now-volume input {
  flex: 1;
  max-width: 14rem;
  accent-color: var(--color-accent);
}
.now-queue {
  margin-top: 0.9rem;
  border-top: 1px solid var(--color-line);
  padding-top: 0.7rem;
}
.music-online-bar {
  display: flex;
  align-items: center;
  gap: 0.45rem;
  flex-wrap: wrap;
  min-height: 1.75rem;
}
.music-stat-chip {
  display: inline-flex;
  align-items: center;
  gap: 0.35rem;
  padding: 0.2rem 0.55rem;
  border-radius: 999px;
  border: 1px solid var(--color-line);
  background: var(--color-card);
  font-size: var(--fs-mini);
  color: var(--color-ink-2);
  white-space: nowrap;
}
.music-stat-chip::before {
  content: '';
  width: 0.42rem;
  height: 0.42rem;
  border-radius: 50%;
  background: var(--color-accent);
  flex: 0 0 auto;
}
.music-stat-chip b {
  color: var(--color-ink);
  font-variant-numeric: tabular-nums;
}
.music-stat-chip.st-itunes::before {
  background: #e8b25b;
}
.music-card-hint {
  margin: 0.25rem 0 0;
  max-width: 44rem;
}
.music-count-pill {
  display: inline-flex;
  align-items: center;
  padding: 0.2rem 0.55rem;
  border-radius: 999px;
  background: var(--color-surface);
  border: 1px solid var(--color-line);
  font-size: var(--fs-mini);
  color: var(--color-ink-2);
  white-space: nowrap;
  flex: 0 0 auto;
}
.music-runtime-note {
  margin: 0.6rem 0 0;
}
.music-lx-import {
  display: flex;
  flex-direction: column;
  gap: 0.55rem;
  margin-top: 0.65rem;
  padding: 0.7rem;
  border: 1px solid var(--color-line);
  border-radius: 0.85rem;
  background: var(--color-surface);
}
.music-mode-tabs {
  display: inline-flex;
  align-items: center;
  gap: 0.2rem;
  padding: 0.2rem;
  border-radius: 0.65rem;
  background: var(--color-field);
  align-self: flex-start;
  max-width: 100%;
  flex-wrap: wrap;
}
.music-mode-tab {
  border: 0;
  background: transparent;
  color: var(--color-ink-2);
  padding: 0.4rem 0.8rem;
  border-radius: 0.5rem;
  font-size: var(--fs-mini);
  cursor: pointer;
  white-space: nowrap;
  transition: background-color 0.16s ease, color 0.16s ease;
}
.music-mode-tab:hover {
  color: var(--color-ink);
}
.music-mode-tab.on {
  background: var(--color-accent);
  color: var(--color-on-accent);
  font-weight: 600;
}
.music-toolbar-tight {
  width: 100%;
}
.music-file-input {
  display: none;
}
.music-file-pick {
  display: flex;
  align-items: center;
  gap: 0.6rem;
  flex-wrap: wrap;
}
.music-file-preview {
  padding: 0.45rem 0.55rem;
  border-radius: 0.5rem;
  background: var(--color-field);
  border: 1px solid var(--color-line);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
  line-height: 1.5;
  overflow: hidden;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
}
.music-import-result {
  font-size: var(--fs-mini);
  color: var(--color-accent);
  line-height: 1.5;
}
.music-lx-item {
  flex-wrap: wrap;
}
.music-lx-actions {
  display: flex;
  gap: 0.35rem;
  flex-wrap: wrap;
  justify-content: flex-end;
  margin-left: auto;
}
.music-diag-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 0.5rem;
  margin-top: 0.55rem;
}
.music-diag-cell {
  min-width: 0;
  padding: 0.55rem 0.65rem;
  border-radius: 0.65rem;
  background: var(--color-field);
  border: 1px solid var(--color-line);
}
.music-diag-cell span {
  display: block;
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
  margin-bottom: 0.15rem;
}
.music-diag-cell b {
  display: block;
  font-size: var(--fs-sm);
  color: var(--color-ink);
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.music-diag-bad {
  color: #ff7b7b !important;
}
.music-diag-metrics {
  display: flex;
  flex-wrap: wrap;
  gap: 0.35rem 0.9rem;
  margin-top: 0.55rem;
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
}
.music-diag-metrics b {
  color: var(--color-ink-2);
  font-variant-numeric: tabular-nums;
}
.music-diag-toggle {
  margin-top: 0.55rem;
}
.now-panel {
  background: linear-gradient(180deg, var(--color-surface), var(--color-base));
}
.now-cover {
  box-shadow: 0 22px 55px -28px var(--color-accent), inset 0 0 0 1px rgba(255, 255, 255, 0.05);
}
.now-cover.playing {
  box-shadow: 0 0 0 1px var(--color-accent), 0 20px 55px -18px var(--color-accent);
}
.music-toast {
  position: fixed;
  left: 50%;
  bottom: 5.6rem;
  transform: translateX(-50%);
  z-index: 80;
  background: rgba(0, 0, 0, 0.86);
  color: #fff;
  padding: 0.55rem 1rem;
  border-radius: 999px;
  font-size: var(--fs-sm);
  max-width: 86vw;
  text-align: center;
}
@media (max-width: 720px) {
  .music-diag-grid {
    grid-template-columns: 1fr;
  }
  .music-lx-actions {
    width: 100%;
    justify-content: flex-start;
    margin-left: 0;
  }
  .music-input-name {
    max-width: none;
    flex: 1 1 100%;
  }
}

/* 大屏 / TV：10-foot 可读性与遥控焦点目标 */
html[data-tv='1'] .music-page {
  padding: 0.55rem 1rem 5.8rem;
}
html[data-tv='1'] .music-head {
  margin-bottom: 0.5rem;
  padding-bottom: 0.45rem;
}
html[data-tv='1'] .music-logo {
  width: 2.35rem;
  height: 2.35rem;
  border-radius: 0.8rem;
}
html[data-tv='1'] .music-tab {
  min-height: 2.55rem;
  padding: 0.52rem 1.05rem;
  font-size: var(--fs-sm);
}
html[data-tv='1'] .music-section {
  gap: 0.65rem;
}
html[data-tv='1'] .music-input,
html[data-tv='1'] .music-select,
html[data-tv='1'] .music-textarea {
  min-height: 2.75rem;
  padding: 0.6rem 0.85rem;
  font-size: var(--fs-sm);
}
html[data-tv='1'] .music-textarea {
  min-height: 7rem;
}
html[data-tv='1'] .music-btn {
  min-height: 2.7rem;
  padding: 0.58rem 0.95rem;
  font-size: var(--fs-sm);
}
html[data-tv='1'] .music-btn.small {
  min-height: 2.25rem;
  padding: 0.38rem 0.68rem;
  font-size: var(--fs-mini);
}
html[data-tv='1'] .music-icon-btn {
  width: 2.55rem;
  height: 2.55rem;
  font-size: var(--fs-md);
}
html[data-tv='1'] .music-row {
  padding: 0.6rem 0.35rem;
  gap: 0.65rem;
}
html[data-tv='1'] .music-row-play {
  width: 2.55rem;
  height: 2.55rem;
  font-size: var(--fs-sm);
}
html[data-tv='1'] .music-cover-sm {
  width: 2.65rem;
  height: 2.65rem;
}
html[data-tv='1'] .music-list {
  padding: 0.25rem 0.85rem;
}
html[data-tv='1'] .card-panel {
  padding: 0.85rem 1rem;
}
html[data-tv='1'] .music-mode-tab {
  min-height: 2.25rem;
  padding: 0.38rem 0.85rem;
  font-size: var(--fs-mini);
}
html[data-tv='1'] .music-lx-import {
  padding: 0.65rem;
}
html[data-tv='1'] .music-lx-actions {
  gap: 0.35rem;
}
html[data-tv='1'] .music-diag-logs {
  max-height: 5.4rem;
}
html[data-tv='1'] .now-panel {
  width: 74rem;
  max-width: 100%;
  max-height: 92vh;
  padding: 0.85rem 1rem 1rem;
}
html[data-tv='1'] .now-body {
  grid-template-columns: 11.5rem minmax(0, 1fr);
  gap: 1rem;
}
html[data-tv='1'] .now-cover {
  width: 8.8rem;
  height: 8.8rem;
}
html[data-tv='1'] .now-cover-icon {
  font-size: 3.2rem;
}
html[data-tv='1'] .now-lyrics {
  min-height: 8rem;
  max-height: 10.5rem;
}
html[data-tv='1'] .now-controls {
  gap: 0.5rem;
}
html[data-tv='1'] .now-queue {
  max-height: 9rem;
  overflow: auto;
}
</style>