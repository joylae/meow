import { beforeEach, describe, expect, it, vi } from 'vitest'
import { orchestrate } from '../src/ai/orchestrate'
import { chatWithTools } from '../src/ai/llm'
import { meowSources, meowState } from '../src/ai/tools'

vi.mock('../src/ai/llm', () => ({ chatWithTools: vi.fn() }))
vi.mock('../src/ai/tools', () => ({ meowState: vi.fn(), meowSources: vi.fn() }))

const state = { function: { name: 'meow_state', arguments: '{}' } }
const sources = { function: { name: 'meow_sources', arguments: '{}' } }
const answer = '已配置 15 个站点。'
const model = vi.mocked(chatWithTools)

beforeEach(() => {
  vi.resetAllMocks()
  vi.mocked(meowState).mockResolvedValue({
    ok: true,
    data: {
      version: '1.8.1', sites: 15, ext: 0, capabilities: [],
      degraded: [], disabled: [], logs: [], route: '/',
    },
  })
  vi.mocked(meowSources).mockResolvedValue({ ok: true })
})

describe('AI 状态查询', () => {
  it('首次查询后不再提供状态工具，模型仍重复时用已有结果直接回答', async () => {
    model.mockImplementation(async (_, tools) => tools.length
      ? { text: '', toolCalls: [state] }
      : { text: answer, toolCalls: [] })
    const result = await orchestrate('有几个站点？')
    expect(result.error).toBeUndefined()
    expect(result.answer).toBe(answer)
    expect(result.stopReason).toBe('done')
    expect(meowState).toHaveBeenCalledTimes(1)
    expect(model).toHaveBeenCalledTimes(3)
    const rounds = model.mock.calls.map(([, tools]) => JSON.stringify(tools))
    expect(rounds[0]).toContain('"name":"meow_state"')
    expect(rounds[1]).not.toContain('"name":"meow_state"')
    expect(rounds[1]).toContain('"name":"meow_sources"')
    expect(rounds[2]).toBe('[]')
    expect(model.mock.calls[2][0].some(m => m.content.includes('源数') && m.content.includes('15'))).toBe(true)
  })

  it('同批调用只跳过重复状态，保留后续工具，新问题重新取状态', async () => {
    for (let i = 0; i < 2; i++) {
      model.mockResolvedValueOnce({ text: '', toolCalls: [state, state, sources] })
        .mockResolvedValueOnce({ text: answer, toolCalls: [] })
      const result = await orchestrate('查看源状态')
      expect(result.calls.map(c => c.tool)).toEqual(['meow_state', 'meow_sources'])
      expect(result.answer).toBe(answer)
    }
    expect(meowState).toHaveBeenCalledTimes(2)
  })

  it('其他工具的重复调用仍会被阻止', async () => {
    model.mockResolvedValue({ text: '', toolCalls: [sources] })
    expect((await orchestrate('查看源列表')).stopReason).toBe('loop')
    expect(meowSources).toHaveBeenCalledTimes(1)
  })
})
