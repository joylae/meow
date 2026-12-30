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

/**
 * 生成手机遥控页完整地址。
 * 默认用当前页面 origin（hash 路由），TV 本机模式传 native remoteBase（LAN 桥）。
 */
export function buildRemoteUrl(room: KtvRoom, remoteBase = ''): string {
  const path = room.remotePath || `/ktv/remote?room=${room.id}&pair=${room.pairToken || ''}`
  const base = (remoteBase || (typeof location !== 'undefined' ? location.origin : '')).replace(/\/$/, '')
  return `${base}${path}`
}