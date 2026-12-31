import { flushPromises, shallowMount } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { afterEach, describe, expect, it, vi } from 'vitest'
import SettingsView from '@/views/SettingsView.vue'
import { useAppStore } from '@/stores/app'

vi.mock('vue-router', () => ({
  useRoute: () => ({ query: {} }),
  useRouter: () => ({}),
}))

const api = 'http://danmu.test:9321'

function openSettings(policy: { danmakuApi: string }, pending?: Promise<void>) {
  vi.stubGlobal('__APP_VERSION__', '1.0.0')
  const pinia = createPinia()
  useAppStore(pinia).loading = true
  vi.stubGlobal('fetch', async (url: string, options?: RequestInit) => {
    if (url !== '/api/policy') return new Response('{}', { status: 404 })
    if (options?.method === 'POST') Object.assign(policy, JSON.parse(String(options.body)))
    const data = { danmakuOrder: ['aggregator', 'iqiyi', 'tencent'], ...policy }
    await pending
    return Response.json(data)
  })
  const view = shallowMount(SettingsView, { global: { plugins: [pinia] } })
  const input = view.get<HTMLInputElement>('input[placeholder*="弹幕聚合"]')
  const button = (text: string) => view.findAll('button').find(b => b.text() === text)!
  return { view, input, button }
}

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('弹幕来源设置', () => {
  it('读取完成前不能编辑，填入或主动清空地址后可以切换优先级并保存', async () => {
    const policy = { danmakuApi: '' }
    let loaded!: () => void
    const pending = new Promise<void>(resolve => { loaded = resolve })
    const { view, input, button } = openSettings(policy, pending)
    try {
      expect(input.element.matches(':disabled')).toBe(true)
      expect(button('保存来源设置').element.matches(':disabled')).toBe(true)
      loaded()
      await flushPromises()
      expect(input.element.matches(':disabled')).toBe(false)
      await input.setValue(api)
      await button('内置直连优先').trigger('click')
      expect(input.element.value).toBe(api)
      await button('保存来源设置').trigger('click')
      await flushPromises()
      expect(policy.danmakuApi).toBe(api)
      await input.setValue('')
      await button('弹幕 API 优先').trigger('click')
      await button('保存来源设置').trigger('click')
      await flushPromises()
      expect(policy.danmakuApi).toBe('')
    } finally { view.unmount() }
  })

  it('旧页面只改优先级时保留另一页刚保存的地址', async () => {
    const policy = { danmakuApi: '' }
    const { view, input, button } = openSettings(policy)
    try {
      await flushPromises()
      expect(button('弹幕 API 优先').attributes('aria-pressed')).toBe('true')
      policy.danmakuApi = api
      await button('内置直连优先').trigger('click')
      await button('保存来源设置').trigger('click')
      await flushPromises()
      expect(policy).toMatchObject({ danmakuApi: api, danmakuOrder: ['iqiyi', 'tencent', 'aggregator'] })
      expect(input.element.value).toBe(api)
    } finally { view.unmount() }
  })
})
