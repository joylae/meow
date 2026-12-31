import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import DetailView from '@/views/DetailView.vue'
import { dropSearchSession, rememberSearchSession } from '@/api/searchSession'
import { useAppStore } from '@/stores/app'
import { listHistory, pushHistory } from '@/stores/history'
import { listFavorites } from '@/stores/favorites'
import { getLinePref, setLinePref } from '@/stores/linePref'
import { cacheDrop } from '@/utils/resourceCache'
import type { VodItem } from '@/api/types'

enableAutoUnmount(afterEach)

const douban = {
  vod_id: '12345', vod_name: '美顺与长生', vod_year: '2026', vod_pic: 'https://example.test/cover.jpg',
  vod_content: '豆瓣简介', vod_director: '豆瓣导演', vod_actor: '豆瓣主演', vod_remarks: '更新至12集',
}
const playable = {
  vod_id: 'real1', vod_name: '源站标题', vod_content: '源站简介', vod_pic: 'other.jpg',
  vod_play_from: '蓝光$$$高清', vod_play_url: '第1集$a#第2集$b$$$第1集$c#第2集$d#第3集$e',
}
const group = (site: string, vod_id: string, vod_name = douban.vod_name) => ({
  vod_name, sources: [{ site, vod_id, site_name: site === 'Real' ? '干饭' : site }],
})
const details: Record<string, VodItem> = {
  Douban: douban, Real: playable,
  Empty: { ...playable, vod_play_url: '正片$' },
  Old: { ...playable, vod_year: '1998' },
}
let groups: ReturnType<typeof group>[]
let done: boolean
let requests: string[]

beforeEach(() => {
  localStorage.clear()
  cacheDrop('detail:')
  groups = [group('Real', 'real1'), group('Later', 'later')]
  done = true
  requests = []
  vi.stubGlobal('fetch', async (url: string) => {
    const path = new URL(url, 'http://localhost').pathname
    requests.push(path)
    const site = path.split('/')[2]
    if (path.endsWith('/detail')) {
      if (site === 'Failed') throw new Error('超时')
      const v = details[site]
      return Response.json({ list: v ? [v] : [] })
    }
    if (path === '/api/douban/credits') return Response.json({ genre: '剧情' })
    if (path === '/api/search') return Response.json({ taskId: 'test' })
    if (path === '/api/search/task/test') return Response.json({ groups, done })
    return Response.json({})
  })
})
afterEach(() => {
  dropSearchSession()
  vi.unstubAllGlobals()
})

async function open(site = 'Douban', id = douban.vod_id) {
  const pinia = createPinia()
  useAppStore(pinia).sites = [
    { key: 'Douban', name: '豆瓣', api: 'builtin:douban' },
    { key: 'Real', name: '干饭', api: 'csp_Real' },
  ]
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/detail/:site/:id', name: 'detail', component: DetailView },
      { path: '/play/:site', name: 'play', component: { template: '<div />' } },
      { path: '/search', name: 'search', component: { template: '<div />' } },
    ],
  })
  await router.push({ name: 'detail', params: { site, id } })
  const view = mount({ template: '<router-view />' }, {
    global: { plugins: [pinia, router], stubs: { PosterImage: true } },
  })
  await flushPromises()
  const button = (text: string) => view.findAll('button').find(b => b.text().includes(text))!
  return { view, router, button }
}

describe('豆瓣详情自动匹配播放源', () => {
  it('保留豆瓣资料，首个匹配源提供线路、选集、收藏与播放身份', async () => {
    const { view, router, button } = await open()
    expect(view.get('h1').text()).toBe(douban.vod_name)
    for (const s of ['豆瓣简介', '豆瓣导演', '豆瓣主演', '更新至12集', '剧情', '来源 干饭', '立即播放', '去搜索']) {
      expect(view.text()).toContain(s)
    }
    expect(view.text()).not.toContain('源站简介')
    expect(view.text()).not.toContain('继续看')
    expect(button('立即播放').element.parentElement).not.toBe(button('收藏').element.parentElement)
    expect(button('收藏').element.parentElement).toBe(button('去搜索').element.parentElement)
    expect(requests).not.toContain('/api/Later/detail')
    expect(router.currentRoute.value.params.site).toBe('Douban')
    const identity = { site: 'Real', vod_id: 'real1', vod_name: douban.vod_name, vod_pic: douban.vod_pic }
    expect(listHistory()).toMatchObject([{ ...identity, siteName: '干饭' }])
    await button('收藏').trigger('click')
    expect(listFavorites()).toMatchObject([identity])
    await button('高清').trigger('click')
    await view.findAll('.ep-label')[2].trigger('click')
    await flushPromises()
    expect(router.currentRoute.value).toMatchObject({
      name: 'play', params: { site: 'Real' },
      query: { flag: '高清', id: 'e', ep: '第3集', vod: 'real1', name: douban.vod_name, year: '2026' },
    })
    expect(getLinePref('Real', 'real1')).toBe('高清')
    router.back()
    await flushPromises()
    expect(view.text()).toContain('来源 干饭')
    expect(view.text()).toContain('已收藏')
    expect(view.findAll('.ep-label')).toHaveLength(3)
    expect(requests.filter(p => p === '/api/search')).toHaveLength(1)
  })

  it('没有线路偏好时恢复上次观看的线路，两行按钮分别用于播放和收藏搜索', async () => {
    pushHistory({ site: 'Real', vod_id: 'real1', ep: '第3集', ep_at: Date.now(), pos: 30, ep_url: 'e', flag: '高清' })
    const { view, router, button } = await open()
    expect(view.findAll('.ep-label')).toHaveLength(3)
    const resume = button('继续看')
    const first = button('从第 1 集看')
    expect(resume.text()).toContain('第3集')
    expect(resume.text()).toContain('3/3')
    expect(resume.element.parentElement).toBe(first.element.parentElement)
    expect(resume.element.parentElement).not.toBe(button('收藏').element.parentElement)
    expect(button('收藏').element.parentElement).toBe(button('去搜索').element.parentElement)
    await first.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toMatchObject({ id: 'c', ep: '第1集', flag: '高清', vod: 'real1' })
  })

  it('跳过解说、豆瓣本身、失败或空线路、年份冲突的源，按匹配源恢复线路与进度', async () => {
    groups = [group('Clip', '0', '美顺与长生解说'), group('Douban', '12345'), group('Failed', '1'),
      group('Empty', '2'), group('Old', '3'), group('Real', 'real1', '美顺与长生 (2026)')]
    setLinePref('Real', 'real1', '高清')
    pushHistory({ site: 'Real', vod_id: 'real1', vod_name: '源站标题', vod_pic: '', siteName: '干饭',
      at: Date.now(), ep: '第3集', ep_at: Date.now(), pos: 30, ep_url: 'e', flag: '高清' })
    const { view, router, button } = await open()
    expect(view.text()).toContain('来源 干饭')
    expect(requests).not.toContain('/api/Clip/detail')
    expect(requests.filter(p => p.endsWith('/detail'))).toHaveLength(5)
    expect(view.text()).toContain('从第 1 集看')
    await button('继续看').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toMatchObject({ id: 'e', flag: '高清', vod: 'real1' })
  })

  it('聚合还在进行时直接展示首个匹配，只取消详情自己发起的搜索', async () => {
    done = false
    const { view } = await open()
    expect(view.text()).toContain('来源 干饭')
    expect(requests).toContain('/api/search/cancel')
  })

  it('后续快照补到可播源时再显示剧集，不重复请求空线路条目', async () => {
    groups = [group('Empty', '2')]
    done = false
    const { view } = await open()
    expect(view.text()).toContain('豆瓣简介')
    expect(view.text()).toContain('正在匹配播放源')
    groups.push(group('Real', 'real1'))
    done = true
    await vi.waitFor(() => expect(view.text()).toContain('来源 干饭'))
    expect(requests.filter(p => p === '/api/Empty/detail')).toHaveLength(1)
    expect(requests).not.toContain('/api/search/cancel')
  })

  it('复用未完成的搜索页任务时不再开搜，也不取消原任务', async () => {
    done = false
    rememberSearchSession('test', douban.vod_name)
    const { view } = await open()
    expect(view.text()).toContain('来源 干饭')
    expect(requests).not.toContain('/api/search')
    expect(requests).not.toContain('/api/search/cancel')
  })

  it('没有同名源时保留豆瓣详情和手动搜索入口', async () => {
    groups = ['美顺与长生第二季', '美顺与长生（解说）', '美顺与长生 (1998)'].map(name => group('Real', 'real1', name))
    const { view, router, button } = await open()
    expect(requests).not.toContain('/api/Real/detail')
    expect(view.text()).toContain('豆瓣简介')
    expect(view.text()).not.toContain('立即播放')
    await button('去其他源').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value).toMatchObject({ name: 'search', query: { wd: douban.vod_name } })
  })

  it('普通详情直接使用本源', async () => {
    const { view } = await open('Real', 'real1')
    expect(view.text()).toContain('源站简介')
    expect(view.text()).toContain('立即播放')
    expect(requests).not.toContain('/api/search')
  })
})
