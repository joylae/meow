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
  fetchMusicResolvers,
  fetchMuseStatus,
  saveLyrics,
  setMuseEnabled,
  testLxSource,
  updateMusicResolvers,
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
  type MusicResolverStatus,
  type MusicRuntimeInfo,
  type MusicSource,
  type MusicTrack,
} from '@/api/music'
import {
  musicPlayer,
  moveQueueItem,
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
import PillSelect from '@/components/common/PillSelect.vue'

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

function exitMusic() {
  if (window.history.length > 1) router.back()
  else void router.push({ name: 'home' })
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
const sourceFilterOptions = computed(() => [
  { value: '', label: '全部来源' },
  ...sources.value.map((s) => ({ value: s.id, label: s.name || s.id })),
])
const kindFilterOptions = [
  { value: 'all', label: '音频 + MV' },
  { value: 'audio', label: '仅音频' },
  { value: 'mv', label: '仅 MV' },
]
function onSourceFilterChange(v: string | number) {
  sourceFilter.value = String(v)
  page.value = 1
  void loadLibrary()
}
function onKindFilterChange(v: string | number) {
  kindFilter.value = v as 'all' | 'audio' | 'mv'
  page.value = 1
  void loadLibrary()
}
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
type CollectionView = 'playlist' | 'favorites' | 'history'
const collectionView = ref<CollectionView>('playlist')

function selectCollection(v: CollectionView) {
  collectionView.value = v
  if (v === 'history') void loadHistory()
  if (v === 'playlist' && activePlaylistId.value) void loadActivePlaylist()
}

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
  collectionView.value = 'playlist'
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
    if (created) {
      activePlaylistId.value = created.id
      collectionView.value = 'playlist'
    }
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
    if (!activePlaylistId.value) collectionView.value = 'favorites'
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
    if (c.kw) {
      parts.push(`酷我 ${c.kw}`)
      stats.push({ kind: 'kw', label: '酷我', count: c.kw })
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

function onlineResolvable(track: MusicTrack): boolean {
  if (track.previewUrl) return true
  const platform = track.platform || ''
  if (resolverStatus.value.builtinEnabled !== false && builtinPlatforms().includes(platform)) return true
  if (resolverStatus.value.lxEnabled !== false && lxCan(platform)) return true
  return false
}

function playOnline(track: MusicTrack) {
  if (track.lxCapable && !track.previewUrl && !onlineResolvable(track)) {
    if (resolverStatus.value.builtinEnabled === false && resolverStatus.value.lxEnabled !== false && !lxSources.value.some((s) => s.enabled)) {
      toast('内置源已关闭，且还没有导入可用的洛雪源（来源与设置）')
    } else if (resolverStatus.value.builtinEnabled === false && resolverStatus.value.lxEnabled === false) {
      toast('内置源和洛雪源都已关闭，请先在 来源与设置 启用至少一个')
    } else {
      toast('当前没有可用的播放解析源，请检查 来源与设置 中的内置源/洛雪源开关')
    }
    return
  }
  nowOpen.value = true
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
const nowLyricOffsetMs = ref(0)
const nowLyric = computed(() => parseLyrics(musicPlayer.current?.lyricText || ''))
const nowActiveLine = computed(() => findActiveLineIndex(nowLyric.value.lines, musicPlayer.positionMs + nowLyricOffsetMs.value))
const lyricEditing = ref(false)
const lyricDraft = ref('')
const lyricSaving = ref(false)
function openLyricEditor() {
  lyricDraft.value = musicPlayer.current?.lyricText || ''
  lyricEditing.value = true
}
async function onSaveLyric() {
  const cur = musicPlayer.current
  if (!cur || lyricSaving.value) return
  lyricSaving.value = true
  try {
    const r = await saveLyrics(cur.id, lyricDraft.value)
    if (!r.ok) throw new Error('保存歌词失败')
    ;(cur as { lyricText?: string; hasLyrics?: boolean }).lyricText = lyricDraft.value
    ;(cur as { hasLyrics?: boolean }).hasLyrics = !!lyricDraft.value.trim()
    lyricEditing.value = false
    toast('歌词已保存')
  } catch (e) {
    toast(e instanceof Error ? e.message : '保存歌词失败')
  } finally {
    lyricSaving.value = false
  }
}
function shiftNowLyricOffset(delta: number) {
  nowLyricOffsetMs.value = Math.max(-5000, Math.min(5000, nowLyricOffsetMs.value + delta))
}

const queueDragFrom = ref(-1)
function onQueueDrop(to: number) {
  if (queueDragFrom.value >= 0) moveQueueItem(queueDragFrom.value, to)
  queueDragFrom.value = -1
}
function moveQueueBy(idx: number, delta: number) {
  moveQueueItem(idx, idx + delta)
}

const settingsPane = ref<'all' | 'sources' | 'lx' | 'offline' | 'diag'>('all')
const resolverStatus = ref<MusicResolverStatus>({
  ok: true,
  builtinEnabled: true,
  lxEnabled: true,
  order: ['builtin', 'lx'],
  builtinPlatforms: ['wy', 'kg', 'kw', 'tx'],
})
const resolverBusy = ref(false)
const resolverOrder = computed(() => {
  const raw = resolverStatus.value.order || ['builtin', 'lx']
  const out: string[] = []
  for (const k of raw) if ((k === 'builtin' || k === 'lx') && !out.includes(k)) out.push(k)
  for (const k of ['builtin', 'lx']) if (!out.includes(k)) out.push(k)
  return out
})
function resolverEnabled(key: string): boolean {
  return key === 'builtin' ? resolverStatus.value.builtinEnabled !== false : resolverStatus.value.lxEnabled !== false
}
function resolverLabel(key: string): string {
  return key === 'builtin' ? '内置源' : '洛雪源'
}
async function loadResolvers() {
  try { resolverStatus.value = await fetchMusicResolvers() } catch { /* 保留默认：内置源开启 */ }
}
async function patchResolvers(patch: { builtinEnabled?: boolean; lxEnabled?: boolean; order?: string[] }) {
  if (resolverBusy.value) return
  resolverBusy.value = true
  try {
    const r = await updateMusicResolvers(patch)
    if (r.ok === false) throw new Error(r.msg || '保存失败')
    resolverStatus.value = r
  } catch (e) {
    toast(e instanceof Error ? e.message : '保存解析源设置失败')
  } finally {
    resolverBusy.value = false
  }
}
function toggleResolver(key: string) {
  if (key === 'builtin') void patchResolvers({ builtinEnabled: !resolverEnabled('builtin') })
  else void patchResolvers({ lxEnabled: !resolverEnabled('lx') })
  toast(`${resolverLabel(key)}已${resolverEnabled(key) ? '关闭' : '启用'}`)
}
function moveResolver(key: string, delta: number) {
  const arr = [...resolverOrder.value]
  const i = arr.indexOf(key)
  const j = i + delta
  if (i < 0 || j < 0 || j >= arr.length) return
  const [item] = arr.splice(i, 1)
  arr.splice(j, 0, item)
  void patchResolvers({ order: arr })
}
function builtinPlatforms(): string[] {
  return resolverStatus.value.builtinPlatforms || ['wy', 'kg', 'kw', 'tx']
}
const museStatus = ref<{ enabled?: boolean; loaded?: boolean; count?: number; error?: string } | null>(null)
const museBusy = ref(false)
async function loadMuse() {
  try { museStatus.value = await fetchMuseStatus() } catch { /* ignore */ }
}
async function toggleMuse() {
  if (museBusy.value) return
  museBusy.value = true
  try {
    const next = !museStatus.value?.enabled
    const r = await setMuseEnabled(next)
    museStatus.value = r
    toast(next ? '已启用点歌机曲库（麦动 Muse）' : '已关闭点歌机曲库（麦动 Muse）')
  } catch (e) {
    toast(e instanceof Error ? e.message : '切换失败')
  } finally {
    museBusy.value = false
  }
}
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
  nowOpen.value = true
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
    loadMuse(),
    loadResolvers(),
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
      <button type="button" class="music-exit" @click="exitMusic()">退出音乐</button>
    </div>

    <!-- 曲库 -->
    <section v-if="tab === 'library'" class="music-section">
      <div class="music-toolbar music-toolbar-card">
        <input
          v-model="libQuery"
          class="music-input grow"
          placeholder="搜索本地曲库：歌名、歌手、专辑"
          @input="onQueryInput"
          @keydown.enter="loadLibrary()"
        />
        <PillSelect
          :model-value="sourceFilter"
          :options="sourceFilterOptions"
          aria-label="按来源筛选"
          @update:model-value="onSourceFilterChange"
        />
        <PillSelect
          :model-value="kindFilter"
          :options="kindFilterOptions"
          aria-label="按类型筛选"
          @update:model-value="onKindFilterChange"
        />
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
            <div class="music-row-cover" :class="{ ph: !t.coverUrl }" aria-hidden="true">
              <img v-if="t.coverUrl" :src="t.coverUrl" alt="" loading="lazy" />
              <span v-else>{{ (t.title || '♪').trim().slice(0, 1) || '♪' }}</span>
            </div>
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
      <div class="music-toolbar music-toolbar-card">
        <input
          v-model="onlineKeyword"
          class="music-input grow"
          placeholder="搜索歌名 / 歌手：网易云 · QQ 音乐 · 酷狗 · 酷我 · 公开试听"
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
        <span v-if="resolverStatus.builtinEnabled === false && !lxSources.length && (onlineSearched || onlineItems.length)" class="music-note">
          内置源已关闭且未导入洛雪源：
          <button type="button" class="music-link" @click="setTab('settings')">去设置</button>
        </span>
      </div>
      <div v-if="!onlineSearched && !onlineItems.length && !onlineLoading" class="music-online-hero card-panel">
        <div class="music-online-hero-ico" aria-hidden="true">◎</div>
        <div class="music-online-hero-title">搜遍全网音乐</div>
        <p class="music-online-hero-hint">
          输入歌名或歌手，一次搜索网易云、QQ 音乐、酷狗、酷我与公开试听；内置源开箱即可解析播放，导入洛雪源可作为补充或回退。
        </p>
        <div class="music-online-providers">
          <span>网易云</span><span>QQ 音乐</span><span>酷狗</span><span>酷我</span><span>公开试听</span><span>洛雪源</span>
        </div>
        <div class="music-online-quick">
          <button
            v-for="kw in ['周杰伦', '晴天', '林俊杰', '陈奕迅']"
            :key="kw"
            type="button"
            class="music-quick-chip"
            @click="onlineKeyword = kw; doOnlineSearch()"
          >
            {{ kw }}
          </button>
        </div>
        <div class="music-online-hero-actions">
          <button type="button" class="music-btn accent" @click="onlineKeyword = '周杰伦'; doOnlineSearch()">立即搜索体验</button>
          <button v-if="!lxSources.length" type="button" class="music-btn" @click="setTab('settings')">导入洛雪源</button>
        </div>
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
          <button type="button" class="music-icon-btn" title="加入歌单" aria-label="加入歌单" @click="playlistTarget = t">＋</button>
        </div>
      </div>
    </section>

    <!-- 歌单 / 收藏 / 历史 -->
    <section v-else-if="tab === 'playlists'" class="music-section">
      <div class="music-lib">
        <aside class="music-lib-rail">
          <div class="music-rail-head">
            <div class="music-rail-title">音乐库</div>
            <div class="music-rail-sub">收藏、歌单与最近播放</div>
          </div>
          <div class="music-rail-group">
            <div class="music-rail-label">我的音乐</div>
            <button
              type="button"
              class="music-rail-nav"
              :class="{ on: collectionView === 'favorites' }"
              @click="selectCollection('favorites')"
            >
              <span class="music-rail-ico">♥</span>
              <span class="grow">我的收藏</span>
              <span class="music-count">{{ favorites.length }}</span>
            </button>
            <button
              type="button"
              class="music-rail-nav"
              :class="{ on: collectionView === 'history' }"
              @click="selectCollection('history')"
            >
              <span class="music-rail-ico">◷</span>
              <span class="grow">最近播放</span>
              <span class="music-count">{{ history.length }}</span>
            </button>
          </div>
          <div class="music-rail-group music-rail-playlists">
            <div class="music-rail-headline">
              <span class="music-rail-label">我的歌单</span>
              <span class="music-count">{{ playlists.length }}</span>
            </div>
            <div class="music-rail-list">
              <button
                v-for="p in playlists"
                :key="p.id"
                type="button"
                class="music-rail-nav"
                :class="{ on: collectionView === 'playlist' && activePlaylistId === p.id }"
                @click="selectPlaylist(p.id)"
              >
                <span class="music-rail-ico">♪</span>
                <span class="grow music-rail-name">{{ p.name }}</span>
                <span class="music-count">{{ p.trackIds?.length || 0 }}</span>
              </button>
              <div v-if="!playlists.length" class="music-rail-empty">还没有歌单，在下面创建</div>
            </div>
            <div class="music-rail-create">
              <input
                v-model="newPlaylistName"
                class="music-input"
                placeholder="新建歌单名称"
                @keydown.enter="onCreatePlaylist()"
              />
              <button type="button" class="music-btn accent" :disabled="!newPlaylistName.trim()" @click="onCreatePlaylist()">
                ＋ 新建
              </button>
            </div>
          </div>
        </aside>

        <div class="music-lib-main">
          <template v-if="collectionView === 'playlist'">
            <template v-if="activePlaylist">
              <div class="music-lib-hero">
                <div class="music-hero-ico">♪</div>
                <div class="music-hero-text">
                  <div class="music-hero-kicker">歌单</div>
                  <h2 class="music-hero-title">{{ activePlaylist.name }}</h2>
                  <div class="music-hero-sub">{{ playlistTracks.length }} 首歌曲 · 按歌单顺序播放</div>
                </div>
                <div class="music-hero-actions">
                  <button type="button" class="music-btn accent" :disabled="!playlistTracks.length" @click="playPlaylist()">
                    ▶ 播放歌单
                  </button>
                  <button type="button" class="music-btn small danger" @click="onDeletePlaylist(activePlaylist.id)">删除</button>
                </div>
              </div>
              <div v-if="!playlistTracks.length" class="music-lib-empty">
                <div class="music-lib-empty-ico">＋</div>
                <div class="music-lib-empty-title">歌单里还没有歌曲</div>
                <p class="music-lib-empty-hint">去曲库或在线列表，点歌曲右侧的「＋」就能加进来。</p>
                <button type="button" class="music-btn accent" @click="setTab('library')">去曲库挑歌</button>
              </div>
              <div v-else class="music-lib-tracks">
                <div v-for="t in playlistTracks" :key="t.id" class="music-row">
                  <button type="button" class="music-row-play" title="播放" @click="playFromLibrary(t, playlistTracks)">▶</button>
                  <div class="music-row-main">
                    <div class="music-row-title">{{ t.title }}</div>
                    <div class="music-row-sub">{{ (t.artists || []).join(' / ') || '未知歌手' }}</div>
                  </div>
                  <button type="button" class="music-icon-btn" title="从歌单移除" @click="removeTrackFromActive(t)">－</button>
                </div>
              </div>
            </template>
            <div v-else class="music-lib-empty music-lib-empty-tall">
              <div class="music-lib-empty-ico">♪</div>
              <div class="music-lib-empty-title">创建第一个歌单</div>
              <p class="music-lib-empty-hint">在左侧输入名称新建歌单；之后从曲库或在线歌曲点「＋」即可加入。</p>
              <button type="button" class="music-btn accent" @click="setTab('library')">去曲库听歌</button>
            </div>
          </template>

          <template v-else-if="collectionView === 'favorites'">
            <div class="music-lib-hero">
              <div class="music-hero-ico">♥</div>
              <div class="music-hero-text">
                <div class="music-hero-kicker">我的音乐</div>
                <h2 class="music-hero-title">我的收藏</h2>
                <div class="music-hero-sub">{{ favorites.length }} 首收藏</div>
              </div>
              <div class="music-hero-actions">
                <button type="button" class="music-btn accent" :disabled="!favoriteTracks.length" @click="playFavorites()">
                  ▶ 播放全部
                </button>
              </div>
            </div>
            <div v-if="!favorites.length" class="music-lib-empty">
              <div class="music-lib-empty-ico">♥</div>
              <div class="music-lib-empty-title">还没有收藏歌曲</div>
              <p class="music-lib-empty-hint">在曲库或在线列表点星标，喜欢的歌会出现在这里。</p>
              <button type="button" class="music-btn accent" @click="setTab('library')">去曲库看看</button>
            </div>
            <div v-else class="music-lib-tracks">
              <div v-for="t in favoriteTracks" :key="t.id" class="music-row">
                <button type="button" class="music-row-play" title="播放" @click="playFromLibrary(t, favoriteTracks)">▶</button>
                <div class="music-row-main">
                  <div class="music-row-title">{{ t.title }}</div>
                  <div class="music-row-sub">{{ (t.artists || []).join(' / ') || '未知歌手' }}</div>
                </div>
                <button type="button" class="music-icon-btn on" title="取消收藏" @click="toggleFav(t)">★</button>
              </div>
            </div>
          </template>

          <template v-else>
            <div class="music-lib-hero">
              <div class="music-hero-ico">◷</div>
              <div class="music-hero-text">
                <div class="music-hero-kicker">我的音乐</div>
                <h2 class="music-hero-title">最近播放</h2>
                <div class="music-hero-sub">{{ historyTracks.length }} 首最近播放</div>
              </div>
              <div class="music-hero-actions">
                <button type="button" class="music-btn small" @click="loadHistory()">刷新</button>
              </div>
            </div>
            <div v-if="!historyTracks.length" class="music-lib-empty">
              <div class="music-lib-empty-ico">◷</div>
              <div class="music-lib-empty-title">还没有播放记录</div>
              <p class="music-lib-empty-hint">在曲库、在线或歌单里播放任意歌曲，这里会自动记录最近听过的歌。</p>
              <button type="button" class="music-btn accent" @click="setTab('library')">去曲库听歌</button>
            </div>
            <div v-else class="music-lib-tracks">
              <div v-for="t in historyTracks" :key="t.id" class="music-row">
                <button type="button" class="music-row-play" title="播放" @click="playFromLibrary(t, historyTracks)">▶</button>
                <div class="music-row-main">
                  <div class="music-row-title">{{ t.title }}</div>
                  <div class="music-row-sub">{{ (t.artists || []).join(' / ') || '未知歌手' }}</div>
                </div>
              </div>
            </div>
          </template>
        </div>
      </div>
    </section>

    <!-- KTV -->
    <section v-else-if="tab === 'ktv'" class="music-section">
      <KtvStage />
    </section>

    <!-- 来源与设置 -->
    <section v-else class="music-section">
      <div class="music-settings-tabs" role="tablist" aria-label="音乐设置分组">
        <button type="button" class="music-settings-tab" :class="{ on: settingsPane === 'all' }" @click="settingsPane = 'all'">全部</button>
        <button type="button" class="music-settings-tab" :class="{ on: settingsPane === 'sources' }" @click="settingsPane = 'sources'">音乐目录</button>
        <button type="button" class="music-settings-tab" :class="{ on: settingsPane === 'lx' }" @click="settingsPane = 'lx'">洛雪与点歌机</button>
        <button type="button" class="music-settings-tab" :class="{ on: settingsPane === 'offline' }" @click="settingsPane = 'offline'">下载与离线</button>
        <button type="button" class="music-settings-tab" :class="{ on: settingsPane === 'diag' }" @click="settingsPane = 'diag'">诊断</button>
      </div>
      <div v-show="settingsPane === 'all' || settingsPane === 'sources' || settingsPane === 'lx'" class="music-two-col" :class="{ single: settingsPane !== 'all' }">
        <div v-show="settingsPane === 'all' || settingsPane === 'sources'" class="card-panel">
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

        <div v-show="settingsPane === 'all' || settingsPane === 'lx'" class="card-panel">
          <div class="music-section-head">
            <div>
              <div class="music-section-title">洛雪（LX）音乐源</div>
              <p class="music-note music-card-hint">
                支持洛雪自定义源脚本（.js）。可导入本地文件、拉取公网直链或粘贴脚本（GitHub / Gitee 文件页地址会自动转为直链）；多个源按顺序回退，解析失败自动尝试下一个。
              </p>
            </div>
            <span class="music-count-pill">{{ lxSources.filter((s) => s.enabled).length }} / {{ lxSources.length }} 启用</span>
          </div>
          <div class="music-muse-row">
            <div class="grow">
              <div class="music-source-name">点歌机曲库（麦动 Muse，可选源）<span class="music-badge">{{ museStatus?.enabled ? '已启用' : '未启用' }}</span></div>
              <p class="music-note music-card-hint">
                启用后 KTV 视频搜索会合并 Muse 点歌机曲库，并在解析时自动跳过不可用的占位线路。
                <template v-if="museStatus?.error"> · {{ museStatus.error }}</template>
                <template v-else-if="museStatus?.enabled"> · 已加载 {{ museStatus?.count ?? 0 }} 首</template>
              </p>
            </div>
            <button type="button" class="music-btn small" :class="{ accent: !museStatus?.enabled }" :disabled="museBusy" @click="toggleMuse()">
              {{ museBusy ? '切换中…' : museStatus?.enabled ? '关闭' : '启用' }}
            </button>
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
                <input v-model="lxUrl" class="music-input grow" placeholder="https://…/source.js（支持 GitHub / Gitee 文件链接）" @keydown.enter="onFetchLxUrl()" />
                <button type="button" class="music-btn accent" :disabled="lxBusy || !lxUrl.trim()" @click="onFetchLxUrl()">
                  {{ lxBusy ? '拉取中…' : '拉取并导入' }}
                </button>
              </div>
              <p class="music-note">支持公网 http/https 直链与 GitHub / Gitee 文件页，自动拦截本机与内网地址；拉取后同样会隔离执行并校验平台。</p>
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
          <div v-else class="music-empty-inline">尚未导入洛雪源（可选；内置源已可直接解析主流平台）</div>
        </div>

        <div v-show="settingsPane === 'all' || settingsPane === 'lx'" class="card-panel music-resolver-card">
          <div class="music-section-head">
            <div>
              <div class="music-section-title">播放解析源</div>
              <p class="music-note music-card-hint">
                在线曲目解析时，内置源与下方洛雪源会并发尝试，谁先返回可用地址用谁；可分别启停并调整优先级。
              </p>
            </div>
            <span class="music-count-pill">{{ resolverOrder.filter((k) => resolverEnabled(k)).length }}/2 启用</span>
          </div>
          <div class="music-source-list">
            <div v-for="(key, idx) in resolverOrder" :key="key" class="music-source-item music-resolver-item">
              <div class="grow">
                <div class="music-source-name">
                  {{ idx + 1 }}. {{ key === 'builtin' ? '内置源' : '洛雪源' }}
                  <span class="music-badge" :class="resolverEnabled(key) ? 'ok' : 'off'">{{ resolverEnabled(key) ? '已启用' : '已关闭' }}</span>
                </div>
                <div class="music-source-path">
                  <template v-if="key === 'builtin'">网易云 / QQ 音乐 / 酷狗 / 酷我（内置直链协议，开箱即用，无需导入）</template>
                  <template v-else>用户导入的 LX 脚本（当前 {{ lxSources.filter((s) => s.enabled).length }} 个启用；{{ lxSources.length ? '仍可继续导入/管理' : '暂未导入，可选' }}）</template>
                </div>
              </div>
              <div class="music-lx-actions">
                <button type="button" class="music-btn small" :disabled="idx === 0 || resolverBusy" @click="moveResolver(key, -1)">上移</button>
                <button type="button" class="music-btn small" :disabled="idx === resolverOrder.length - 1 || resolverBusy" @click="moveResolver(key, 1)">下移</button>
                <button type="button" class="music-btn small" :class="{ accent: !resolverEnabled(key) }" :disabled="resolverBusy" @click="toggleResolver(key)">{{ resolverEnabled(key) ? '关闭' : '启用' }}</button>
              </div>
            </div>
          </div>
          <p class="music-note music-card-hint">
            内置源当前覆盖：{{ builtinPlatforms().map((p) => ({ wy: '网易云', tx: 'QQ 音乐', kg: '酷狗', kw: '酷我' } as Record<string, string>)[p] || p).join(' / ') }}；咪咕等其它平台走洛雪源。两者全部关闭时在线曲目将无法播放。
          </p>
        </div>
      </div>

      <div v-show="settingsPane === 'all' || settingsPane === 'offline' || settingsPane === 'diag'" class="music-two-col" :class="{ single: settingsPane !== 'all' }">
        <div v-show="settingsPane === 'all' || settingsPane === 'offline'" class="card-panel">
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

        <div v-show="settingsPane === 'all' || settingsPane === 'diag'" class="card-panel">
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
          <div v-if="musicPlayer.current.coverUrl" class="now-backdrop" :style="{ backgroundImage: `url(${musicPlayer.current.coverUrl})` }" aria-hidden="true"></div>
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
              <div class="now-lyrics-head">
                <div class="now-lyrics-title">歌词</div>
                <div class="now-lyrics-tools">
                  <button type="button" class="music-btn small" title="歌词提前 0.5 秒" @click="shiftNowLyricOffset(-500)">词 -0.5</button>
                  <span class="now-lyric-offset">{{ nowLyricOffsetMs > 0 ? '+' : '' }}{{ (nowLyricOffsetMs / 1000).toFixed(1) }}s</span>
                  <button type="button" class="music-btn small" title="歌词延后 0.5 秒" @click="shiftNowLyricOffset(500)">词 +0.5</button>
                  <button type="button" class="music-btn small" @click="openLyricEditor()">编辑</button>
                </div>
              </div>
              <div v-if="lyricEditing" class="now-lyric-editor">
                <textarea v-model="lyricDraft" class="music-textarea" rows="6" placeholder="粘贴 LRC 歌词，例如：[00:12.00]歌词内容" />
                <div class="music-section-actions">
                  <button type="button" class="music-btn small accent" :disabled="lyricSaving" @click="onSaveLyric()">{{ lyricSaving ? '保存中…' : '保存歌词' }}</button>
                  <button type="button" class="music-btn small" @click="lyricEditing = false">取消</button>
                </div>
              </div>
              <template v-else>
                <div v-if="musicPlayer.lyricLoading && !nowLyric.lines.length" class="music-empty-inline">正在获取歌词与封面…</div>
                <div v-else-if="!nowLyric.lines.length" class="music-empty-inline">
                  {{ musicPlayer.current.online ? '在线曲目暂无歌词（可点「编辑」粘贴歌词）' : '暂无歌词，可点「编辑」粘贴歌词或放同名 .lrc 后重新扫描' }}
                </div>
                <div v-for="ln in nowLyricWindow" :key="ln.timeMs + ln.text" class="now-lyric-line" :class="{ active: ln.timeMs === nowLyric.lines[nowActiveLine]?.timeMs }">
                  {{ ln.text }}
                </div>
              </template>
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
            <div v-for="(q, qi) in musicPlayer.queue" :key="q.id + '-' + qi" class="music-row now-queue-row" :class="{ playing: qi === musicPlayer.index }" draggable="true" @dragstart="queueDragFrom = qi" @dragover.prevent @drop="onQueueDrop(qi)">
              <button type="button" class="music-row-play" @click="playQueueItem(qi)">▶</button>
              <div class="music-row-main">
                <div class="music-row-title">{{ q.title }}</div>
                <div class="music-row-sub">{{ (q.artists || []).join(' / ') }}</div>
              </div>
              <button type="button" class="music-icon-btn" title="上移" :disabled="qi === 0" @click="moveQueueBy(qi, -1)">↑</button>
              <button type="button" class="music-icon-btn" title="下移" :disabled="qi === musicPlayer.queue.length - 1" @click="moveQueueBy(qi, 1)">↓</button>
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
.music-exit {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: 2.25rem;
  padding: 0 0.95rem;
  border-radius: 999px;
  border: 1px solid var(--color-line);
  background: var(--color-card);
  color: var(--color-ink-2);
  font-size: var(--fs-sm);
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  transition: background-color 0.16s ease, border-color 0.16s ease, color 0.16s ease;
}
.music-exit:hover {
  color: var(--color-ink);
  background: var(--color-card-hover);
  border-color: var(--color-accent);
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
.music-toolbar-card {
  padding: 0.5rem;
  border: 1px solid var(--color-line);
  border-radius: 1rem;
  background: var(--color-card);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.02);
}
.music-toolbar-card .music-input,
.music-toolbar-card .music-select {
  background: var(--color-surface);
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
/* 焦点框统一交给 tv-nav 的 .meow-tv-focus，避免 outline 与 box-shadow 环叠加 */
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
.music-two-col.single { grid-template-columns: minmax(0, 1fr); }
.music-settings-tabs {
  display: flex;
  flex-wrap: wrap;
  gap: 0.4rem;
  margin-bottom: 0.75rem;
}
.music-settings-tab {
  height: 2rem;
  padding: 0 0.85rem;
  border-radius: 999px;
  border: 1px solid var(--color-line);
  background: transparent;
  color: var(--color-ink-3);
  font-size: var(--fs-mini);
  cursor: pointer;
}
.music-settings-tab.on {
  color: var(--color-bg);
  background: var(--color-accent);
  border-color: transparent;
  font-weight: 700;
}
.music-muse-row {
  display: flex;
  align-items: center;
  gap: 0.6rem;
  margin-bottom: 0.65rem;
  padding: 0.55rem 0.7rem;
  border-radius: 0.7rem;
  border: 1px solid var(--color-line);
  background: rgba(255, 255, 255, 0.03);
}
.music-muse-row .music-source-name { display: flex; align-items: center; gap: 0.4rem; flex-wrap: wrap; }
.music-row-cover {
  flex: 0 0 auto;
  width: 2.1rem;
  height: 2.1rem;
  border-radius: 0.5rem;
  overflow: hidden;
  display: grid;
  place-items: center;
  background: rgba(255, 255, 255, 0.06);
  font-size: 0.75rem;
  color: var(--color-ink-3);
}
.music-row-cover img { width: 100%; height: 100%; object-fit: cover; display: block; }
.music-playlist-grid {
  display: grid;
  grid-template-columns: 15rem minmax(0, 1fr);
  gap: 0.75rem;
  align-items: start;
}

/* ---------------- 音乐库：歌单 / 收藏 / 最近播放统一主从布局 ---------------- */
.music-lib {
  display: grid;
  grid-template-columns: 22% minmax(0, 1fr);
  min-height: 30rem;
  border: 1px solid var(--color-line);
  border-radius: 1.25rem;
  overflow: hidden;
  background: var(--color-card);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.025), 0 24px 48px -38px rgba(0, 0, 0, 0.9);
}
.music-lib-rail {
  display: flex;
  flex-direction: column;
  gap: 0.85rem;
  min-width: 0;
  padding: 1rem 0.8rem;
  background: var(--color-surface);
  border-right: 1px solid var(--color-line);
}
.music-rail-head {
  padding: 0.1rem 0.3rem 0.25rem;
}
.music-rail-title {
  font-size: var(--fs-lg);
  font-weight: 800;
  letter-spacing: 0.01em;
  color: var(--color-ink);
}
.music-rail-sub {
  margin-top: 0.18rem;
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
}
.music-rail-label {
  padding: 0 0.35rem;
  margin-bottom: 0.3rem;
  font-size: var(--fs-mini);
  letter-spacing: 0.08em;
  color: var(--color-ink-3);
}
.music-rail-headline {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-right: 0.4rem;
  margin-bottom: 0.3rem;
}
.music-rail-headline .music-rail-label {
  margin-bottom: 0;
}
.music-rail-nav {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 0.55rem;
  padding: 0.5rem 0.55rem;
  border: 1px solid transparent;
  border-radius: 0.75rem;
  background: transparent;
  color: var(--color-ink-2);
  font-size: var(--fs-sm);
  text-align: left;
  cursor: pointer;
  transition: background-color 0.15s ease, color 0.15s ease, border-color 0.15s ease;
}
.music-rail-nav:hover {
  background: var(--color-card-hover);
  color: var(--color-ink);
}
.music-rail-nav.on {
  background: var(--color-card);
  border-color: var(--color-line);
  color: var(--color-ink);
  font-weight: 600;
  box-shadow: inset 2px 0 0 var(--color-accent);
}
.music-rail-ico {
  width: 1.65rem;
  height: 1.65rem;
  border-radius: 0.5rem;
  display: grid;
  place-items: center;
  flex: 0 0 auto;
  background: var(--color-card-hover);
  color: var(--color-accent);
  font-size: var(--fs-mini);
}
.music-rail-nav.on .music-rail-ico {
  background: var(--color-accent);
  color: var(--color-on-accent);
}
.music-rail-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.music-rail-list {
  display: flex;
  flex-direction: column;
  gap: 0.15rem;
  min-height: 0;
  max-height: 18rem;
  overflow-y: auto;
}
.music-rail-empty {
  padding: 0.35rem 0.45rem;
  font-size: var(--fs-mini);
  line-height: 1.6;
  color: var(--color-ink-3);
}
.music-rail-create {
  display: flex;
  gap: 0.35rem;
  margin-top: 0.55rem;
}
.music-rail-create .music-input {
  flex: 1;
  min-width: 0;
  min-height: 2.25rem;
  padding: 0.35rem 0.55rem;
  border-radius: 0.65rem;
  font-size: var(--fs-mini);
}
.music-rail-create .music-btn {
  min-height: 2.25rem;
  padding: 0.35rem 0.65rem;
  border-radius: 0.65rem;
  font-size: var(--fs-mini);
}
.music-lib-main {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 0.85rem;
  padding: 1.1rem 1.2rem 1.25rem;
}
.music-lib-hero {
  position: relative;
  overflow: hidden;
  display: flex;
  align-items: center;
  gap: 0.85rem;
  padding: 0.85rem 0.95rem;
  border: 1px solid var(--color-line);
  border-radius: 1rem;
  background: linear-gradient(120deg, var(--color-surface), var(--color-card));
}
.music-lib-hero::after {
  content: '';
  position: absolute;
  right: -2.2rem;
  top: -2.4rem;
  width: 8.5rem;
  height: 8.5rem;
  border-radius: 50%;
  background: var(--color-accent);
  opacity: 0.08;
  pointer-events: none;
}
.music-hero-ico {
  position: relative;
  z-index: 1;
  width: 3.1rem;
  height: 3.1rem;
  border-radius: 0.95rem;
  display: grid;
  place-items: center;
  flex: 0 0 auto;
  background: var(--color-accent);
  color: var(--color-on-accent);
  font-size: 1.45rem;
  font-weight: 800;
  box-shadow: 0 14px 26px -16px var(--color-accent);
}
.music-hero-text {
  position: relative;
  z-index: 1;
  flex: 1;
  min-width: 0;
}
.music-hero-kicker {
  font-size: var(--fs-mini);
  color: var(--color-accent);
  letter-spacing: 0.08em;
}
.music-hero-title {
  margin: 0.12rem 0 0;
  font-size: var(--fs-title);
  font-weight: 800;
  color: var(--color-ink);
  line-height: 1.25;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.music-hero-sub {
  margin-top: 0.2rem;
  font-size: var(--fs-mini);
  color: var(--color-ink-3);
}
.music-hero-actions {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  gap: 0.45rem;
  flex-wrap: wrap;
  margin-left: auto;
}
.music-lib-tracks {
  display: flex;
  flex-direction: column;
}
.music-lib-tracks .music-row {
  padding: 0.6rem 0.25rem;
}
.music-lib-empty {
  flex: 1;
  min-height: 16rem;
  margin-top: 0.1rem;
  padding: 2.2rem 1.2rem;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  text-align: center;
  border: 1px dashed var(--color-line);
  border-radius: 1rem;
  background: var(--color-surface);
}
.music-lib-empty-tall {
  min-height: 24rem;
}
.music-lib-empty-ico {
  width: 3.6rem;
  height: 3.6rem;
  border-radius: 1.1rem;
  display: grid;
  place-items: center;
  margin-bottom: 0.75rem;
  border: 1px solid var(--color-line);
  background: var(--color-card);
  color: var(--color-accent);
  font-size: 1.6rem;
  box-shadow: 0 16px 28px -20px var(--color-accent);
}
.music-lib-empty-title {
  font-size: var(--fs-lg);
  font-weight: 800;
  color: var(--color-ink);
}
.music-lib-empty-hint {
  max-width: 27rem;
  margin: 0.4rem auto 0.95rem;
  font-size: var(--fs-sm);
  line-height: 1.7;
  color: var(--color-ink-2);
}

/* 在线页首次进入：设计过的搜索引导空态，而不是大片留白 */
.music-online-hero {
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  padding: 2.2rem 1.4rem 2.3rem;
  border-radius: 1.2rem;
  background: linear-gradient(180deg, var(--color-card), var(--color-surface));
}
.music-online-hero-ico {
  width: 3.8rem;
  height: 3.8rem;
  border-radius: 1.2rem;
  display: grid;
  place-items: center;
  margin-bottom: 0.8rem;
  border: 1px solid var(--color-line);
  background: var(--color-card);
  color: var(--color-accent);
  font-size: 1.8rem;
  box-shadow: 0 16px 28px -20px var(--color-accent);
}
.music-online-hero-title {
  font-size: var(--fs-lg);
  font-weight: 800;
  color: var(--color-ink);
}
.music-online-hero-hint {
  max-width: 32rem;
  margin: 0.45rem auto 0;
  font-size: var(--fs-sm);
  line-height: 1.7;
  color: var(--color-ink-2);
}
.music-online-providers {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 0.4rem;
  margin: 0.9rem 0 0.55rem;
}
.music-online-providers span {
  padding: 0.22rem 0.65rem;
  border: 1px solid var(--color-line);
  border-radius: 999px;
  background: var(--color-card);
  color: var(--color-ink-2);
  font-size: var(--fs-mini);
}
.music-online-quick {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 0.4rem;
  margin: 0.35rem 0 1.05rem;
}
.music-quick-chip {
  padding: 0.3rem 0.75rem;
  border: 1px solid var(--color-line);
  border-radius: 999px;
  background: transparent;
  color: var(--color-ink-2);
  font-size: var(--fs-mini);
  cursor: pointer;
  transition: border-color 0.15s ease, color 0.15s ease, background-color 0.15s ease;
}
.music-quick-chip:hover {
  border-color: var(--color-accent);
  color: var(--color-accent);
  background: var(--color-card);
}
.music-online-hero-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 0.5rem;
}
@media (max-width: 860px) {
  .music-two-col,
  .music-playlist-grid {
    grid-template-columns: 1fr;
  }
  .music-lib {
    grid-template-columns: 1fr;
    min-height: 0;
  }
  .music-lib-rail {
    border-right: 0;
    border-bottom: 1px solid var(--color-line);
    padding: 0.85rem;
  }
  .music-rail-list {
    max-height: none;
  }
  .music-lib-main {
    padding: 0.85rem;
  }
  .music-lib-hero {
    flex-wrap: wrap;
    align-items: flex-start;
  }
  .music-hero-actions {
    width: 100%;
    margin-left: 0;
  }
  .music-lib-empty-tall {
    min-height: 15rem;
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
  position: relative;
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
/* 用当前曲目封面给「正在播放」铺一层模糊海报氛围，缺封面时不渲染 */
.now-backdrop {
  position: absolute;
  inset: 0;
  z-index: 0;
  background-size: cover;
  background-position: center;
  filter: blur(56px) saturate(1.15);
  opacity: 0.26;
  pointer-events: none;
}
.now-panel > *:not(.now-backdrop) {
  position: relative;
  z-index: 1;
}
.music-resolver-item {
  flex-wrap: wrap;
}
/* 「全部」两列布局时把播放解析源排在右列（洛雪卡下方），与洛雪源分组同列 */
.music-resolver-card {
  grid-column: 2;
}
.music-two-col.single .music-resolver-card {
  grid-column: auto;
}
.music-count-pill {
  font-size: var(--fs-mini);
  color: var(--color-ink-2);
  border: 1px solid var(--color-line);
  border-radius: 999px;
  padding: 0.15rem 0.55rem;
  white-space: nowrap;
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
.now-lyrics-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 0.5rem;
  flex-wrap: wrap;
}
.now-lyrics-tools {
  display: flex;
  align-items: center;
  gap: 0.3rem;
  margin-bottom: 0.3rem;
}
.now-lyric-offset {
  min-width: 2.6rem;
  text-align: center;
  font-size: 0.68rem;
  color: var(--color-ink-3);
  font-variant-numeric: tabular-nums;
}
.now-lyric-editor { display: flex; flex-direction: column; gap: 0.45rem; }
.music-textarea {
  width: 100%;
  box-sizing: border-box;
  border-radius: 0.6rem;
  border: 1px solid var(--color-line);
  background: rgba(255, 255, 255, 0.04);
  color: var(--color-ink);
  padding: 0.5rem 0.6rem;
  font-size: var(--fs-mini);
  line-height: 1.6;
  resize: vertical;
}
.now-queue-row[draggable='true'] { cursor: grab; }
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
  /* 竖屏：头部分两行且 tabs 横向滚动；列表触控目标放大、隐藏次要序号 */
  .music-page {
    padding: 0.55rem 0.75rem calc(11.8rem + env(safe-area-inset-bottom));
  }
  .music-head {
    position: sticky;
    top: 0;
    z-index: 20;
    margin: 0 -0.75rem 0.6rem;
    padding: 0.5rem 0.75rem 0.55rem;
    background: var(--color-base);
    border-bottom: 1px solid var(--color-line);
    flex-wrap: wrap;
    gap: 0.45rem;
  }
  .music-head-title {
    flex: 1;
    min-width: 0;
    font-size: var(--fs-lg);
  }
  .music-logo {
    width: 1.9rem;
    height: 1.9rem;
    border-radius: 0.62rem;
  }
  .music-tabs {
    order: 3;
    width: 100%;
    margin-left: 0;
    flex-wrap: nowrap;
    overflow-x: auto;
    -webkit-overflow-scrolling: touch;
    scrollbar-width: none;
    gap: 0.25rem;
    padding: 0.2rem;
    border-radius: 0.85rem;
  }
  .music-tabs::-webkit-scrollbar {
    display: none;
  }
  .music-tab {
    flex: 0 0 auto;
    min-height: 2.35rem;
    padding: 0.45rem 0.8rem;
  }
  .music-exit {
    height: 2.35rem;
    padding: 0 0.8rem;
  }
  .music-toolbar {
    gap: 0.45rem;
  }
  .music-toolbar .music-input.grow {
    flex: 1 1 100%;
  }
  .music-toolbar .music-select {
    flex: 1 1 calc(50% - 0.225rem);
    max-width: none;
    min-width: 0;
  }
  .music-toolbar > .music-btn {
    flex: 1 1 100%;
    min-height: 2.7rem;
  }
  .music-input,
  .music-select,
  .music-btn {
    min-height: 2.7rem;
    font-size: var(--fs-sm);
  }
  .music-btn.small {
    min-height: 2.2rem;
  }
  .music-list {
    padding: 0.15rem 0.55rem;
  }
  .music-row {
    padding: 0.55rem 0.1rem;
    gap: 0.4rem;
  }
  .music-row-play {
    width: 2.5rem;
    height: 2.5rem;
    font-size: var(--fs-sm);
  }
  .music-icon-btn {
    width: 2.45rem;
    height: 2.45rem;
  }
  .music-row-index {
    display: none;
  }
  .music-cover-sm {
    width: 2.55rem;
    height: 2.55rem;
  }
  .music-row-dur {
    display: none;
  }
  .music-btn:active,
  .music-tab:active,
  .music-row-play:active,
  .music-icon-btn:active {
    transform: scale(0.95);
  }

  /* Now Playing 竖屏底部抽屉 */
  .music-modal-mask,
  .now-mask {
    padding: 0;
    align-items: flex-end;
  }
  .now-panel {
    width: 100%;
    max-width: none;
    max-height: 92vh;
    border-radius: 1.1rem 1.1rem 0 0;
    padding: 0.85rem 0.9rem calc(1rem + env(safe-area-inset-bottom));
  }
  .now-head {
    margin-bottom: 0.5rem;
  }
  .now-head .music-btn {
    min-height: 2.5rem;
  }
  .now-body {
    gap: 0.55rem;
  }
  .now-cover {
    width: 7.5rem;
    height: 7.5rem;
    margin-bottom: 0.45rem;
    border-radius: 1rem;
  }
  .now-title {
    font-size: var(--fs-lg);
  }
  .now-artist {
    font-size: var(--fs-sm);
  }
  .now-lyrics {
    min-height: 5.5rem;
    max-height: 8.5rem;
  }
  .now-lyric-line {
    line-height: 1.75;
  }
  .now-progress-row {
    margin-top: 0.55rem;
  }
  .now-controls {
    gap: 0.4rem;
  }
  .now-controls .music-btn {
    min-height: 2.55rem;
    padding: 0 0.7rem;
  }
  .now-controls .grow {
    display: none;
  }
  .now-controls .music-btn.big {
    order: -1;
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
html[data-tv='1'] .music-rail-nav {
  min-height: 2.75rem;
  padding: 0.55rem 0.6rem;
}
html[data-tv='1'] .music-rail-create .music-input,
html[data-tv='1'] .music-rail-create .music-btn {
  min-height: 2.6rem;
}
html[data-tv='1'] .music-online-hero {
  padding: 1.8rem 1.4rem;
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