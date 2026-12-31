import { mount } from '@vue/test-utils'
import RatingBadge from '@/components/common/RatingBadge.vue'
import { effectScope, nextTick, ref } from 'vue'
import { expect, it, vi } from 'vitest'
import { matchScore, useRating } from '@/utils/rating'
import { posterBadges } from '@/utils/remarks'
import { request } from '@/api'

vi.mock('@/stores/app', () => ({ useAppStore: () => ({ sites: [{ key: 'public' }, { key: 'Douban' }] }) }))
vi.mock('@/api', () => ({ request: vi.fn() }))

const movie = { vod_id: '1', vod_name: '三体', vod_score: '7.2', vod_remarks: '30集全' }
const hits = [
  { title: '三体', year: 2023, type: 'tv', score: 8.8 },
  { title: '三体', year: 2022, type: 'tv', score: 3.7 },
]

it('同名、年代、类型、无评分和第一季', () => {
  expect(matchScore(movie, hits)).toBe('')
  expect(matchScore({ ...movie, vod_year: '2023' }, hits)).toBe('8.8')
  expect(matchScore({ ...movie, vod_year: '2023', type_name: '电影' }, hits)).toBe('')
  expect(matchScore({ ...movie, vod_year: '2020' }, hits)).toBe('')
  expect(matchScore(movie, [{ ...hits[0], score: 0 }])).toBe('')
  expect(matchScore({ ...movie, vod_year: '2023' }, [{ ...hits[0], title: '三体 第一季' }])).toBe('8.8')
  expect(posterBadges(movie)).toEqual({ score: '7.2', remark: '30集全' })
  expect(posterBadges({ vod_score: '88' }).score).toBe('')
})

it('仅可见公开片源查分，重复片名共用请求，切换条目后回退原分', async () => {
  vi.mocked(request).mockResolvedValue({ items: hits })
  const site = ref('library')
  const visible = ref(false)
  const scope = effectScope()
  const getItem = () => ({ ...movie, vod_year: '2023' })
  const scores = scope.run(() => [1, 2].map(() => useRating(getItem, () => site.value, () => visible.value)))!
  expect(scores[0].value).toBe('7.2')
  visible.value = true
  await nextTick()
  expect(request).not.toHaveBeenCalled()
  site.value = 'public'
  await nextTick()
  await vi.waitFor(() => expect(scores[1].value).toBe('8.8'))
  expect(request).toHaveBeenCalledTimes(1)
  site.value = 'Douban'
  await nextTick()
  expect(scores[0].value).toBe('7.2')
  scope.stop()
})

it('海报进入可视区才加载评分，换到豆瓣站时立即恢复站内评分', async () => {
  const item = { ...movie, vod_name: '流浪地球', vod_year: '2019' }
  vi.mocked(request).mockClear().mockResolvedValue({
    items: [{ title: item.vod_name, year: 2019, type: 'movie', score: 7.9 }],
  })
  let update!: (entries: { isIntersecting: boolean }[]) => void
  const disconnect = vi.fn()
  vi.stubGlobal('IntersectionObserver', class {
    constructor(callback: typeof update) { update = callback }
    observe() {}
    disconnect = disconnect
  })
  const badge = mount(RatingBadge, { props: { item, site: 'public' } })
  try {
    update([{ isIntersecting: false }])
    await nextTick()
    expect(badge.text()).toBe('7.2')
    expect(request).not.toHaveBeenCalled()
    update([{ isIntersecting: true }])
    await vi.waitFor(() => expect(badge.text()).toBe('7.9'))
    expect(request).toHaveBeenCalledTimes(1)
    expect(disconnect).toHaveBeenCalledOnce()
    await badge.setProps({ site: 'Douban' })
    expect(badge.text()).toBe('7.2')
    expect(request).toHaveBeenCalledTimes(1)
  } finally {
    badge.unmount()
    vi.unstubAllGlobals()
  }
})
