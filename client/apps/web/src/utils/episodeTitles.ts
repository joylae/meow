import { computed, shallowRef, watch } from 'vue'
import { request } from '@/api'
import type { Episode } from '@/api/types'

const prefix = /^(先导片|序章|第\s*\d+\s*[集期话回]|(?:S\d{1,2})?EP?\d+|P\d+|\d{1,4}(?!\d))(?:\s*[（(【]?([上中下])[）)】]?(?=$|[\s.·:：_-]))?/i
const noise = /(?:^|[\s._\-[【])(?:\d{3,4}p|[48]k|hd|web[- .]?dl|blu[- ]?ray|hevc|[hx]\.?26[45]|aac|\d+fps|\d+(?:\.\d+)?[mgt]b|[a-f\d]{8,})(?=$|[\s._\-\]】])/i

function parseLabel(raw: string, series: string) {
  let text = raw.trim().replace(/^【[^】]+】\s*/, '')
  if (series && text.startsWith(series)) text = text.slice(series.length).replace(/^[\s._·:：-]+/, '')
  const match = text.match(prefix)
  if (!match) return
  const badge = (match[1] + (match[2] || '')).replace(/\s/g, '')
  const rest = text.slice(match[0].length).split(noise)[0].replace(/^[\s._·:：—-]+|[\s._·:：—-]+$/g, '')
  const title = /^(?:\d+|正片|高清|蓝光|国语|中字)$/.test(rest) ? '' : rest
  return { badge, title }
}

export function fileEpisode(name: string, url: string, file: string, series: string): Episode {
  const raw = file.replace(/\.[^.]+$/, '').replace(/^.*?(?=S\d{1,2}E\d+|EP\d+|第\d+[集期话])/i, '')
  const label = parseLabel(raw, series)
  if (!label || !/^第\d+集$/.test(name)) return { name, url }
  const badge = /期|[上中下]$/.test(label.badge) ? label.badge : name
  return { name, url, badge, title: label.title }
}

interface Official {
  kind: 'pilot' | 'main' | 'extra'
  ep: number
  part: string
  label: string
  title: string
}

function keyOf(kind: string, number: number, part: string) {
  return [kind, number, part].join(':')
}

function identify(ep: Episode) {
  const label = ep.badge || ep.name
  const match = label.match(prefix)
  if (!match) return
  const pilot = /^(先导片|序章)/.test(label)
  const number = Number(match[1].match(/\d+$/)?.[0] || match[1].match(/\d+/)?.[0] || 0)
  const part = match[2] || ''
  const kind = pilot ? 'pilot' : 'main'
  return { key: keyOf(kind, number, part), number, part, pilot }
}

function align(source: Episode[], official: Official[]) {
  const regular = official.filter(e => e.kind !== 'extra')
  const structured = regular.some(e => e.kind === 'pilot' || e.part)
  const ids = source.map(identify)
  const simple = ids.every(id => id && !id.pilot && !id.part)
  // 含先导片的列表即使能按数字命中正片，也可能整体偏移。
  const positional = structured && simple
  if (positional && (regular.length !== source.length || !ids.every((id, i) => id?.number === i + 1))) return source
  const byKey = new Map<string, Official | undefined>()
  for (const row of regular) {
    const key = keyOf(row.kind, row.ep, row.part)
    byKey.set(key, byKey.has(key) ? undefined : row)
  }
  return source.map((ep, i) => {
    if (ep.title) return ep
    const id = ids[i]
    const row = positional ? regular[i] : id && byKey.get(id.key)
    if (!row?.title) return ep
    return { ...ep, badge: positional ? row.label : ep.badge || ep.name, title: row.title }
  })
}

export function useEpisodeTitles(
  episodes: () => Episode[],
  name: () => string,
  year: () => string | number | undefined,
) {
  const local = computed(() => episodes().map(ep => {
    if (ep.title || ep.badge) return ep
    const label = parseLabel(ep.name, name())
    return label?.title ? { ...ep, ...label } : ep
  }))
  const matched = shallowRef<Episode[]>()
  watch([local, name, year], async ([source, series, y], _, onCleanup) => {
    matched.value = undefined
    if (!series || !source.length || source.filter(e => e.title).length > source.length / 2
        || !source.some(e => !e.title && identify(e))) return
    let stale = false
    onCleanup(() => { stale = true })
    const q = new URLSearchParams({ name: series, count: String(source.length) })
    if (y) q.set('year', String(y))
    try {
      const result = await request<{ hasTitles: boolean; episodes: Official[] }>('/api/episodes/titles?' + q)
      if (!stale && result.hasTitles) matched.value = align(source, result.episodes)
    } catch {
      // 分集标题不可用时仍可用原集号播放。
    }
  }, { immediate: true })
  return computed(() => matched.value || local.value)
}

export function episodeText(ep: Episode) {
  return ep.title ? (ep.badge || ep.name) + ' · ' + ep.title : ep.name
}
