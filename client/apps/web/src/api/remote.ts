export interface RemoteState {
  title: string
  kind?: 'music' | 'video' | 'live'
  playing?: boolean
  aiBusy?: boolean
  seekable?: boolean
  position?: number
  duration?: number
  volume?: number
  list?: string
  choices?: { id: string; label: string; removable?: boolean }[]
}

export interface Command {
  id: number
  key: string
  value: string
}

export interface RemoteScreen {
  id: string
  title: string
}

export function tvLabel(id: string) {
  return 'TV · ' + id.slice(0, 4).toUpperCase()
}

interface Reply {
  ok: boolean
  code?: string
  token?: string
  paired?: boolean
  online?: boolean
  commands?: Command[]
  state?: RemoteState
  id?: string
  screens?: RemoteScreen[]
  target?: string
}

export async function relay(op: 'register' | 'screens' | 'pair' | 'poll' | 'status' | 'send' | 'close', token: string, data = {}): Promise<Reply> {
  const abort = new AbortController()
  const timer = setTimeout(() => abort.abort(), 4500)
  try {
    const res = await fetch('/api/remote/' + op, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ token, ...data }),
      signal: abort.signal,
    })
    if (!res.ok) throw new Error('遥控服务暂时无法连接')
    return await res.json()
  } finally {
    clearTimeout(timer)
  }
}
