import { afterEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import CategoryView from '@/views/CategoryView.vue'
import SearchView from '@/views/SearchView.vue'
import HomeView from '@/views/HomeView.vue'
import { useAppStore } from '@/stores/app'
import { cacheDrop } from '@/utils/resourceCache'

enableAutoUnmount(afterEach)
afterEach(() => {
  vi.unstubAllGlobals()
  localStorage.clear()
  cacheDrop('cat:')
  cacheDrop('home:')
  cacheDrop('home-cat:')
})

const group = (key: string, name: string, first: string, second: string, value = second) => ({
  key, name, value: [{ n: first, v: '' }, { n: second, v: value }],
})
describe('豆瓣频道与筛选', () => {
  it('搜索页原有三个热播榜仍能逐个打开', async () => {
    vi.stubGlobal('fetch', async (url: string, init: RequestInit) => {
      if (url.includes('/Douban/category')) {
        const { id } = JSON.parse(String(init.body))
        return Response.json({ list: [{ vod_name: '热播-' + id, vod_id: '1' }] })
      }
      return Response.json({})
    })
    const router = createRouter({ history: createMemoryHistory(), routes: [
      { path: '/search', name: 'search', component: SearchView },
    ] })
    await router.push('/search')
    const view = mount({ template: '<router-view />' }, { global: { plugins: [createPinia(), router] } })
    await flushPromises()
    for (const [label, id] of [['剧集', 'tv_hot'], ['电影', 'movie_hot'], ['综艺', 'show_hot']]) {
      await view.findAll('button').find(b => b.text() === label)!.trigger('click')
      await flushPromises()
      expect(view.text()).toContain('热播-' + id)
    }
  })

  it('首页展开时聚焦首项，返回键收起，从详情回来保留多页列表', async () => {
    vi.stubGlobal('scrollTo', vi.fn())
    const genres = group('genre', '类型', '全部', '悬疑')
    genres.value.push(...['剧情', '喜剧', '爱情', '古装', '科幻', '犯罪', '家庭'].map(n => ({ n, v: n })))
    vi.stubGlobal('fetch', async (url: string, init: RequestInit) => {
      if (url.includes('/Douban/home')) return Response.json({
        class: [{ type_id: 'tv', type_name: '电视剧' }], filters: { tv: [genres] },
      })
      if (url.includes('/Douban/category')) {
        const page = Number(JSON.parse(String(init.body)).page)
        return Response.json({ page, pagecount: 2, list: Array.from({ length: 60 }, (_, i) => ({
          vod_name: '剧集-' + page + '-' + i, vod_id: page + '-' + i,
        })) })
      }
      return Response.json({})
    })
    const pinia = createPinia()
    const app = useAppStore(pinia)
    app.sites = [{ key: 'Douban', name: '豆瓣', api: 'builtin:douban' }]
    app.online = true
    app.phase = 'online'
    app.current = 'Douban'
    const router = createRouter({ history: createMemoryHistory(), routes: [
      { path: '/', name: 'home', component: HomeView },
      { path: '/detail', name: 'detail', component: { template: '<div>详情页</div>' } },
    ] })
    await router.push('/')
    const view = mount({ template: '<router-view />' }, {
      global: { plugins: [pinia, router], stubs: { PosterCard: {
        props: ['item'], template: '<button @click="$router.push(\'/detail\')">{{ item.vod_name }}</button>',
      } } },
    })
    await flushPromises()
    expect(view.text()).not.toContain('家庭')
    await view.findAll('button').find(b => b.text() === '更多')!.trigger('click')
    await flushPromises()
    expect(document.activeElement?.textContent?.trim()).toBe('全部')
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
    await flushPromises()
    expect(document.querySelector('[aria-label="全部筛选"]')).toBeNull()
    await view.findAll('button').find(b => b.text() === '更多')!.trigger('click')
    const option = (name: string) => Array.from(document.querySelectorAll<HTMLButtonElement>('[aria-label="全部筛选"] button'))
      .find(b => b.textContent?.trim() === name)!
    option('家庭').click()
    await flushPromises()
    option('完成').click()
    await flushPromises()
    expect(view.text()).toContain('家庭')
    window.dispatchEvent(new Event('scroll'))
    await flushPromises()
    await view.findAll('button').find(b => b.text() === '剧集-2-10')!.trigger('click')
    await flushPromises()
    expect(view.text()).toContain('详情页')
    router.back()
    await flushPromises()
    expect(view.text()).toContain('家庭')
    expect(view.text()).toContain('剧集-2-10')
  })

  it.each(['home', 'category'])('%s 四行直接可选，切榜只保留子榜单', async (name) => {
    const requests: { id: string; filters: Record<string, string> }[] = []
    vi.stubGlobal('scrollTo', vi.fn())
    vi.stubGlobal('fetch', async (url: string, init: RequestInit) => {
      if (url.includes('/Douban/home')) return Response.json({
        class: [{ type_id: 'tv', type_name: '电视剧' }, { type_id: 'rank', type_name: '榜单' }],
        filters: {
          tv: [group('genre', '类型', '全部', '悬疑'), group('region', '地区', '全部', '韩国'),
            group('year', '年份', '全部', '2025'), group('sort', '排序', '近期热度', '高分优先', 'S')],
          rank: [group('list', '榜单', '实时热门剧集', '新片榜', 'movie_hot')],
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
    expect(requests.at(-1)).toMatchObject({ id: 'tv', filters: { genre: '悬疑', region: '韩国', year: '2025', sort: 'S' } })
    await buttons('榜单')[0].trigger('click')
    await flushPromises()
    expect(buttons('全部')).toHaveLength(0)
    await buttons('新片榜')[0].trigger('click')
    await flushPromises()
    expect(requests.at(-1)).toMatchObject({ id: 'rank', filters: { list: 'movie_hot' } })
  })
})
