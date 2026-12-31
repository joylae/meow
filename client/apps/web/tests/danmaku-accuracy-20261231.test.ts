import { describe, expect, it } from 'vitest'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'

/**
 * 2026-12-31 弹幕准确率优化：手动搜索年份小框 + 筛选 + 来源展示 + 后端上下文/评分。
 *
 * 行为断言在 server/host/test-fixtures/DanmakuRankSelfTest.java；
 * 这里锁住前后端接线与界面约定，防止优化项回退。
 */
const REPO = join(__dirname, '..', '..', '..', '..')
const read = (rel: string) => readFileSync(join(REPO, rel), 'utf8')

describe('手动搜索年份小框与刷新', () => {
  const player = read('client/apps/web/src/components/player/VideoPlayer.vue')
  const api = read('client/apps/web/src/api/index.ts')

  it('年份输入框在搜索框左侧，默认取详情年份，支持手动改/清空和校验', () => {
    expect(player).toContain('v-model="dmYear"')
    const form = player.slice(player.indexOf('<form class="flex shrink-0 gap-2"'), player.indexOf('</form>', player.indexOf('<form class="flex shrink-0 gap-2"')))
    const yearIdx = form.indexOf('v-model="dmYear"')
    const keywordIdx = form.indexOf('v-model="dmKeyword"')
    expect(yearIdx).toBeGreaterThan(-1)
    expect(keywordIdx).toBeGreaterThan(yearIdx)
    // 年份框在「片名」输入框左侧
    expect(form.indexOf('v-model="dmYear"')).toBeLessThan(form.indexOf('v-model="dmKeyword"'))
    expect(player).toContain("const dmYear = ref((props.seriesYear || '').trim())")
    expect(player).toContain('onDmYearInput')
    expect(player).toContain('年份请填 4 位数字（如 2026），或清空年份再搜')
    // 关键词改成别的剧时自动年份清空，不把旧年份带过去
    expect(player).toContain("k !== showName.value && k !== dmKeywordAuto")
  })

  it('搜索/刷新分别走普通与 fresh=1，年份不合法不发请求', () => {
    expect(player).toContain('async function runDmSearch(forceFresh = false)')
    expect(player).toContain('@submit.prevent="runDmSearch(false)"')
    expect(player).toContain('@click="runDmSearch(true)"')
    expect(player).toContain('year: yearText || undefined')
    expect(player).toContain('fresh: forceFresh || undefined')
    const i = api.indexOf('export async function searchDanmaku')
    const body = api.slice(i, i + 1400)
    expect(body).toContain("q.set('fresh', '1')")
    expect(body).toContain("q.set('part'")
  })
})

describe('手动搜索结果筛选与来源展示', () => {
  const player = read('client/apps/web/src/components/player/VideoPlayer.vue')

  it('默认只看正片/目标年份，可切换当前集，空筛选有提示', () => {
    expect(player).toContain('const dmOnlyMain = ref(true)')
    expect(player).toContain('const dmOnlyYear = ref(true)')
    expect(player).toContain('const dmOnlyCurrentEp = ref(false)')
    expect(player).toContain("arr = arr.filter((r) => !r.derivative)")
    expect(player).toContain("arr = arr.filter((r) => !r.year || r.year === dmTargetYear.value)")
    expect(player).toContain('arr = arr.filter((r) => candidateEpNo(r) === ep)')
    expect(player).toContain('只看正片')
    expect(player).toContain('只看当前集')
    expect(player).toContain('当前筛选下没有候选，试试关闭上方筛选或切换来源')
  })

  it('来源胶囊保持原设计：不新增全部直连/全部聚合，0 条固定平台灰显', () => {
    expect(player).not.toContain('全部直连')
    expect(player).not.toContain('全部聚合')
    expect(player).not.toContain('dmDirectTotal')
    expect(player).not.toContain('dmAggTotal')
    expect(player).not.toContain('.filter((s) => s.total > 0)')
    expect(player).toContain('固定胶囊但本次无数据：灰显')
  })

  it('聚合胶囊不用 Tailwind 默认 oklch 变量，老 TV WebView 选中不再黑字无底', () => {
    expect(player).not.toContain('bg-violet-400')
    expect(player).not.toContain('text-violet-300')
    expect(player).not.toContain('ring-violet-300')
    expect(player).toContain('bg-[#7c3aed]')
    expect(player).toContain('text-white')
    expect(player).toContain('text-[#c4b5fd]')
  })

  it('结果行来源徽标拆成通道徽标 + 平台徽标', () => {
    expect(player).toContain("{{ viaOf(r) === 'direct' ? '手动直连' : '聚合站' }}")
    expect(player).toContain('{{ sourceOf(r) }}')
  })
})

describe('后端统一候选评分/缓存上下文/可观测性接线', () => {
  const server = read('server/host/src/shared/ApiServer.java')
  const rank = read('server/host/src/shared/core/DanmakuRank.java')

  it('统一评分器在 core.DanmakuRank，自动/手动共用', () => {
    expect(rank).toContain('public static int scoreSeries(')
    expect(rank).toContain('public static boolean isDerivativeCandidate(String queryTitle')
    expect(server).toContain('core.DanmakuRank.scoreSeries(clean, series, cy, 0, wantEp')
    expect(server).toContain('core.DanmakuRank.scoreSeries(clean, rawTitle, gotYear')
    expect(server).toContain('core.DanmakuRank.scoreSeries(clean, title, cy, 0, ep')
  })

  it('自动缓存键带年份/分段/prefer/配置指纹，主请求与预取共用 dmCacheKey', () => {
    expect(server).toContain('private static String dmCacheKey(')
    expect(server).toContain('danmakuConfigFp()')
    expect(server).toContain('String cacheKey = dmCacheKey(clean, ep, year, part, prefer);')
    expect(server).toContain('String cacheKey = dmCacheKey(clean, ep, year, part, null);')
    expect(server).toContain('dmCacheKey(clean, epNo, year, dmPart, prefer)')
  })

  it('自动竞争先比候选匹配分再比完整度，后台补全也用同一判据', () => {
    expect(server).toContain('private static boolean dmResultBetter(')
    expect(server).toContain('if (dmResultBetter(r.pick, cnt, best == null ? null : best.pick, bestCount))')
    expect(server).toContain('dmResultBetter(cand.pick, cn, curPick, cur)')
    expect(server).toContain('DANMAKU_PICK_CACHE')
  })

  it('普通直取不再有 50 条门槛，直接与标题链竞争；B 站/自家 XML 提前返回', () => {
    expect(server).not.toContain('boolean lowDirect =')
    expect(server).toContain('dmResultBetter(fbPick, fbCount, directPick, directCount)')
    expect(server).toContain('boolean searchBetter = fbCount > 0 && (directCount <= 0')
    const i = server.indexOf('private static void handleDanmakuDirect')
    const body = server.slice(i, i + 5000)
    expect(body).toContain('direct.startsWith("/api/bili/")')
    expect(body).toContain('extractSelfDanmakuId(direct)')
  })

  it('手动搜索聚合透传 year/episode/part 并短窗口合并多 host', () => {
    expect(server).toContain('pollAggregators(searchHosts, clean, 4_000, wantYear, wantEp,')
    expect(server).toContain('searchAggregator(h, clean, perHost, year, episode, part)')
    expect(server).toContain('mergeUntil = System.currentTimeMillis() + 350L')
    expect(server).toContain('String epArg = episode > 0 ? String.valueOf(episode) : "1";')
    expect(server).toContain('if (year > 0) u += "&year=" + year;')
  })

  it('响应头输出选中候选的匹配分/标题/年份，便于诊断', () => {
    expect(server).toContain('X-Danmaku-Pick')
    expect(server).toContain('X-Danmaku-Match')
    expect(server).toContain('"t=" + urlEnc(mainPick.title)')
    // 跨端 WebView（如 TV 的 meow.local → 127.0.0.1:9978）也必须能读到新头
    expect(server).toContain('X-Danmaku-Params,X-Danmaku-Pick,')
  })
})
