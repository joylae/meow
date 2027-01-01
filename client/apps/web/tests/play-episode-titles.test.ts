import { afterEach, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import PlayView from '@/views/PlayView.vue'
import { listHistory, pushHistory } from '@/stores/history'
import { useAppStore } from '@/stores/app'

enableAutoUnmount(afterEach)
afterEach(() => vi.unstubAllGlobals())

it('历史直达第 3 集可先续播，标题仅补进选集，历史、换线和弹幕仍用同一集', async () => {
  localStorage.clear()
  const pinia = createPinia()
  useAppStore(pinia).sites = [{ key: 'Demo', name: '演示', api: 'csp_Demo' }]
  const seekTo = vi.fn()
  const player = {
    name: 'VideoPlayer',
    props: ['src', 'episodes', 'danmakuUrl', 'currentIndex'],
    methods: { seekTo, getTime: () => 0 },
    template: '<div />',
  }
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/play/:site', name: 'play', component: PlayView }],
  })
  let query: URLSearchParams | undefined
  let finish!: (r: Response) => void
  const pending = new Promise<Response>(resolve => { finish = resolve })
  const first = ['第1集$a', '第2集$b', '第3集$c'].join('#')
  vi.stubGlobal('fetch', async (url: string) => {
    const path = new URL(url, 'http://localhost').pathname
    if (path === '/api/Demo/detail') return Response.json({ list: [{
      vod_name: '测试剧', vod_year: '2024', vod_id: 'test', vod_play_from: '一$$$二', vod_play_url: first + '$$$第1集$x#第2集$y#第3集$z',
    }] })
    if (path === '/api/Demo/play') return Response.json({ url: 'https://movie.test/demo.mp4', parse: 0 })
    if (path === '/api/episodes/titles') {
      query = new URL(url, 'http://localhost').searchParams
      return pending
    }
    return Response.json({})
  })
  pushHistory({ site: 'Demo', vod_id: 'test', ep: '第3集', ep_at: Date.now(), pos: 70, dur: 1800, ep_url: 'c', flag: '一' })
  await router.push({ name: 'play', params: { site: 'Demo' }, query: {
    vod: 'test', id: 'c', ep: '第3集', name: '测试剧', flag: '一',
  } })
  const view = mount({ template: '<router-view />' }, {
    global: { plugins: [pinia, router], stubs: { VideoPlayer: player } },
  })
  await flushPromises()
  const media = view.getComponent({ name: 'VideoPlayer' })
  expect(media.props('src')).toContain('demo.mp4')
  expect(media.props('currentIndex')).toBe(2)
  media.vm.$emit('loaded', { duration: 1800 })
  expect(seekTo).toHaveBeenCalledWith(70)
  expect(query?.get('year')).toBe('2024')
  expect(media.props('episodes')[2].title).toBeUndefined()
  finish(Response.json({ ok: true, hasTitles: true, episodes: [
    { kind: 'main', ep: 3, part: '', label: '第3集', title: '重逢' },
  ] }))
  await flushPromises()
  expect(media.props('episodes')[2]).toMatchObject({ name: '第3集', url: 'c', title: '重逢' })
  expect(new URL(media.props('danmakuUrl'), 'http://localhost').searchParams.get('episode')).toBe('第3集')
  media.vm.$emit('progress', { pos: 103, dur: 1800, final: true })
  expect(listHistory()[0]).toMatchObject({ ep: '第3集', ep_url: 'c', pos: 103 })
  media.vm.$emit('line', '二')
  await flushPromises()
  expect(router.currentRoute.value.query).toMatchObject({ flag: '二', ep: '第3集', id: 'z', year: '2024' })
})
