import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { probeModel } from '../src/ai/llm'
import { __resetPrefsCache } from '../src/stores/prefs'

const HERE = dirname(fileURLToPath(import.meta.url))
const REPO = join(HERE, '..', '..', '..', '..')

function setPrefs() {
  localStorage.setItem(
    'meow.prefs',
    JSON.stringify({
      llmEnabled: true,
      llmBaseUrl: 'http://127.0.0.1:18765/v1',
      llmApiKey: '',
      llmModel: 'fake-404',
      llmTimeoutMs: 8000,
    }),
  )
  __resetPrefsCache()
}

function mockResponse(status: number, body: unknown, headers: Record<string, string> = {}) {
  const lower = Object.fromEntries(Object.entries(headers).map(([k, v]) => [k.toLowerCase(), v]))
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: { get: (name: string) => lower[name.toLowerCase()] ?? null },
    json: async () => body,
  }
}

describe('模型中继 404 与上游错误文案', () => {
  beforeEach(() => {
    localStorage.clear()
    __resetPrefsCache()
    setPrefs()
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('旧后端没有 /api/llm/relay 时保留缺失接口提示', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => mockResponse(404, { code: -1, msg: 'not found' })),
    )
    const r = await probeModel()
    expect(r.ok).toBe(false)
    expect(r.error).toContain('后端没有 /api/llm/relay')
  })

  it('中继已标注的上游 404 不再误报后端缺接口', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        mockResponse(
          404,
          { error: { message: 'model not found: fake-404', type: 'invalid_request_error' } },
          { 'X-Meow-Relay': '1' },
        ),
      ),
    )
    const r = await probeModel()
    expect(r.ok).toBe(false)
    expect(r.error).toContain('模型接口返回 404')
    expect(r.error).toContain('model not found: fake-404')
    expect(r.error).not.toContain('/api/llm/relay')
  })

  it('旧后端没带标记时，也能凭错误体区分上游 404', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        mockResponse(404, { error: { message: 'model not found: fake-404' } }),
      ),
    )
    const r = await probeModel()
    expect(r.ok).toBe(false)
    expect(r.error).toContain('模型接口返回 404')
    expect(r.error).not.toContain('后端没有 /api/llm/relay')
  })

  it('OpenAI 风格嵌套 error.message 不会显示成 [object Object]', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        mockResponse(401, { error: { message: 'invalid api key', type: 'authentication_error' } }),
      ),
    )
    const r = await probeModel()
    expect(r.ok).toBe(false)
    expect(r.error).toBe('密钥无效或无权访问（invalid api key）')
  })

  it('中继被关闭时仍按 relay disabled 文案提示重新开关', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => mockResponse(403, { ok: false, error: 'llmRelay disabled' })),
    )
    const r = await probeModel()
    expect(r.ok).toBe(false)
    expect(r.error).toContain('后端拒绝了模型转发')
  })

  it('Java 中继给响应打标记并在 CORS 里暴露该头', () => {
    const relaySrc = readFileSync(
      join(REPO, 'server/host/src/shared/routes/LlmRelay.java'),
      'utf8',
    )
    expect(relaySrc).toContain('X-Meow-Relay')
    const apiSrc = readFileSync(join(REPO, 'server/host/src/shared/ApiServer.java'), 'utf8')
    expect(apiSrc).toMatch(/Access-Control-Expose-Headers[\s\S]{0,500}X-Meow-Relay/)
  })
})