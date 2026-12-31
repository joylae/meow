/**
 * D-5：双击语义按**事件来源**，不按设备。
 *
 * 场景：触摸屏 PC 的 `isTouch` 恒为 true（`pointer: coarse` 或 `ontouchstart`），
 * 但用户插着鼠标时双击应当全屏（PC 语义），不是左右分区快进。
 * 这里用真实 DOM 事件验证最近一次 pointerdown 的 pointerType 分流：
 *   · pointerdown(mouse) + dblclick → 全屏
 *   · pointerdown(touch) + dblclick(中区) → 暂停/播放
 */
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

// 必须在 import VideoPlayer 之前把环境摆成"触屏设备"：
// isTouch 是模块级 ref，导入时就定型。jsdom 的 matchMedia 是空壳。
vi.hoisted(() => {
  const anyWindow = window as unknown as Record<string, unknown>
  anyWindow.matchMedia = (q: string) => ({
    matches: q.includes('pointer: coarse'),
    media: q,
    onchange: null,
    addListener: () => {},
    removeListener: () => {},
    addEventListener: () => {},
    removeEventListener: () => {},
    dispatchEvent: () => false,
  })
  Object.defineProperty(window, 'ontouchstart', { value: null, configurable: true })
})

import { routerKey } from 'vue-router'
import LiveView from '../src/views/LiveView.vue'
import VideoPlayer from '../src/components/player/VideoPlayer.vue'
import { __resetPrefsCache } from '../src/stores/prefs'

function mountPlayer() {
  return mount(VideoPlayer, {
    props: { src: '' },
    attachTo: document.body,
  })
}

function stageOf(wrapper: ReturnType<typeof mountPlayer>) {
  const el = wrapper
    .findAll('div')
    .find((d) => (d.attributes('style') || '').includes('touch-action'))
  if (!el) throw new Error('找不到 stage 元素')
  return el
}

function fakeMedia(wrapper: ReturnType<typeof mountPlayer>) {
  const v = wrapper.find('video').element as HTMLVideoElement
  Object.defineProperty(v, 'paused', { value: true, configurable: true, writable: true })
  Object.defineProperty(v, 'duration', { value: 2400, configurable: true })
  Object.defineProperty(v, 'buffered', {
    value: { length: 0, end: () => 0 },
    configurable: true,
  })
  v.load = () => {}
  v.play = vi.fn().mockResolvedValue(undefined)
  v.pause = vi.fn()
  return v
}

/** jsdom 没有 PointerEvent：造一个带 pointerType 的事件 */
function pointerdown(type: string) {
  const ev = new MouseEvent('pointerdown', { bubbles: true, cancelable: true })
  Object.defineProperty(ev, 'pointerType', { value: type })
  return ev
}

function centerRect(el: Element) {
  Object.defineProperty(el, 'getBoundingClientRect', {
    value: () => ({ left: 0, top: 0, width: 300, height: 200, right: 300, bottom: 200, x: 0, y: 0 }),
    configurable: true,
  })
}

beforeEach(() => {
  __resetPrefsCache()
  localStorage.clear()
  document.documentElement.removeAttribute('data-tv')
})

it.each(['点播', '直播'])('%s 竖屏播放、旋转及退出全屏时不显示横屏建议', async (mode) => {
  vi.useFakeTimers()
  vi.stubGlobal('innerWidth', 390)
  vi.stubGlobal('innerHeight', 844)
  vi.stubGlobal('fetch', () => new Promise(() => {}))
  const w = mode === '直播'
    ? mount(LiveView, { global: { provide: { [routerKey]: {} } } })
    : mountPlayer()
  try {
    const state = (w.vm as any).$.setupState
    if (mode === '直播') {
      state.loading = false
      state.groups = [{ name: '测试', channels: [] }]
      state.current = { name: '测试', idx: 0, urls: [] }
    }
    await w.vm.$nextTick()
    const video = w.get('video').element
    video.pause = vi.fn()
    video.load = vi.fn()
    await vi.advanceTimersByTimeAsync(700)
    expect(w.text()).not.toContain('建议横屏观看')
    for (const width of [900, 390]) {
      vi.stubGlobal('innerWidth', width)
      window.dispatchEvent(new Event('resize'))
      await w.vm.$nextTick()
      expect(w.text()).not.toContain('建议横屏观看')
    }
    state.pseudoFs = true
    await state.toggleFullscreen()
    await w.vm.$nextTick()
    expect(state.pseudoFs).toBe(false)
    expect(w.text()).not.toContain('建议横屏观看')
  } finally {
    w.unmount()
    vi.unstubAllGlobals()
    vi.useRealTimers()
  }
})

it('网页直播自动起播和换台保持页内播放，手动全屏后可退出', async () => {
  vi.stubGlobal('innerWidth', 390)
  vi.stubGlobal('innerHeight', 844)
  const lock = vi.fn().mockResolvedValue(undefined)
  vi.stubGlobal('screen', { orientation: { lock } })
  vi.stubGlobal('fetch', async () => new Response('{}'))
  const play = vi.spyOn(HTMLMediaElement.prototype, 'play').mockResolvedValue(undefined)
  vi.spyOn(HTMLMediaElement.prototype, 'pause').mockImplementation(() => {})
  vi.spyOn(HTMLMediaElement.prototype, 'load').mockImplementation(() => {})
  const channels = ['一台', '二台'].map((name, i) => ({ name, urls: [`https://example.test/${i}.mp4`] }))
  localStorage.setItem('meow.live.disk.v1', JSON.stringify({
    at: Date.now(), groups: [{ site: 'playlist', site_name: '测试', group: '测试', channels }],
  }))
  const w = mount(LiveView, { global: { provide: { [routerKey]: {} } } })
  try {
    await flushPromises()
    expect(play).toHaveBeenCalledOnce()
    expect(lock).not.toHaveBeenCalled()
    const video = w.get('video').element
    expect(video.closest('.fixed')).toBeNull()
    await w.get('[title="全屏"]').trigger('click')
    await flushPromises()
    expect(video.closest('.fixed')).not.toBeNull()
    expect(lock).toHaveBeenCalledWith('landscape')
    await w.get('[title="退出全屏"]').trigger('click')
    await w.get('[title="下一个频道"]').trigger('click')
    await flushPromises()
    expect(play).toHaveBeenCalledTimes(2)
    expect(video.closest('.fixed')).toBeNull()
    expect(w.find('[title="全屏"]').exists()).toBe(true)
  } finally {
    w.unmount()
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
  }
})

describe('D-5 双击按事件来源分流', () => {
  it('鼠标双击 → 全屏（触摸屏 PC 不再走分区快进）', async () => {
    const w = mountPlayer()
    const v = fakeMedia(w)
    const stage = stageOf(w)
    centerRect(stage.element)
    // 全屏作用在 wrap（.meow-player-root），不是 stage
    const wrap = w.find('.meow-player-root').element as HTMLElement & { requestFullscreen: unknown }
    const fullscreen = vi.fn().mockResolvedValue(undefined)
    wrap.requestFullscreen = fullscreen

    await stage.element.dispatchEvent(pointerdown('mouse'))
    await stage.trigger('dblclick')
    await w.vm.$nextTick()

    expect(fullscreen).toHaveBeenCalledTimes(1)
    expect(v.play).not.toHaveBeenCalled()
    expect(v.pause).not.toHaveBeenCalled()
    w.unmount()
  })

  it('手指双击中区 → 暂停/播放，不请求全屏', async () => {
    const w = mountPlayer()
    const v = fakeMedia(w)
    const stage = stageOf(w)
    centerRect(stage.element)
    // 全屏作用在 wrap（.meow-player-root），不是 stage
    const wrap = w.find('.meow-player-root').element as HTMLElement & { requestFullscreen: unknown }
    const fullscreen = vi.fn().mockResolvedValue(undefined)
    wrap.requestFullscreen = fullscreen

    await stage.element.dispatchEvent(pointerdown('touch'))
    // clientX 落在中区（0..100 左区 / 100..200 中区 / 200..300 右区）
    stage.element.dispatchEvent(
      new MouseEvent('dblclick', { bubbles: true, clientX: 150, clientY: 100 }),
    )
    await w.vm.$nextTick()

    expect(fullscreen).not.toHaveBeenCalled()
    expect(v.play).toHaveBeenCalledTimes(1)
    w.unmount()
  })
})

describe('网页触控与 iPhone 原生全屏', () => {
  it('合成的 mouse click 只切换控制栏，不暂停', async () => {
    vi.useFakeTimers()
    const w = mountPlayer()
    try {
      const v = fakeMedia(w)
      Object.defineProperty(v, 'paused', { value: false })
      const stage = stageOf(w)
      const state = (w.vm as any).$.setupState
      for (const shown of [false, true]) {
        state.showCtrl = shown
        stage.element.dispatchEvent(pointerdown('touch'))
        await stage.trigger('pointerup', { pointerType: 'touch' })
        const click = new MouseEvent('click', { bubbles: true })
        Object.defineProperty(click, 'pointerType', { value: 'mouse' })
        stage.element.dispatchEvent(click)
        await vi.advanceTimersByTimeAsync(500)
        expect(state.showCtrl).toBe(!shown)
      }
      expect(v.pause).not.toHaveBeenCalled()
      expect(v.play).not.toHaveBeenCalled()
    } finally {
      w.unmount()
      vi.useRealTimers()
    }
  })

  it.each(['missing', 'denied', 'standard'])('全屏接口 %s', async (mode) => {
    const w = mountPlayer()
    try {
      const v = fakeMedia(w)
      const native = vi.fn(() => v.dispatchEvent(new Event('webkitbeginfullscreen')))
      Object.assign(v, { webkitEnterFullscreen: native })
      const wrap = w.find('.meow-player-root').element as HTMLElement
      if (mode === 'missing') Object.defineProperty(wrap, 'requestFullscreen', { value: undefined })
      else wrap.requestFullscreen = mode === 'denied' ? vi.fn().mockRejectedValue(new Error('denied')) : vi.fn().mockResolvedValue(undefined)
      const state = (w.vm as any).$.setupState
      await state.toggleFullscreen()
      expect(native).toHaveBeenCalledTimes(mode === 'standard' ? 0 : 1)
      expect(state.pseudoFs).toBe(false)
      if (mode !== 'standard') {
        expect(state.fullscreen).toBe(true)
        v.dispatchEvent(new Event('webkitendfullscreen'))
        expect(state.fullscreen).toBe(false)
      }
    } finally {
      w.unmount()
    }
  })
})
