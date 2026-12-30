import { apiBase } from './index'

export interface KtvOnlineTrack {
  platform: string
  remoteId: string
  title?: string
  artists?: string[]
  album?: string
  coverUrl?: string
  previewUrl?: string
  mediaKind?: string
  sourceLabel?: string
  extra?: Record<string, unknown>
}

export interface KtvQueueEntry {
  id: string
  trackId: string
  title: string
  artists: string[]
  mediaKind?: string
  singer?: string
  priority?: string
  state?: string
  addedAt?: number
  online?: KtvOnlineTrack
  ktv?: {
    mediaKind?: string
    vocalMode?: string
    originalId?: string
    accompanimentId?: string
    originalTitle?: string
  }
}

export interface KtvSongItem {
  id?: string
  title?: string
  artists?: string[]
  mediaKind?: string
  sourceName?: string
  coverUrl?: string
  durationMs?: number
  ktv?: {
    mediaKind?: string
    vocalMode?: string
    accompanimentId?: string
  }
  platform?: string
  remoteId?: string
  album?: string
  previewUrl?: string
  sourceLabel?: string
  extra?: Record<string, unknown>
}

export interface KtvSearchResult {
  ok: boolean
  localItems?: KtvSongItem[]
  items?: KtvSongItem[]
  online?: KtvSongItem[]
  videos?: KtvSongItem[]
  total?: number
  q?: string
  counts?: { local?: number; online?: number; videos?: number }
}

export interface KtvChartResult {
  ok: boolean
  name?: string
  charts?: { id: string; name: string }[]
  items?: KtvSongItem[]
  msg?: string
}

export interface KtvPlayback {
  state: 'idle' | 'playing' | 'paused' | 'ended'
  positionMs: number
  durationMs: number
  anchorAt: number
  vocalMode: 'original' | 'accompaniment'
  volume: number
  seekNonce: number
}

export interface KtvDanmaku {
  id: string
  seq: number
  at: number
  text: string
  color: string
  style: 'scroll' | 'top' | 'bottom'
  size?: 'normal' | 'large'
  sender?: string
}

export interface KtvRoom {
  id: string
  name: string
  code: string
  revision: number
  status: string
  hostDeviceId?: string
  queue: KtvQueueEntry[]
  current: KtvQueueEntry | null
  playback: KtvPlayback
  maxQueue: number
  createdAt?: number
  expiresAt?: number
  serverNow?: number
  pairToken?: string
  remotePath?: string
  notes?: { at: number; text: string }[]
  danmaku?: KtvDanmaku[]
  danmakuSeq?: number
}

function authHeaders(): Record<string, string> {
  const h: Record<string, string> = { 'Content-Type': 'application/json' }
  const token =
    typeof localStorage !== 'undefined' ? localStorage.getItem('meow.authToken') || '' : ''
  if (token) h['X-Meow-Token'] = token
  return h
}

async function req<T>(path: string, init?: RequestInit, ktvToken = ''): Promise<T> {
  const headers: Record<string, string> = {
    ...authHeaders(),
    ...((init?.headers || {}) as Record<string, string>),
  }
  if (ktvToken) headers['X-Ktv-Token'] = ktvToken
  const r = await fetch(`${apiBase()}${path}`, { ...init, headers })
  let data: unknown = null
  try {
    data = await r.json()
  } catch {
    data = null
  }
  if (!r.ok && !(data && typeof data === 'object' && 'ok' in data)) {
    throw new Error(`HTTP ${r.status}`)
  }
  const out = data as T & { ok?: boolean; msg?: string; code?: string }
  if (out && out.ok === false) throw new Error(out.msg || out.code || 'KTV 请求失败')
  return out as T
}

export function createKtvRoom(name = 'Meow KTV 房间', hostDeviceId = '') {
  return req<{ ok: boolean; room: KtvRoom; playerToken: string }>('/api/ktv/rooms', {
    method: 'POST',
    body: JSON.stringify({ name, hostDeviceId }),
  })
}

export function getKtvRoom(id: string, token: string) {
  return req<{ ok: boolean; room: KtvRoom; role?: string; controllerName?: string }>(
    `/api/ktv/rooms/${encodeURIComponent(id)}`,
    undefined,
    token,
  )
}

export function pairKtvRoom(id: string, pair: string, code: string, name = '') {
  return req<{ ok: boolean; room: KtvRoom; token: string; role: string; name: string }>(
    `/api/ktv/rooms/${encodeURIComponent(id)}/pair`,
    {
      method: 'POST',
      body: JSON.stringify({ pair, code, name }),
    },
  )
}

let cmdSeq = 0
function nextCmdId(): string {
  cmdSeq += 1
  return `cmd-${Date.now()}-${cmdSeq}-${Math.random().toString(36).slice(2, 7)}`
}

export function ktvCommand(id: string, token: string, type: string, payload: Record<string, unknown> = {}) {
  return req<{ ok: boolean; room: KtvRoom; changed?: boolean; duplicate?: boolean }>(
    `/api/ktv/rooms/${encodeURIComponent(id)}/command`,
    {
      method: 'POST',
      body: JSON.stringify({ cmdId: nextCmdId(), type, payload }),
    },
    token,
  )
}

export function closeKtvRoom(id: string, token: string) {
  return req<{ ok: boolean }>(
    `/api/ktv/rooms/${encodeURIComponent(id)}`,
    { method: 'DELETE' },
    token,
  )
}

/** 应用内点歌台：本地曲库 + 在线音乐 + B 站 KTV 视频检索 */
export function searchKtvSongs(q: string, opts: { scope?: 'all' | 'local' | 'music'; page?: number; pageSize?: number } = {}) {
  const scope = opts.scope || 'all'
  const page = opts.page || 1
  const pageSize = opts.pageSize || 40
  const params = new URLSearchParams({ q, scope, page: String(page), pageSize: String(pageSize) })
  return req<KtvSearchResult>(`/api/ktv/songs?${params.toString()}`)
}

/** 应用内点歌台：热门榜单与榜单 tab 列表 */
export function fetchKtvCharts(type = 'hot') {
  return req<KtvChartResult>(`/api/ktv/charts?type=${encodeURIComponent(type)}`)
}

export interface KtvLibraryItem {
  key?: string
  trackId?: string
  title?: string
  artists?: string[]
  mediaKind?: string
  online?: KtvOnlineTrack
  at?: number
  singer?: string
  entryId?: string
}

export interface KtvLibraryData {
  ok?: boolean
  favorites?: KtvLibraryItem[]
  history?: KtvLibraryItem[]
  comments?: { text: string; color?: string; style?: string; size?: string; sender?: string; at?: number; trackTitle?: string }[]
}

export function fetchKtvLibrary() {
  return req<KtvLibraryData>('/api/ktv/library')
}

export function toggleKtvFavorite(item: {
  trackId?: string
  title: string
  artists?: string[]
  mediaKind?: string
  online?: KtvOnlineTrack
}) {
  return req<{ ok: boolean; favorited?: boolean; key?: string; favorites?: KtvLibraryItem[]; msg?: string }>(
    '/api/ktv/favorites',
    { method: 'POST', body: JSON.stringify(item) },
  )
}

/** 应用内点歌台：KTV 视频 / MV 优先列表（B 站视频 + 可选点歌机 Muse，q 留空给默认热榜） */
export function fetchKtvVideos(q = '', lang = '', source: '' | 'bili' | 'muse' = '') {
  const params = new URLSearchParams()
  if (q) params.set('q', q)
  if (lang) params.set('lang', lang)
  if (source) params.set('source', source)
  const qs = params.toString()
  return req<{ ok?: boolean; items?: KtvSongItem[]; q?: string; msg?: string }>(
    `/api/ktv/videos${qs ? `?${qs}` : ''}`,
  )
}

/**
 * 生成手机遥控页完整地址。
 * 默认用当前页面 origin（hash 路由），TV 本机模式传 native remoteBase（LAN 桥）。
 */
export function buildRemoteUrl(room: KtvRoom, remoteBase = ''): string {
  const path = room.remotePath || `/ktv/remote?room=${room.id}&pair=${room.pairToken || ''}`
  const base = (remoteBase || (typeof location !== 'undefined' ? location.origin : '')).replace(/\/$/, '')
  return `${base}${path}`
}