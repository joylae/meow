import { afterEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import CategoryView from '@/views/CategoryView.vue'
import HomeView from '@/views/HomeView.vue'
import { useAppStore } from '@/stores/app'
import { cacheDrop } from '@/utils/resourceCache'

enableAutoUnmount(afterEach)
afterEach(() => {
  vi.unstubAllGlobals()
  localStorage.clear()
  cacheDrop('cat:')
  cacheDrop('home:')
})

const group = (key: string, name: string, first: string, second: string) => ({
  key, name, value: [{ n: first, v: '' }, { n: second, v: second }],
})
describe('豆瓣频道与筛选', () => {
  it.each(['home', 'category'])('%s 四行直接可选，切榜只保留子榜单', async (name) => {
    const requests: { id: string; filters: Record<string, string> }[] = []
    vi.stubGlobal('scrollTo', vi.fn())
    vi.stubGlobal('fetch', async (url: string, init: RequestInit) => {
      if (url.includes('/Douban/home')) return Response.json({
        class: [{ type_id: 'tv', type_name: '电视剧' }, { type_id: 'rank', type_name: '榜单' }],
        filters: {
          tv: [group('genre', '类型', '全部', '悬疑'), group('region', '地区', '全部', '韩国'),
            group('year', '年份', '全部', '2025'), group('sort', '排序', '近期热度', '高分优先')],
          rank: [group('list', '榜单', '实时热门剧集', '新片榜')],
        },
      })
      if (url.includes('/Douban/category')) {
        requests.push(JSON.parse(String(init.body)))
        return Response.json({ list: [{ vod_name: '测试剧', vod_id: '1' }], page: 1, pagecount: 1 })
      }
      return Response.json({})
    })
    const pinia = createPinia()
    const app = useAppStore(pinia)
    app.sites = [{ key: 'Douban', name: '豆瓣', api: 'builtin:douban' }]
    app.online = true
    app.phase = 'online'
    app.current = 'Douban'
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/:site', name, component: name === 'home' ? HomeView : CategoryView }],
    })
    await router.push('/Douban')
    const view = mount({ template: '<router-view />' }, {
      global: { plugins: [pinia, router], stubs: { PosterImage: true, VodCard: true } },
    })
    await flushPromises()
    const buttons = (s: string) => view.findAll('button').filter(b => b.text() === s)
    expect(buttons('近期热度')).toHaveLength(1)
    expect(buttons('全部')).toHaveLength(3)
    for (const s of ['悬疑', '韩国', '2025', '高分优先']) {
      await buttons(s)[0].trigger('click')
      await flushPromises()
    }
    expect(requests.at(-1)).toMatchObject({ id: 'tv', filters: { genre: '悬疑', region: '韩国', year: '2025', sort: '高分优先' } })
    await buttons('榜单')[0].trigger('click')
    await flushPromises()
    expect(buttons('全部')).toHaveLength(0)
    await buttons('新片榜')[0].trigger('click')
    await flushPromises()
    expect(requests.at(-1)).toMatchObject({ id: 'rank', filters: { list: '新片榜' } })
  })
})
