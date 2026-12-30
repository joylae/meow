import { describe, it, expect } from 'vitest'
import { classifyNetLogLevel, dropServerEchoes } from '../src/api/logs'
import { filterLogs, type LogEntry } from '../src/ai/tools'

/**
 * 日志审计收口（2026-12-30）：
 * - 客户端网络级别要区分主动取消 / 5xx / 能力探测；
 * - filterLogs 的 minutes 窗口按合并后的 lastAt 判断，而不是首次 at。
 */
describe('classifyNetLogLevel', () => {
  it('2xx 保持 info', () => {
    expect(classifyNetLogLevel({ ok: true, status: 200, url: '/api/search' })).toBe('info')
  })

  it('5xx 升级为 error，4xx 仍 warn', () => {
    expect(classifyNetLogLevel({ ok: false, status: 500, url: '/api/search' })).toBe('error')
    expect(classifyNetLogLevel({ ok: false, status: 502, url: '/api/search' })).toBe('error')
    expect(classifyNetLogLevel({ ok: false, status: 404, url: '/api/search' })).toBe('warn')
    expect(classifyNetLogLevel({ ok: false, status: 403, url: '/api/search' })).toBe('warn')
  })

  it('主动取消记 info，不冒充网络故障', () => {
    expect(classifyNetLogLevel({ ok: false, status: null, url: '/api/x', error: 'aborted' })).toBe('info')
    expect(classifyNetLogLevel({ ok: false, status: null, url: '/api/x', error: 'AbortError: signal is aborted' })).toBe('info')
    expect(classifyNetLogLevel({ ok: false, status: null, url: '/api/x', error: 'network error or aborted' })).toBe('warn')
    expect(classifyNetLogLevel({ ok: false, status: null, url: '/api/x', error: 'Failed to fetch' })).toBe('warn')
  })

  it('预览层 prefetch 4xx 与壳信息 404 不刷 warn', () => {
    expect(classifyNetLogLevel({ ok: false, status: 403, url: '/api/proxy/prefetch?url=x' })).toBe('info')
    expect(classifyNetLogLevel({ ok: false, status: 404, url: '/api/_shell/info' })).toBe('info')
  })
})

describe('dropServerEchoes', () => {
  const item = (at: number, level: string, text: string, tag = 'play') => ({ at, level, tag, text })

  it('同 tag/级别/正文且时间接近的服务端回显会去掉', () => {
    const server = [item(10_000, 'error', '[PLAY_FAILED] 播放失败')]
    const client = [item(9_000, 'error', '[PLAY_FAILED] 播放失败')]
    expect(dropServerEchoes(server, client)).toHaveLength(0)
  })

  it('级别、正文、标签不同或时间相差超过窗口则保留', () => {
    const server = [
      item(10_000, 'warn', '[PLAY_FAILED] 播放失败'),
      item(10_000, 'error', '另一条后端错误'),
      item(80_000, 'error', '[PLAY_FAILED] 播放失败'),
    ]
    const client = [item(9_000, 'error', '[PLAY_FAILED] 播放失败')]
    expect(dropServerEchoes(server, client)).toHaveLength(3)
  })

  it('没有客户端事件时不改动服务端日志', () => {
    const server = [item(10_000, 'error', 'x')]
    expect(dropServerEchoes(server, [])).toEqual(server)
  })
})

describe('filterLogs minutes 窗口按 lastAt 判断', () => {
  const NOW = new Date('2026-12-30T12:00:00Z').getTime()
  const entry = (at: number, lastAt?: number): LogEntry => ({
    at,
    lastAt,
    level: 'warn',
    tag: 'req',
    text: 'merged',
  })

  it('首次出现在 30 分钟前、最近 1 分钟仍在刷新的合并日志不会过期', () => {
    const r = filterLogs([entry(NOW - 30 * 60_000, NOW - 60_000)], { minutes: 5 }, NOW)
    expect(r.matched).toBe(1)
  })

  it('没有 lastAt 时仍按 at 过滤（旧后端兼容）', () => {
    expect(filterLogs([entry(NOW - 30 * 60_000)], { minutes: 5 }, NOW).matched).toBe(0)
  })
})