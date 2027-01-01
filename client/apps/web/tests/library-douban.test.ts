import { controlMedia, screenState } from '@/stores/webRemote'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import LibraryView from '@/views/LibraryView.vue'

enableAutoUnmount(afterEach)
afterEach(() => {
  vi.unstubAllGlobals()
  localStorage.clear()
})

async function library(names: string[], bound = true) {
  const files = names.map(name => ({ name, path: '旅途/' + name, size: 1000 }))
  const calls: URL[] = []
  let enter!: () => void
  vi.stubGlobal('IntersectionObserver', class {
    constructor(cb: IntersectionObserverCallback) {
      enter = () => cb([{ isIntersecting: true } as IntersectionObserverEntry], this as unknown as IntersectionObserver)
    }
    observe() {}
    disconnect() {}
  })
  vi.stubGlobal('fetch', async (raw: string) => {
    const url = new URL(raw, 'http://localhost')
    calls.push(url)
    if (url.pathname === '/api/library') return Response.json({ ok: true, dirs: [], files })
    if (url.pathname === '/api/scrape') return Response.json({ items: bound ? [{ ok: true, id: '34567', manual: true }] : [] })
    if (url.pathname === '/api/episodes/titles') return Response.json({ hasTitles: true, episodes: [
      { kind: 'main', ep: 1, label: '第1集', part: '', title: '初次相遇' },
      { kind: 'main', ep: 2, label: '第2集', part: '', title: '别离' },
    ] })
    if (url.pathname === '/api/douban/comments') {
      return Response.json({ ok: true, total: 1, comments: [{ id: '1', content: '手动绑定的作品' }] })
    }
    return Response.json({})
  })
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/library', name: 'library', component: LibraryView },
      { path: '/play/:site', name: 'play', component: { template: '<div />' } },
    ],
  })
  await router.push({ name: 'library', query: { lib: 'local', path: '旅途' } })
  const view = mount({ template: '<router-view />' }, {
    global: { plugins: [createPinia(), router], stubs: { PosterImage: true } },
  })
  await flushPromises()
  return { view, router, calls, enter }
}

describe('片库影片详情层', () => {
  it('从文件名保留副标题且播放仍用文件路径', async () => {
    const first = 'S01E01.冒险的结束.2160p.WEB-DL.mkv'
    const { view, router } = await library([first, 'S01E02.回家-GROUP.mkv'])
    const choice = view.findAll('button').find(b => b.text().includes('冒险的结束'))!
    expect(choice.text()).not.toContain('2160p')
    expect(view.text()).not.toContain('-GROUP')
    await choice.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toMatchObject({ ep: '第1集', file: '旅途/' + first })
    expect(JSON.parse(String(router.currentRoute.value.query.list))[0].title).toBe('冒险的结束')
  })

  it('手机可选择片库当前分段之外的末集', async () => {
    const { router } = await library(Array.from({ length: 101 }, (_, i) => 'S01E' + String(i + 1).padStart(3, '0') + '.旅行.mkv'))
    const list = screenState().choices!
    expect(list).toHaveLength(101)
    expect(list[100].label).toBe('第101集 · 旅行')
    controlMedia('pick', list[100].id)
    await flushPromises()
    expect(router.currentRoute.value.query.file).toBe('旅途/S01E101.旅行.mkv')
  })

  it('纯集号按片名补齐，未绑定短评时由宿主反查', async () => {
    const { view, router, calls, enter } = await library(['S01E01.mkv', 'S01E02.mkv'], false)
    enter()
    await flushPromises()
    const q = calls.find(u => u.pathname === '/api/douban/comments')?.searchParams
    expect(q?.get('id')).toBeNull()
    expect(q?.get('title')).toBeTruthy()
    await view.findAll('button').find(b => b.text().includes('别离'))!.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toMatchObject({ ep: '第2集', file: '旅途/S01E02.mkv' })
  })

  it('接近底部时优先使用已绑定条目', async () => {
    const { view, calls, enter } = await library(['S01E01.mkv', 'S01E02.mkv'])
    expect(view.text()).toContain('共 2 集')
    expect(calls.some(u => u.pathname === '/api/douban/comments')).toBe(false)
    enter()
    await flushPromises()
    const q = calls.find(u => u.pathname === '/api/douban/comments')?.searchParams
    expect(q?.get('id')).toBe('34567')
    expect(q?.get('sort')).toBe('hot')
    expect(view.get('[aria-label="豆瓣短评"]').text()).not.toContain('最新')
    expect(view.text()).toContain('手动绑定的作品')
  })
})
