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
