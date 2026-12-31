import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { describe, expect, it } from 'vitest'

const REPO = join(__dirname, '..', '..', '..', '..')
const readRepo = (rel: string) => readFileSync(join(REPO, rel), 'utf8')
const server = readRepo('server/host/src/shared/ApiServer.java')
const webApi = readRepo('client/apps/web/src/api/index.ts')
const play = readRepo('client/apps/web/src/views/PlayView.vue')
const detail = readRepo('client/apps/web/src/views/DetailView.vue')

function region(src: string, marker: string, len = 3000): string {
  const i = src.indexOf(marker)
  expect(i).toBeGreaterThan(-1)
  return src.slice(i, i + len)
}

describe('弹幕稳定性优化（2026-12-31）', () => {
  it('聚合 host 探测走独立后台池，不再与官方慢请求争 POOL', () => {
    expect(server).toContain('DM_BG_POOL')
    const body = region(server, 'private static List<JSONObject> pollAggregators(String[] hosts, String clean, int timeout,', 1800)
    expect(body).toContain('new java.util.concurrent.ExecutorCompletionService<>(DM_BG_POOL)')
    expect(body).not.toContain('ExecutorCompletionService<>(POOL)')
  })

  it('腾讯自动链：360 冷查与腾讯搜索并行，慢 360 不再独占首屏', () => {
    const body = region(server, 'private static String fetchDanmakuFromTencent(String clean, int ep, int year, DmPick pick)', 5200)
    expect(body).toContain('isTencentAutoEnabled')
    expect(body).toContain('DM_BG_POOL.submit')
    expect(body).toContain('fetchTencentByVid360')
    expect(body).toContain('fetchTencentBySearch')
    expect(body).toContain('S360_CACHE.get')
    expect(body).toContain('long graceMs = searchN >= 5_000 ? 800L : 3_500L')
    expect(body).toContain('f360.get(graceMs, TimeUnit.MILLISECONDS)')
    expect(server).toContain('private static String fetchTencentBySearch')
  })

  it('预取透传 prefer：后端预取键与 fetchDanmakuAuto 都用同一个 prefer', () => {
    const handler = region(server, 'private static void handleDanmakuPrefetch', 7600)
    expect(handler).toContain('final String prefPref = q.getOrDefault("prefer", "").trim()')
    expect(handler).toContain('fetchDanmakuAutoPrefetch(clean, ep, year, dmPart, prefPref)')
    const helper = region(server, 'private static String fetchDanmakuAutoPrefetch(String clean, int ep, int year, String part,', 1000)
    expect(helper).toContain('String cacheKey = dmCacheKey(clean, ep, year, part, prefer)')
    expect(helper).toContain('fetchDanmakuAuto(clean, ep, null, false, prefer, year, part)')
  })

  it('预取调用方透传本剧手选平台（API + 播放页 + 详情页）', () => {
    const apiBody = region(webApi, 'export function prefetchDanmaku', 1800)
    expect(apiBody).toContain('prefer?: string')
    expect(apiBody).toContain("params.set('prefer', opts.prefer)")
    expect(webApi).toContain('export function readDmSeriesPrefSource')
    expect(webApi).toContain('meow.dm.sourcePref:')
    expect(play).toContain('prefetchDanmaku(displayTitle(), next.name, titleYear, {\n    prefer: readDmSeriesPrefSource(site, vodId),')
    expect(play).toContain('prefer: readDmSeriesPrefSource(site, vodId),')
    expect(detail).toContain('const { site, vod_id: vid } = playTarget.value')
    expect(detail).toContain('const dmPref = readDmSeriesPrefSource(site, vid)')
    expect(detail).toContain('prefetchDanmaku(name, first.name, year, { prefer: dmPref })')
  })
})
