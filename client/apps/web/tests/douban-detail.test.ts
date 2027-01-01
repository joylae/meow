import { controlMedia, screenState } from '@/stores/webRemote'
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
let commentQueries: URLSearchParams[]

beforeEach(() => {
  localStorage.clear()
  cacheDrop('detail:')
  groups = [group('Real', 'real1'), group('Later', 'later')]
  done = true
  requests = []
  commentQueries = []
  vi.stubGlobal('fetch', async (url: string) => {
    const path = new URL(url, 'http://localhost').pathname
    requests.push(path)
    const site = path.split('/')[2]
    if (path.endsWith('/detail')) {
      if (site === 'Failed') throw new Error('超时')
      const v = details[site]
      return Response.json({ list: v ? [v] : [] })
    }
    if (path === '/api/episodes/titles') {
      const name = new URL(url, 'http://localhost').searchParams.get('name')
      if (name === '乱序') return Response.json({ ok: true, hasTitles: true, episodes: [
        { kind: 'main', ep: 1, part: '上', label: '第1期上', title: '首发' },
        { kind: 'pilot', ep: 0, part: '', label: '先导片', title: '引子' },
      ] })
      if (name === '综艺') return Response.json({ ok: true, hasTitles: true, episodes: [
        { kind: 'pilot', ep: 0, part: '上', label: '先导片上', title: '开场' },
        { kind: 'pilot', ep: 0, part: '下', label: '先导片下', title: '相识' },
        { kind: 'extra', ep: 1, part: '', label: '花絮', title: '幕后' },
        { kind: 'main', ep: 1, part: '上', label: '第1期上', title: '出发' },
        { kind: 'main', ep: 1, part: '下', label: '第1期下', title: '到达' },
      ] })
      return Response.json({ ok: false, episodes: [] })
    }
    if (path === '/api/douban/comments') {
      const q = new URL(url, 'http://localhost').searchParams
      commentQueries.push(q)
      if (q.get('id') === '55555') return Response.json({ ok: true, comments: [], total: 0 })
      if (q.get('year') === '1998' || (q.get('id') === '44444' && q.get('page') === '2')) return Response.json({ ok: false, comments: [] })
      const page = Number(q.get('page'))
      if (q.get('id') === '66666') {
        const ids = [['1', '2'], ['2'], ['1', '3', '3', '4']][page - 1]
        return Response.json({ ok: true, total: 44, comments: ids.map(id => ({
          id, uname: '观众' + id, content: '好看', votes: page,
        })) })
      }
      return Response.json({ ok: true, total: 21, comments: [{
        id: String(page), uname: '阿青', rating: 4, votes: 12, avatar: 'https://test/a.png',
        content: q.get('sort') + '第' + page + '页' + '好看'.repeat(100) + '完结',
      }] })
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
    { key: 'bili', name: '哔哩哔哩', api: 'builtin:bili' },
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

describe('豆瓣短评', () => {
  it('普通点播按片名和年份反查，未命中不显示面板', async () => {
    vi.stubGlobal('IntersectionObserver', undefined)
    const { view } = await open('Old', 'old')
    expect(commentQueries[0].get('title')).toBe(playable.vod_name)
    expect(commentQueries[0].get('year')).toBe('1998')
    expect(view.text()).not.toContain('豆瓣短评')
  })

  it('豆瓣条目零短评时显示空状态', async () => {
    vi.stubGlobal('IntersectionObserver', undefined)
    const { view } = await open('Douban', '55555')
    expect(view.text()).toContain('暂无短评')
  })

  it('B 站保留原评论区，不反查豆瓣', async () => {
    details.bili = { ...playable, vod_id: 'bili:video:123' }
    vi.stubGlobal('IntersectionObserver', undefined)
    const { view } = await open('bili', 'bili:video:123')
    expect(view.text()).toContain('评论')
    expect(commentQueries).toHaveLength(0)
  })

  it('短评翻页失败时保留已读内容，仍可重试同一页', async () => {
    vi.stubGlobal('IntersectionObserver', undefined)
    const { view, button } = await open('Douban', '44444')
    await button('加载更多评论').trigger('click')
    await flushPromises()
    expect(view.text()).toContain('hot第1页')
    await button('加载更多评论').trigger('click')
    await flushPromises()
    expect(commentQueries.map(q => q.get('page'))).toEqual(['1', '2', '2'])
  })

  it('热门短评按 ID 保留首次出现的顺序，整页重复后仍能继续翻页', async () => {
    vi.stubGlobal('IntersectionObserver', undefined)
    const { view, button } = await open('Douban', '66666')
    const panel = view.get('[aria-label="豆瓣短评"]')
    await button('加载更多评论').trigger('click')
    await flushPromises()
    expect(panel.findAll('article')).toHaveLength(2)
    await button('加载更多评论').trigger('click')
    await flushPromises()
    expect(commentQueries.map(q => q.get('page'))).toEqual(['1', '2', '3'])
    expect(panel.findAll('article strong').map(el => el.text())).toEqual(['观众1', '观众2', '观众3', '观众4'])
    expect(panel.get('article').text()).toContain('1 有用')
    expect(panel.text()).not.toContain('加载更多评论')
  })

  it('接近底部才加载热门短评，不显示排序按钮，展开和翻页保留已读内容', async () => {
    let enter!: () => void
    vi.stubGlobal('IntersectionObserver', class {
      constructor(cb: IntersectionObserverCallback) {
        enter = () => cb([{ isIntersecting: true } as IntersectionObserverEntry], this as unknown as IntersectionObserver)
      }
      observe() {}
      disconnect() {}
    })
    const { view, button } = await open()
    expect(commentQueries).toHaveLength(0)
    enter()
    await flushPromises()
    expect(commentQueries[0].get('id')).toBe('12345')
    const panel = view.get('[aria-label="豆瓣短评"]')
    expect(panel.findAll('button').map(b => b.text())).toEqual(['展开全文', '加载更多评论'])
    expect(view.text()).toContain('hot第1页')
    expect(view.text()).not.toContain('完结')
    expect(view.get('article img').attributes('src')).toContain('/api/proxy/image?')
    expect(view.get('article').attributes('tabindex')).toBeUndefined()
    await button('展开全文').trigger('click')
    expect(view.text()).toContain('完结')
    await button('加载更多评论').trigger('click')
    await flushPromises()
    expect(commentQueries.map(q => q.get('sort'))).toEqual(['hot', 'hot'])
    expect(panel.text()).toContain('hot第1页')
    expect(panel.text()).toContain('完结')
    expect(panel.text()).toContain('hot第2页')
  })
})

describe('分集标题', () => {
  it('先导片与上下期仅在连续等长时按位置匹配，切线后重新对齐', async () => {
    details.Show = {
      ...playable, vod_name: '综艺', vod_play_from: '完整$$$缺集$$$分段',
      vod_play_url: '第01集$a#第02集$b#第03集$c#第04集$d$$$第01集$x#第02集$y#第03集$z$$$第1期上$i#第1期下$j',
    }
    const { view, router, button } = await open('Show', 'show')
    expect(view.text()).toContain('开场')
    expect(screenState().choices![2].label).toBe('第03集 · 出发')
    expect(view.text()).not.toContain('幕后')
    await button('缺集').trigger('click')
    await flushPromises()
    expect(view.text()).not.toContain('开场')
    expect(view.text()).not.toContain('出发')
    await button('分段').trigger('click')
    await flushPromises()
    await button('到达').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toMatchObject({ ep: '第1期下', id: 'j' })
  })

  it('编号断档时即使总数相等，也不按下标贴入先导片标题', async () => {
    details.Gap = { ...playable, vod_name: '综艺', vod_play_from: '标清', vod_play_url: '第1集$a#第2集$b#第4集$c#第5集$d' }
    const { view } = await open('Gap', 'gap')
    expect(requests).toContain('/api/episodes/titles')
    expect(view.text()).not.toContain('开场')
    expect(view.text()).not.toContain('出发')
  })

  it('有花絮的线路不能按纯连续序号顺移标题', async () => {
    details.Bonus = { ...playable, vod_name: '综艺', vod_play_from: '高清', vod_play_url: '第1集$a#第2集$b#第3集$c#第4集 花絮$d' }
    const { view } = await open('Bonus', 'bonus')
    expect(view.text()).toContain('花絮')
    expect(view.text()).not.toContain('开场')
    expect(view.text()).not.toContain('出发')
  })

  it('集号前后清除重复片名，裸集号仍能查询', async () => {
    details.Prefix = { ...playable, vod_name: '庆余年', vod_play_from: '高清',
      vod_play_url: '庆余年 第1集$a#第2集 庆余年第二季 旧友$b' }
    const { view } = await open('Prefix', 'repeat')
    expect(view.text()).not.toContain('庆余年第二季')
    expect(view.text()).toContain('旧友')
    expect(requests).toContain('/api/episodes/titles')
  })

  it('先导片在正片之后时不能按位置匹配', async () => {
    details.Reverse = { ...playable, vod_name: '乱序', vod_play_from: '高清', vod_play_url: '第1集$a#第2集$b' }
    const { view } = await open('Reverse', 'reverse')
    expect(view.text()).not.toContain('首发')
    expect(view.text()).not.toContain('引子')
  })

  it('手机可从详情直接播放第 33 集', async () => {
    details.Long = { ...playable, vod_play_from: '高清', vod_play_url: Array.from({ length: 46 }, (_, i) =>
      '第' + (i + 1) + '集 出发$v' + (i + 1)).join('#') }
    const { router } = await open('Long', 'long')
    const list = screenState().choices!
    expect(list).toHaveLength(46)
    expect(list[32].label).toBe('第33集 · 出发')
    controlMedia('pick', list[32].id)
    await flushPromises()
    expect(router.currentRoute.value.query.id).toBe('v33')
    expect(JSON.parse(String(router.currentRoute.value.query.list))[32].title).toBe('出发')
  })

  it('直接展示已有标题，保留播放使用的原名', async () => {
    details.Named = { ...playable, vod_play_from: '高清', vod_play_url: '第1集 冒险的结束$a#第2集 旅途$b' }
    const { view, router } = await open('Named', 'named')
    expect(view.text()).toContain('冒险的结束')
    expect(requests).not.toContain('/api/episodes/titles')
    await view.get('[title="第1集 · 冒险的结束"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toMatchObject({ ep: '第1集 冒险的结束', id: 'a' })
  })
})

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
