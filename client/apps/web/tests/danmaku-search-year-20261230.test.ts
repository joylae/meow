import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { describe, expect, it } from 'vitest'

/**
 * 2026-12-30《新聊斋》手动搜索弹幕回归。
 *
 * 背景：PC 端播 2026 版《新聊斋》第 8 集时，手动搜「新聊斋」搜不到；
 * 根因是聚合站候选名 `… - 【qq】 08:素秋(二)` 未被解析成第 8 集（全落 9999），
 * 再被 `平台|9999|分段` 去重折叠成 1 条。此外手动搜索不带年份，
 * 同名 2005 版候选混在前面。
 *
 * 行为断言在 server/host/test-fixtures/DanmakuSearchFallbackSelfTest.java；
 * 这里锁住前后端接线，防止再次丢掉年份/集数上下文。
 */
const REPO = join(__dirname, '..', '..', '..', '..')
const read = (rel: string) => readFileSync(join(REPO, rel), 'utf8')

describe('手动搜索透传年份/集数', () => {
  const api = read('client/apps/web/src/api/index.ts')
  const player = read('client/apps/web/src/components/player/VideoPlayer.vue')
  const playView = read('client/apps/web/src/views/PlayView.vue')

  it('searchDanmaku 支持 year/episode/fresh/part 并写进查询串', () => {
    const i = api.indexOf('export async function searchDanmaku')
    expect(i).toBeGreaterThan(-1)
    const body = api.slice(i, i + 1400)
    expect(body).toContain('year?: string | number')
    expect(body).toContain('episode?: string | number')
    expect(body).toContain('fresh?: boolean')
    expect(body).toContain('part?: string')
    expect(body).toContain("q.set('year'")
    expect(body).toContain("q.set('episode'")
    expect(body).toContain("q.set('fresh', '1')")
  })

  it('播放器手动搜索带上年份小框、当前集号与强制刷新', () => {
    expect(player).toContain('seriesYear?: string')
    expect(player).toContain('v-model="dmYear"')
    expect(player).toContain("const dmYear = ref((props.seriesYear || '').trim())")
    const i = player.indexOf('const r = await searchDanmaku(k')
    expect(i).toBeGreaterThan(-1)
    const call = player.slice(i, i + 420)
    expect(call).toContain('year: yearText || undefined')
    expect(call).toContain('episode: currentEpNo() || episodeFromTitle()')
    expect(call).toContain('fresh: forceFresh || undefined')
  })

  it('播放页把详情年份传给播放器', () => {
    expect(playView).toContain(':series-year="titleYear || cachedYear"')
  })
})

describe('后端修复点钉住', () => {
  const server = read('server/host/src/shared/ApiServer.java')

  it('Fongmi 候选名解析复用自动选集解析器', () => {
    const i = server.indexOf('private static int parseEpisodeFromName')
    const body = server.slice(i, i + 1400)
    expect(body).toContain('fongmiCandidateEpisodeNo(name)')
    expect(server).toContain('stripFongmiLabelPrefix')
  })

  it('腾讯 cid（mzc 前缀）不再当成 vid，候选带当前集号', () => {
    const i = server.indexOf('private static boolean looksLikeTencentVid')
    const body = server.slice(i, i + 900)
    expect(body).toContain('startsWith("mzc")')
    const li = server.indexOf('private static String loadDanmakuById')
    expect(li).toBeGreaterThan(-1)
    const load = server.slice(li, li + 1800)
    expect(load).toContain('fetchTencentByCid(key, ep)')
    expect(load).toContain('countTags(alt) > 0')
    const ti = server.indexOf('private static List<JSONObject> searchTencent(String clean, int wantEp')
    expect(ti).toBeGreaterThan(-1)
    const tx = server.slice(ti, ti + 9000)
    expect(tx).toContain('int candEp = wantEp > 0 ? wantEp : 1;')
    expect(tx).toContain('"tencent:" + cid + ":" + candEp')
    expect(tx).toContain('.put("episode", candEp)')
  })
})
