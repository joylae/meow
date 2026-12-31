import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent } from 'vue'
import { controlMedia, screenState, useRemoteControls } from '@/stores/webRemote'
import { musicPlayer, removeQueueItem, togglePlay } from '@/stores/musicPlayer'
import { relay } from '@/api/remote'
import RemoteView from '@/views/RemoteView.vue'

vi.mock('@/stores/musicPlayer', () => ({
  musicPlayer: { queue: [], index: 0, current: null }, removeQueueItem: vi.fn(), togglePlay: vi.fn(),
}))

afterEach(() => {
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
  musicPlayer.queue = []
  musicPlayer.current = null
})

describe('网页手机遥控', () => {
  it('底栏打开时等待在线 TV，自动连接唯一大屏，服务重启后可重新发现', async () => {
    vi.useFakeTimers()
    const responses = [
      { screens: [] },
      { screens: [{ id: 'tv1', title: '电影' }], target: 'tv1', state: { title: '电影' } },
      { screens: [] },
      { screens: [{ id: 'tv2' }], target: 'tv2', state: { title: '重连' } },
    ]
    const send = vi.fn()
    vi.stubGlobal('fetch', vi.fn(async (url: string, init: RequestInit) => {
      if (url.endsWith('/send')) send(JSON.parse(String(init.body)))
      else expect(url).toBe('/api/remote/screens')
      return { ok: true, json: async () => ({ ok: true, ...(url.endsWith('/screens') ? responses.shift() : {}) }) }
    }))
    const initial = location.href
    history.replaceState(null, '', '/#/remote')
    const view = mount(RemoteView, { props: { embedded: true } })
    try {
      await flushPromises()
      expect(view.text()).toContain('等待 TV')
      expect(view.text()).not.toContain('扫码')
      expect(view.get('fieldset').attributes('disabled')).toBeDefined()
      await vi.advanceTimersToNextTimerAsync()
      expect(view.text()).toContain('电影')
      await view.get('.ok').trigger('click')
      await flushPromises()
      expect(send).toHaveBeenCalledWith(expect.objectContaining({ token: 'tv1', key: 'enter' }))
      expect(view.find('.leave').exists()).toBe(false)
      await vi.advanceTimersToNextTimerAsync()
      expect(view.get('fieldset').attributes('disabled')).toBeDefined()
      await vi.advanceTimersToNextTimerAsync()
      expect(view.text()).toContain('重连')
      expect(location.hash).toBe('#/remote')
    } finally {
      view.unmount()
      history.replaceState(null, '', initial)
      vi.useRealTimers()
    }
  })

  it('多台 TV 时先选择，切换大屏后按键只发给当前选择', async () => {
    const screens = [{ id: 'tv-a', title: '客厅' }, { id: 'tv-b', title: '书房' }]
    const sent: string[] = []
    vi.stubGlobal('fetch', vi.fn(async (url: string, init: RequestInit) => {
      const { token } = JSON.parse(String(init.body))
      if (url.endsWith('/send')) sent.push(token)
      return { ok: true, json: async () => ({ ok: true, screens, target: token, state: screens.find(s => s.id === token) }) }
    }))
    const view = mount(RemoteView)
    try {
      await flushPromises()
      expect(view.get('fieldset').attributes('disabled')).toBeDefined()
      for (const id of ['tv-b', 'tv-a']) {
        await view.get('select').setValue(id)
        await flushPromises()
        await view.get('.ok').trigger('click')
        await flushPromises()
      }
      expect(sent).toEqual(['tv-b', 'tv-a'])
    } finally {
      view.unmount()
    }
  })

  it('手机只发送配对凭据，地址和请求头都不携带写操作令牌', async () => {
    const fetch = vi.fn().mockResolvedValue({ ok: true, json: async () => ({ ok: true }) })
    vi.stubGlobal('fetch', fetch)
    await relay('send', 'phone', { key: 'search', value: '测试' })
    expect(fetch).toHaveBeenCalledWith('/api/remote/send', expect.objectContaining({
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ token: 'phone', key: 'search', value: '测试' }),
    }))
  })

  it('扫码后清除配对码，刷新复用手机凭据，只有解除成功才清除本地配对', async () => {
    const response = (value: object) => ({ ok: true, json: async () => value })
    const online = response({ ok: true, online: true, state: { title: '测试', kind: 'music', seekable: false } })
    const fetch = vi.fn()
      .mockResolvedValueOnce(response({ ok: true, token: 'phone' }))
      .mockResolvedValueOnce(online)
      .mockResolvedValueOnce(online)
      .mockRejectedValueOnce(new Error('offline'))
      .mockResolvedValueOnce(response({ ok: true }))
    vi.stubGlobal('fetch', fetch)
    const initial = location.href
    history.replaceState(null, '', '/remote.html#invite')
    let view = mount(RemoteView)
    try {
      await flushPromises()
      expect(location.hash).toBe('')
      expect(localStorage.getItem('meow.remote.phone')).toBe('phone')
      expect(view.get('[aria-label="快进 10 秒"]').attributes('disabled')).toBeDefined()
      view.unmount()
      view = mount(RemoteView)
      await flushPromises()
      expect(fetch.mock.calls.map(([path]) => path)).toEqual(['/api/remote/pair', '/api/remote/status', '/api/remote/status'])
      await view.get('.leave').trigger('click')
      await flushPromises()
      expect(view.text()).toContain('解除配对失败')
      expect(localStorage.getItem('meow.remote.phone')).toBe('phone')
      await view.get('.leave').trigger('click')
      await flushPromises()
      expect(localStorage.getItem('meow.remote.phone')).toBeNull()
      expect(view.text()).toContain('已断开')
    } finally {
      view.unmount()
      history.replaceState(null, '', initial)
      localStorage.removeItem('meow.remote.phone')
    }
  })

  it('手机能在大屏打开 AI 并发送问题，影视关键词不会带到提问框', async () => {
    const sent: { key: string; value: string }[] = []
    vi.stubGlobal('fetch', vi.fn(async (url: string, init: RequestInit) => {
      if (url.endsWith('/send')) sent.push(JSON.parse(String(init.body)))
      return { ok: true, json: async () => ({ ok: true, online: true, state: { title: '猫窝' } }) }
    }))
    localStorage.setItem('meow.remote.phone', 'phone')
    const view = mount(RemoteView)
    try {
      await flushPromises()
      expect(view.get('form').text()).not.toContain('音乐')
      await view.get('input').setValue('上一部电影')
      await view.get('form button:nth-child(2)').trigger('click')
      await flushPromises()
      expect(sent).toEqual([expect.objectContaining({ key: 'ai', value: '' })])
      expect(view.get('input').element.value).toBe('')
      expect(view.get('.submit').attributes('disabled')).toBeDefined()
      await view.get('input').setValue('  有几个站点？ ')
      await view.get('form').trigger('submit')
      await flushPromises()
      expect(sent[1]).toMatchObject({ key: 'ai', value: '有几个站点？' })
      expect(view.text()).toContain('回答显示在大屏上')
    } finally {
      view.unmount()
      localStorage.removeItem('meow.remote.phone')
    }
  })

  it('结果重排不会选错影片，手机收不到播放地址', () => {
    const pick = vi.fn()
    const items = [{ key: 'private-url', label: '第一集', pick }]
    const view = mount(defineComponent({
      setup() {
        useRemoteControls({ choices: () => ({ list: '选集', items }) })
        return () => null
      },
    }))
    const first = screenState()
    expect(JSON.stringify(first)).not.toContain('private-url')
    const id = first.choices![0].id
    controlMedia('pick', id)
    expect(pick).toHaveBeenCalledTimes(1)
    items[0].key = 'another-url'
    controlMedia('pick', id)
    expect(pick).toHaveBeenCalledTimes(1)
    view.unmount()
    expect(screenState().choices).toBeUndefined()
  })

  it('视频接管媒体键，离开后恢复音乐控制和队列操作', () => {
    musicPlayer.current = { id: '1', title: '晴天', artists: ['周杰伦'] }
    musicPlayer.queue = [musicPlayer.current]
    const received = vi.fn()
    window.addEventListener('meow-remote-media', received, { once: true })
    const view = mount(defineComponent({
      setup() {
        useRemoteControls({ media: () => ({ kind: 'video', title: '电影' }) })
        return () => null
      },
    }))
    controlMedia('play_pause', '')
    expect(received).toHaveBeenCalledTimes(1)
    expect(togglePlay).not.toHaveBeenCalled()
    view.unmount()
    controlMedia('play_pause', '')
    expect(togglePlay).toHaveBeenCalledOnce()
    controlMedia('remove', screenState().choices![0].id)
    expect(removeQueueItem).toHaveBeenCalledWith(0)
  })
})
