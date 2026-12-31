import { apiBase, configProxies } from './index'

export interface MusicTrack {
  id: string
  title: string
  artists: string[]
  album?: string
  sourceId?: string
  sourceName?: string
  relPath?: string
  dir?: string
  ext?: string
  size?: number
  mtime?: number
  mediaKind?: string
  vocalVariant?: string
  streamUrl?: string
  hasLyrics?: boolean
  ktv?: {
    mediaKind?: string
    vocalMode?: string
    originalId?: string
    accompanimentId?: string
    originalTitle?: string
  }
  /** 在线曲目字段（来自 /api/music/online/search） */
  platform?: string
  remoteId?: string
  coverUrl?: string
  durationMs?: number
  previewUrl?: string
  lxCapable?: boolean
  source?: string
  sourceLabel?: string
  /** 平台解析附加字段：QQ strMediaMid/albumMid、酷狗 hash 等 */
  extra?: Record<string, unknown>
  /** 在线解析得到的流格式：dash 表示需要 dash.js */
  streamFormat?: string
  online?: boolean
  lyricText?: string
  lyricSource?: string
  resolvedUrl?: string
}

export interface MusicSource {
  id: string
  name: string
  type: string
  path: string
  addedAt?: number
  libId?: string
  libType?: string
  libName?: string
  available?: boolean
}

export interface MusicLibraryLib {
  id: string
  name: string
  type: string
  base?: string
  root?: string
  provider?: string
  loggedIn?: boolean
}

export interface MusicPlaylist {
  id: string
  name: string
  trackIds: string[]
  createdAt?: number
  /** 导入歌单 / 歌单里在线曲目的完整元数据（本地曲库按 trackIds 解析，在线曲目靠这里离线保留）。 */
  onlineTracks?: MusicTrack[]
  source?: string
  externalId?: string
  coverUrl?: string
  sourceUrl?: string
  syncedAt?: number
  remoteTotal?: number
  truncated?: boolean
}

export interface LxSource {
  id: string
  name: string
  enabled: boolean
  platforms: string[]
  status: string
  scriptLength?: number
  addedAt?: number
  priority?: number
  lastTestAt?: number
  lastError?: string
  sourceUrl?: string
}

export interface MusicRuntimeInfo {
  nodeRuntime: boolean
  drpyBase: string
  lxAvailable: boolean
}

export interface MusicDownload {
  id: string
  trackId?: string
  title: string
  artist?: string
  album?: string
  coverUrl?: string
  platform?: string
  remoteId?: string
  file?: string
  ext?: string
  status: string
  received?: number
  total?: number
  error?: string
  createdAt?: number
  updatedAt?: number
  attempts?: number
}

function authHeaders(json = true): Record<string, string> {
  const h: Record<string, string> = {}
  if (json) h['Content-Type'] = 'application/json'
  const token =
    typeof localStorage !== 'undefined' ? localStorage.getItem('meow.authToken') || '' : ''
  if (token) h['X-Meow-Token'] = token
  return h
}

async function req<T>(path: string, init?: RequestInit): Promise<T> {
  const r = await fetch(`${apiBase()}${path}`, {
    ...init,
    headers: { ...authHeaders(!!init?.body), ...(init?.headers || {}) },
  })
  let data: unknown = null
  try {
    data = await r.json()
  } catch {
    data = null
  }
  if (!r.ok) {
    const msg = (data as { msg?: string } | null)?.msg || `HTTP ${r.status}`
    throw new Error(msg)
  }
  return data as T
}

export function musicStreamUrl(track: MusicTrack): string {
  if (track.streamUrl) {
    if (/^https?:\/\//i.test(track.streamUrl)) return track.streamUrl
    return `${apiBase()}${track.streamUrl}`
  }
  if (track.previewUrl) return track.previewUrl
  return `${apiBase()}/api/music/stream?id=${encodeURIComponent(track.id)}`
}

export function fetchMusicSources() {
  return req<{ ok: boolean; sources: MusicSource[]; runtime?: MusicRuntimeInfo }>('/api/music/sources')
}

export function addMusicSource(path: string, name = '') {
  return req<{ ok: boolean; source?: MusicSource; msg?: string; code?: string }>('/api/music/sources', {
    method: 'POST',
    body: JSON.stringify({ path, name }),
  })
}

export function addMusicLibrarySource(libraryId: string, path = '', name = '') {
  return req<{ ok: boolean; source?: MusicSource; msg?: string; code?: string }>('/api/music/sources', {
    method: 'POST',
    body: JSON.stringify({ libraryId, path, name }),
  })
}

export function fetchMusicLibraryLibs() {
  return req<{ ok: boolean; libs: MusicLibraryLib[] }>('/api/music/library-libs')
}

export function fetchMusicGroups(by: 'artist' | 'album') {
  return req<{ ok: boolean; by: string; groups: { name: string; count: number; coverUrl?: string }[] }>(
    `/api/music/library/groups?by=${by}`,
  )
}

export function fetchMusicLibraryHealth() {
  return req<{
    ok: boolean
    missing: MusicTrack[]
    duplicates: { key: string; items: MusicTrack[] }[]
    trackCount: number
  }>('/api/music/library/health')
}

export function cleanupMusicLibrary(action: 'remove_missing' | 'remove_duplicates') {
  return req<{ ok: boolean; removed?: number; remaining?: number; msg?: string }>(
    '/api/music/library/cleanup',
    { method: 'POST', body: JSON.stringify({ action }) },
  )
}

export function deleteMusicSource(id: string) {
  return req<{ ok: boolean }>(`/api/music/sources?id=${encodeURIComponent(id)}`, {
    method: 'DELETE',
    body: '{}',
  })
}

export function scanMusic() {
  return req<{
    ok: boolean
    tracks: number
    errors?: number
    elapsedMs?: number
    sources?: Record<string, { name?: string; ok?: boolean; tracks?: number; error?: string }>
  }>('/api/music/scan', { method: 'POST', body: '{}' })
}

export function fetchTracks(params: {
  q?: string
  source?: string
  kind?: string
  artist?: string
  album?: string
  sort?: string
  page?: number
  pageSize?: number
} = {}) {
  const qs = new URLSearchParams()
  if (params.q) qs.set('q', params.q)
  if (params.source) qs.set('source', params.source)
  if (params.kind) qs.set('kind', params.kind)
  if (params.artist) qs.set('artist', params.artist)
  if (params.album) qs.set('album', params.album)
  if (params.sort) qs.set('sort', params.sort)
  if (params.page) qs.set('page', String(params.page))
  if (params.pageSize) qs.set('pageSize', String(params.pageSize))
  return req<{ ok: boolean; items: MusicTrack[]; total: number; page: number; pageSize: number; scannedAt?: number }>(
    `/api/music/tracks?${qs.toString()}`,
  )
}

export function fetchTrack(id: string) {
  return req<{ ok: boolean; item?: MusicTrack; msg?: string; code?: string }>(
    `/api/music/track?id=${encodeURIComponent(id)}`,
  )
}

export function fetchLyrics(id: string) {
  return req<{ ok: boolean; text: string; source: string }>(
    `/api/music/lyrics?id=${encodeURIComponent(id)}`,
  )
}

export function saveLyrics(trackId: string, text: string) {
  return req<{ ok: boolean }>('/api/music/lyrics', {
    method: 'POST',
    body: JSON.stringify({ trackId, text }),
  })
}

export function fetchFavorites() {
  return req<{ ok: boolean; favorites: string[] }>('/api/music/favorites')
}

export function addFavorite(trackId: string) {
  return req<{ ok: boolean; favorites: string[] }>('/api/music/favorites', {
    method: 'POST',
    body: JSON.stringify({ trackId }),
  })
}

export function removeFavorite(trackId: string) {
  return req<{ ok: boolean; favorites: string[] }>(
    `/api/music/favorites?trackId=${encodeURIComponent(trackId)}`,
    { method: 'DELETE', body: '{}' },
  )
}

export function fetchHistory() {
  return req<{ ok: boolean; items: { trackId: string; at: number; posMs: number }[] }>('/api/music/history')
}

export function addHistory(trackId: string, posMs = 0) {
  return req<{ ok: boolean }>('/api/music/history', {
    method: 'POST',
    body: JSON.stringify({ trackId, posMs }),
  })
}

export interface MusicAccountInfo {
  platform: string
  connected: boolean
  nickname?: string
  uid?: string
  avatarUrl?: string
  boundAt?: number
}

export interface MusicAccountsState {
  ok: boolean
  accounts: Record<'wy' | 'tx', MusicAccountInfo>
  supported?: string[]
  msg?: string
  code?: string
}

export interface UserPlaylistItem {
  id: string
  name: string
  coverUrl?: string
  trackCount: number
  liked?: boolean
  collected?: boolean
  created?: boolean
  synced?: boolean
  localPlaylistId?: string
}

export function fetchMusicAccounts() {
  return req<MusicAccountsState>('/api/music/accounts')
}

export function musicAccountAction(body: {
  action: 'qrStart' | 'qrPoll' | 'bindCookie' | 'logout'
  platform?: string
  key?: string
  cookie?: string
  uid?: string
}) {
  return req<MusicAccountsState & {
    platform?: string
    status?: string
    key?: string
    loginUrl?: string
    imageDataUrl?: string
    account?: MusicAccountInfo
  }>('/api/music/accounts', {
    method: 'POST',
    body: JSON.stringify(body),
  })
}

export function fetchAccountPlaylists(platform: string) {
  return req<{
    ok: boolean
    platform?: string
    account?: MusicAccountInfo
    playlists?: UserPlaylistItem[]
    msg?: string
    code?: string
  }>(`/api/music/accounts/playlists?platform=${encodeURIComponent(platform)}`)
}

export function syncAccountPlaylist(platform: string, playlistId: string) {
  return req<{
    ok: boolean
    playlist?: MusicPlaylist
    playlists?: MusicPlaylist[]
    created?: boolean
    imported?: number
    truncated?: boolean
    msg?: string
    code?: string
  }>('/api/music/accounts/sync', {
    method: 'POST',
    body: JSON.stringify({ platform, playlistId }),
  })
}

export function fetchPlaylists() {
  return req<{ ok: boolean; playlists: MusicPlaylist[] }>('/api/music/playlists')
}

export function createPlaylist(name: string) {
  return req<{ ok: boolean; playlists: MusicPlaylist[] }>('/api/music/playlists', {
    method: 'POST',
    body: JSON.stringify({ action: 'create', name }),
  })
}

export function deletePlaylist(id: string) {
  return req<{ ok: boolean; playlists: MusicPlaylist[] }>('/api/music/playlists', {
    method: 'POST',
    body: JSON.stringify({ action: 'delete', id }),
  })
}

export function addToPlaylist(id: string, track: MusicTrack) {
  const online = track.online || !!track.platform
  return req<{ ok: boolean; playlist?: MusicPlaylist; msg?: string }>('/api/music/playlists', {
    method: 'POST',
    body: JSON.stringify({ action: 'add', id, trackId: track.id, track: online ? { ...track, online: true } : undefined }),
  })
}

/** 从 QQ 音乐 / 网易云公开歌单链接导入为本地歌单（不需要登录）。 */
export function importMusicPlaylist(url: string, platform = 'auto') {
  return req<{
    ok: boolean
    playlist?: MusicPlaylist
    playlists?: MusicPlaylist[]
    imported?: number
    truncated?: boolean
    msg?: string
    code?: string
  }>('/api/music/playlists', {
    method: 'POST',
    body: JSON.stringify({ action: 'import', url, platform }),
  })
}

export function removeFromPlaylist(id: string, trackId: string) {
  return req<{ ok: boolean; playlist?: MusicPlaylist }>('/api/music/playlists', {
    method: 'POST',
    body: JSON.stringify({ action: 'remove', id, trackId }),
  })
}

export function movePlaylistTrack(id: string, trackId: string, delta: number) {
  return req<{ ok: boolean; playlist?: MusicPlaylist; msg?: string }>('/api/music/playlists', {
    method: 'POST',
    body: JSON.stringify({ action: 'move', id, trackId, delta }),
  })
}

export function renamePlaylist(id: string, name: string) {
  return req<{ ok: boolean; playlist?: MusicPlaylist; msg?: string }>('/api/music/playlists', {
    method: 'POST',
    body: JSON.stringify({ action: 'rename', id, name }),
  })
}

export function importTextPlaylist(name: string, text: string) {
  return req<{
    ok: boolean
    playlist?: MusicPlaylist
    playlists?: MusicPlaylist[]
    imported?: number
    matchedLocal?: number
    matchedOnline?: number
    unmatched?: number
    msg?: string
  }>('/api/music/playlists', {
    method: 'POST',
    body: JSON.stringify({ action: 'importText', name, text }),
  })
}

export function exportPlaylist(id: string, format: 'm3u' | 'txt') {
  return req<{ ok: boolean; format?: string; filename?: string; text?: string; msg?: string }>(
    `/api/music/playlists/export?id=${encodeURIComponent(id)}&format=${format}`,
  )
}

export function fetchDownloads() {
  return req<{ ok: boolean; items: MusicDownload[]; bytesUsed?: number; quotaMb?: number }>('/api/music/downloads')
}

export function startDownload(body: {
  url: string
  title: string
  artist?: string
  ext?: string
  trackId?: string
  album?: string
  coverUrl?: string
  platform?: string
  remoteId?: string
}) {
  return req<{ ok: boolean; item?: MusicDownload; msg?: string }>('/api/music/downloads', {
    method: 'POST',
    body: JSON.stringify(body),
  })
}

export function startBatchDownloads(items: MusicTrack[]) {
  return req<{ ok: boolean; queued?: number; msg?: string }>('/api/music/downloads', {
    method: 'POST',
    body: JSON.stringify({ items }),
  })
}

export function downloadAction(id: string, action: 'pause' | 'resume' | 'retry' | 'cancel') {
  return req<{ ok: boolean; item?: MusicDownload; msg?: string }>('/api/music/downloads', {
    method: 'POST',
    body: JSON.stringify({ action, id }),
  })
}

export function setDownloadQuota(quotaMb: number) {
  return req<{ ok: boolean; items: MusicDownload[]; bytesUsed?: number; quotaMb?: number }>(
    '/api/music/downloads/quota',
    { method: 'POST', body: JSON.stringify({ quotaMb }) },
  )
}

export function deleteDownload(id: string) {
  return req<{ ok: boolean }>(`/api/music/downloads?id=${encodeURIComponent(id)}`, {
    method: 'DELETE',
    body: '{}',
  })
}

export function downloadFileUrl(id: string) {
  return `${apiBase()}/api/music/downloads/file?id=${encodeURIComponent(id)}`
}

export interface MusicRecommend {
  ok: boolean
  basis: string[]
  items: MusicTrack[]
  msg?: string
}

export function fetchMusicRecommend() {
  return req<MusicRecommend>('/api/music/recommend')
}

export interface MusicComment {
  author: string
  avatar?: string
  content: string
  liked?: number
  time?: number
}

export function fetchMusicComments(platform: string, remoteId: string) {
  return req<{ ok: boolean; items: MusicComment[]; msg?: string }>(
    `/api/music/comments?platform=${encodeURIComponent(platform)}&remoteId=${encodeURIComponent(remoteId)}`,
  )
}

export function fetchLxSources() {
  return req<{ ok: boolean; sources: LxSource[]; runtime?: MusicRuntimeInfo }>('/api/music/lx/sources')
}

export function addLxSource(name: string, script: string, sourceUrl = '') {
  return req<{
    ok: boolean
    source?: LxSource[] | unknown
    sources?: LxSource[]
    runtime?: MusicRuntimeInfo
    inspect?: { ok?: boolean; platforms?: string[]; msg?: string; code?: string }
    msg?: string
    code?: string
  }>('/api/music/lx/sources', {
    method: 'POST',
    body: JSON.stringify({ name, script, sourceUrl }),
  })
}

export function fetchLxFromUrl(url: string, name = '') {
  return req<{
    ok: boolean
    sources?: LxSource[]
    inspect?: { ok?: boolean; platforms?: string[]; msg?: string; code?: string }
    runtime?: MusicRuntimeInfo
    msg?: string
    code?: string
  }>('/api/music/lx/fetch', {
    method: 'POST',
    body: JSON.stringify({ url, name, proxies: configProxies() }),
  })
}

export function testLxSource(id: string) {
  return req<{
    ok: boolean
    inspect?: { ok?: boolean; platforms?: string[]; msg?: string; code?: string }
    sources?: LxSource[]
    runtime?: MusicRuntimeInfo
    msg?: string
  }>('/api/music/lx/test', {
    method: 'POST',
    body: JSON.stringify({ id }),
  })
}

export function updateLxSource(action: 'toggle' | 'move' | 'rename', id: string, extra: Record<string, unknown> = {}) {
  return req<{ ok: boolean; sources?: LxSource[]; msg?: string; code?: string }>('/api/music/lx/sources', {
    method: 'POST',
    body: JSON.stringify({ action, id, ...extra }),
  })
}

export function deleteLxSource(id: string) {
  return req<{ ok: boolean }>(`/api/music/lx/sources?id=${encodeURIComponent(id)}`, {
    method: 'DELETE',
    body: '{}',
  })
}

export function onlineSearch(keyword: string) {
  return req<{
    ok: boolean
    items: MusicTrack[]
    counts?: Record<string, number>
    netease?: number
    itunes?: number
    errors?: string[]
    elapsedMs?: number
    msg?: string
    code?: string
  }>('/api/music/online/search', {
    method: 'POST',
    body: JSON.stringify({ keyword }),
  })
}

export interface OnlineChartRef {
  id: string
  name: string
}

export function fetchOnlineCharts(type = 'hot') {
  return req<{
    ok: boolean
    items: MusicTrack[]
    type?: string
    name?: string
    topId?: number
    charts?: OnlineChartRef[]
    msg?: string
    code?: string
  }>(`/api/music/online/charts?type=${encodeURIComponent(type)}`)
}

export async function onlineResolve(track: MusicTrack, lxSourceId = '', quality = '') {
  const savedQuality =
    typeof localStorage !== 'undefined' ? localStorage.getItem('meow.music.quality') || '' : ''
  const r = await req<{
    ok: boolean
    url?: string
    lyric?: string
    coverUrl?: string
    resolvedBy?: string
    sourceName?: string
    format?: string
    platform?: string
    lxSourceId?: string
    lxSourceName?: string
    attempts?: string[]
    msg?: string
    code?: string
  }>('/api/music/online/resolve', {
    method: 'POST',
    body: JSON.stringify({
      id: track.id,
      platform: track.platform,
      remoteId: track.remoteId,
      title: track.title,
      artists: track.artists,
      album: track.album || '',
      previewUrl: track.previewUrl || '',
      extra: track.extra || {},
      quality: quality || (track as { quality?: string }).quality || savedQuality,
      lxSourceId,
    }),
  })
  if (r.ok && r.url && r.url.startsWith('/')) r.url = `${apiBase()}${r.url}`
  return r
}

/** 播放后补全在线曲目封面 / 歌词（不阻塞解析） */
export function fetchOnlineMeta(track: MusicTrack) {
  return req<{ ok?: boolean; coverUrl?: string; lyric?: string; platform?: string }>(
    '/api/music/online/meta',
    {
      method: 'POST',
      body: JSON.stringify({
        platform: track.platform,
        remoteId: track.remoteId,
        extra: track.extra || {},
      }),
    },
  )
}

export interface MusicResolverStatus {
  ok?: boolean
  builtinEnabled?: boolean
  lxEnabled?: boolean
  order?: string[]
  builtinPlatforms?: string[]
  health?: {
    items?: {
      key: string
      ok: number
      fail: number
      consecutiveFailures: number
      avgMs: number
      cooling: boolean
      coolRemainingMs: number
      lastError?: string
    }[]
  }
  msg?: string
}

/** 播放解析源开关 / 顺序（内置源 + 洛雪源分组） */
export function fetchMusicResolvers() {
  return req<MusicResolverStatus>('/api/music/resolvers')
}

export function updateMusicResolvers(patch: {
  builtinEnabled?: boolean
  lxEnabled?: boolean
  order?: string[]
}) {
  return req<MusicResolverStatus>('/api/music/resolvers', {
    method: 'POST',
    body: JSON.stringify(patch),
  })
}

/** 点歌机 Muse 曲库（可选源）状态 / 开关 */
export function fetchMuseStatus() {
  return req<{ ok?: boolean; enabled?: boolean; loaded?: boolean; count?: number; error?: string; name?: string }>(
    '/api/music/muse',
  )
}

export function setMuseEnabled(enabled: boolean) {
  return req<{ ok?: boolean; enabled?: boolean; loaded?: boolean; count?: number; error?: string }>(
    '/api/music/muse',
    { method: 'POST', body: JSON.stringify({ enabled }) },
  )
}

export function fetchMusicDiagnostics() {
  return req<{
    ok: boolean
    trackCount?: number
    sources?: number
    lxSources?: LxSource[]
    runtime?: MusicRuntimeInfo
    dataRoot?: string
    [key: string]: unknown
  }>('/api/music/diagnostics')
}

// ------------------------------------------------------------ 音响插件（输出设备）

export interface SpeakerDevice {
  provider: string
  providerName?: string
  plugin?: boolean
  lanHost?: string
  id: string
  name: string
  host?: string
  location?: string
  controlUrl?: string
  connControlUrl?: string
  renderingControlUrl?: string
  udn?: string
  type?: string
  kind?: string
  deviceId?: string
  hardware?: string
  model?: string
  miotDID?: string
  online?: boolean
  canVolume?: boolean
}

export interface SpeakerProviderInfo {
  id: string
  name: string
  available: boolean
  loggedIn?: boolean
  plugin?: boolean
  description?: string
}

export interface SpeakerConfigState {
  ok: boolean
  base?: string
  port?: number
  ips?: string[]
  configuredIp?: string
  effectiveIp?: string
  audioMode?: 'auto' | 'mp3'
  ffmpegAvailable?: boolean
  msg?: string
}

export interface XiaomiLoginState {
  status: 'idle' | 'waiting' | 'success' | 'error' | 'expired'
  msg?: string
  loginUrl?: string
  startedAt?: number
}

export interface XiaomiSpeakerStatus {
  ok?: boolean
  loggedIn: boolean
  configured?: boolean
  account?: { userIdTail?: string; savedAt?: number }
  login?: XiaomiLoginState
}

export function fetchSpeakerProviders() {
  return req<{ ok: boolean; providers: SpeakerProviderInfo[]; xiaomi: XiaomiSpeakerStatus }>(
    '/api/speaker/providers',
  )
}

export function discoverSpeakers(timeout = 2600) {
  return req<{
    ok: boolean
    devices: SpeakerDevice[]
    errors?: string[]
    xiaomiLoggedIn?: boolean
    elapsedMs?: number
  }>(`/api/speaker/discover?timeout=${encodeURIComponent(String(timeout))}`)
}

export function speakerPlay(device: SpeakerDevice, track: MusicTrack) {
  return req<{
    ok: boolean
    msg?: string
    code?: string
    provider?: string
    mime?: string
    title?: string
  }>('/api/speaker/play', {
    method: 'POST',
    body: JSON.stringify({ device, track }),
  })
}

export function speakerControl(
  device: SpeakerDevice,
  action: 'pause' | 'resume' | 'play' | 'stop' | 'seek' | 'volume' | 'getVolume' | 'status',
  extra: Record<string, unknown> = {},
) {
  return req<{
    ok: boolean
    msg?: string
    code?: string
    state?: string
    position?: number
    duration?: number
    volume?: number
  }>('/api/speaker/control', {
    method: 'POST',
    body: JSON.stringify({ device, action, ...extra }),
  })
}

export function speakerStatus(device: SpeakerDevice) {
  return req<{ ok: boolean; msg?: string; state?: string; position?: number; duration?: number; volume?: number }>(
    '/api/speaker/status',
    {
      method: 'POST',
      body: JSON.stringify({ device }),
    },
  )
}

export function fetchXiaomiStatus() {
  return req<XiaomiSpeakerStatus>('/api/speaker/xiaomi/status')
}

export function startXiaomiQr() {
  return req<{ ok: boolean; login: XiaomiLoginState }>('/api/speaker/xiaomi/qr', {
    method: 'POST',
    body: '{}',
  })
}

export function logoutXiaomi() {
  return req<XiaomiSpeakerStatus>('/api/speaker/xiaomi/logout', {
    method: 'POST',
    body: '{}',
  })
}

export function fetchSpeakerConfig() {
  return req<SpeakerConfigState>('/api/speaker/config')
}

export function setSpeakerConfig(body: { lanIp?: string; audioMode?: 'auto' | 'mp3' }) {
  return req<SpeakerConfigState>('/api/speaker/config', {
    method: 'POST',
    body: JSON.stringify(body),
  })
}

export function fetchXiaomiDevices() {
  return req<{ ok: boolean; needLogin?: boolean; msg?: string; devices?: SpeakerDevice[] }>(
    '/api/speaker/xiaomi/devices',
  )
}

// ------------------------------------------------------------ 小爱语音指令

export interface SpeakerVoiceCommandInfo {
  id?: number
  type?: string
  query?: string
  rawQuery?: string
  result?: string
  ok?: boolean
  at?: number
  ackedAt?: number
  device?: { name?: string; provider?: string }
}

export interface SpeakerVoiceHistoryEntry {
  kind?: 'command' | 'reply' | string
  at?: number
  conversationTime?: number
  eventId?: number
  device?: string
  raw?: string
  type?: string
  query?: string
  status?: 'pending' | 'ok' | 'fail' | 'ignored' | 'expired' | string
  result?: string
  xiaomiReply?: string
  text?: string
  ok?: boolean
  error?: string
  updatedAt?: number
}

export interface SpeakerVoiceStatus {
  ok?: boolean
  enabled: boolean
  running: boolean
  loggedIn: boolean
  frontendActive: boolean
  pendingEvents: number
  lastPollAt?: number
  lastError?: string
  deviceCount?: number
  pollIntervalMs?: number
  lastCommand?: SpeakerVoiceCommandInfo | null
  history?: SpeakerVoiceHistoryEntry[]
}

export interface SpeakerVoiceEvent {
  id: number
  type: 'play' | 'next' | 'prev' | 'stop' | 'status' | 'pause' | 'resume'
  query?: string
  localOnly?: boolean
  artistOnly?: boolean
  rawQuery?: string
  at?: number
  device: SpeakerDevice
  front?: {
    outputProvider?: string
    outputDeviceId?: string
    outputName?: string
    hasTrack?: boolean
    playing?: boolean
    title?: string
    artist?: string
    queueLen?: number
    positionMs?: number
  }
}

export function fetchSpeakerVoiceStatus() {
  return req<SpeakerVoiceStatus>('/api/speaker/voice/status')
}

export function setSpeakerVoiceEnabled(enabled: boolean) {
  return req<SpeakerVoiceStatus>('/api/speaker/voice/config', {
    method: 'POST',
    body: JSON.stringify({ enabled }),
  })
}

export function reportSpeakerVoiceState(body: Record<string, unknown>) {
  return req<{ ok: boolean }>('/api/speaker/voice/state', {
    method: 'POST',
    body: JSON.stringify(body),
  })
}

export function fetchSpeakerVoiceEvents() {
  return req<{ ok: boolean; events: SpeakerVoiceEvent[]; now?: number }>('/api/speaker/voice/events')
}

export function ackSpeakerVoiceEvent(id: number, ok: boolean, result: string) {
  return req<{ ok: boolean }>('/api/speaker/voice/ack', {
    method: 'POST',
    body: JSON.stringify({ id, ok, result }),
  })
}

export function speakOnXiaomi(device: SpeakerDevice, text: string) {
  return req<{ ok: boolean; msg?: string; waitedMs?: number }>('/api/speaker/voice/speak', {
    method: 'POST',
    body: JSON.stringify({ device, text }),
  })
}

export function clearSpeakerVoiceHistory() {
  return req<SpeakerVoiceStatus>('/api/speaker/voice/history/clear', {
    method: 'POST',
    body: JSON.stringify({}),
  })
}
