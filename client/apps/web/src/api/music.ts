import { apiBase, configProxies } from './index'

export interface MusicTrack {
  id: string
  title: string
  artists: string[]
  album?: string
  sourceId?: string
  sourceName?: string
  relPath?: string
  ext?: string
  size?: number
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
}

export interface MusicPlaylist {
  id: string
  name: string
  trackIds: string[]
  createdAt?: number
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
  title: string
  artist?: string
  status: string
  received?: number
  total?: number
  error?: string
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
  page?: number
  pageSize?: number
} = {}) {
  const qs = new URLSearchParams()
  if (params.q) qs.set('q', params.q)
  if (params.source) qs.set('source', params.source)
  if (params.kind) qs.set('kind', params.kind)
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

export function addToPlaylist(id: string, trackId: string) {
  return req<{ ok: boolean; playlist?: MusicPlaylist }>('/api/music/playlists', {
    method: 'POST',
    body: JSON.stringify({ action: 'add', id, trackId }),
  })
}

export function removeFromPlaylist(id: string, trackId: string) {
  return req<{ ok: boolean; playlist?: MusicPlaylist }>('/api/music/playlists', {
    method: 'POST',
    body: JSON.stringify({ action: 'remove', id, trackId }),
  })
}

export function fetchDownloads() {
  return req<{ ok: boolean; items: MusicDownload[] }>('/api/music/downloads')
}

export function startDownload(body: { url: string; title: string; artist?: string; ext?: string }) {
  return req<{ ok: boolean; item?: MusicDownload; msg?: string }>('/api/music/downloads', {
    method: 'POST',
    body: JSON.stringify(body),
  })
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

export function onlineResolve(track: MusicTrack, lxSourceId = '', quality = '') {
  return req<{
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
      platform: track.platform,
      remoteId: track.remoteId,
      title: track.title,
      artists: track.artists,
      album: track.album || '',
      previewUrl: track.previewUrl || '',
      extra: track.extra || {},
      quality: quality || (track as { quality?: string }).quality || '',
      lxSourceId,
    }),
  })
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