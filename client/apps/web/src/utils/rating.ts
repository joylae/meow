import { computed, ref, watch } from 'vue'
import { request } from '@/api'
import type { VodItem } from '@/api/types'
import { useAppStore } from '@/stores/app'
import { isPrivate } from '@/stores/privacy'
import { isIncognito } from '@/stores/recordPolicy'
import { posterBadges } from './remarks'

interface Candidate {
  title: string
  year: number
  type: string
  score?: number
}

const normalize = (s: string) => s.normalize('NFKC').toLowerCase().replace(/\s+/g, '')

export function matchScore(item: VodItem, candidates: Candidate[]): string {
  const title = normalize(item.vod_name)
  const year = String(item.vod_year || item.vod_pubdate || '').match(/^(?:19|20)\d{2}/)?.[0]
  const kind = item.type_name || ''
  const type = /电视剧|剧集|国产剧|美剧|韩剧|日剧|港剧|连续剧/.test(kind) ? 'tv' : /电影|影片/.test(kind) ? 'movie' : ''
  const hits = candidates.filter(c => {
    if (year && Number(year) !== c.year) return false
    if (type && type !== c.type) return false
    const name = normalize(c.title)
    return name === title || (year && c.type === 'tv' && name === title + '第一季')
  })
  return hits.length === 1 ? posterBadges({ vod_score: String(hits[0].score || '') }).score : ''
}

const cache = new Map<string, { until: number; result: Promise<Candidate[]> }>()
const queue: (() => void)[] = []
let active = 0

function lookup(title: string) {
  const key = normalize(title)
  const hit = cache.get(key)
  if (hit && hit.until > Date.now()) return hit.result
  const result = new Promise<Candidate[]>((resolve) => {
    const run = async () => {
      active++
      try {
        const res = await request<{ items?: Candidate[] }>(
          '/api/scrape/search?ratings=1&title=' + encodeURIComponent(title), { timeout: 7500 },
        )
        resolve(res.items || [])
      } catch {
        resolve([])
      } finally {
        active--
        queue.shift()?.()
      }
    }
    if (active < 2) void run()
    else queue.push(run)
  })
  if (cache.size >= 256) cache.delete(cache.keys().next().value!)
  cache.set(key, { until: Date.now() + 1800000, result })
  return result
}

export function useRating(getItem: () => VodItem | null, site: () => string, visible = () => true) {
  const store = useAppStore()
  const candidates = ref<Candidate[]>([])
  const title = computed(() => {
    const key = site()
    const item = getItem()
    if (!visible() || !item || !key || key === 'Douban' || key === 'bili' || isIncognito()) return ''
    if (!store.sites.some(s => s.key === key) || isPrivate(key, item.vod_id)) return ''
    const name = item.vod_name?.trim()
    return name && name.length <= 64 && !/[\\/:]|https?:|解说|混剪|一口气看完|预告片/.test(name) ? name : ''
  })
  watch(title, async (name, _, onCleanup) => {
    candidates.value = []
    if (!name) return
    let current = true
    onCleanup(() => { current = false })
    const items = await lookup(name)
    if (current) candidates.value = items
  }, { immediate: true })
  return computed(() => {
    const item = getItem()
    return item ? matchScore(item, candidates.value) || posterBadges(item).score : ''
  })
}
