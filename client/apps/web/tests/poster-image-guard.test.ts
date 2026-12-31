import { describe, expect, it } from 'vitest'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'

/**
 * 海报空图/占位图防护（2026-12-27）：
 *  - 上游 200 但 body 为空、HTML 错误页、4x8/1x1 透明占位图 → 502 no-store，不落盘不缓存
 *  - 旧缓存里的坏图读取时自动丢弃并回源
 *  - 前端重试带 _r，后端必须真正回源而不是被 60 秒失败短缓存挡掉
 *  - 网络抖动时前端自动重试一次，仍失败才显示“点击重试”
 */
const REPO = join(__dirname, '..', '..', '..', '..')

function read(...parts: string[]): string {
  return readFileSync(join(REPO, ...parts), 'utf8').replace(/\r\n/g, '\n')
}

const api = read('server', 'host', 'src', 'shared', 'ApiServer.java')
const store = read('server', 'host', 'src', 'shared', 'core', 'PosterStore.java')
const posterImage = read('client', 'apps', 'web', 'src', 'components', 'common', 'PosterImage.vue')
const posterCard = read('client', 'apps', 'web', 'src', 'components', 'common', 'PosterCard.vue')
const urlSafety = read('server', 'host', 'src', 'shared', 'core', 'UrlSafety.java')
const ci = read('.github', 'workflows', 'ci.yml')

describe('海报空图不缓存', () => {
  it('后端拒绝空响应 / 无效内容 / 过小占位图，并按 no-store 返回 502', () => {
    expect(api).toContain('if (data == null || data.length == 0)')
    expect(api).toContain('upstream empty image')
    expect(api).toContain('if (real == null || !core.PosterStore.isUsableImage(data))')
    expect(api).toContain('upstream image unusable')
    expect(api).not.toContain('? (upstreamCt == null ? "image/jpeg" : upstreamCt)')
    expect(api).toContain('sendJson(ex, 502, "{\\"code\\":-1,\\"msg\\":\\"upstream image unusable\\"}")')
  })

  it('PosterStore 校验图片有效性，拒绝写入并清理旧坏缓存', () => {
    expect(store).toContain('MIN_POSTER_EDGE = 16')
    expect(store).toContain('public static boolean isUsableImage(byte[] d)')
    expect(store).toContain('if (data.length > MAX_ONE || !isUsableImage(data)) return false')
    expect(store).toContain('drop unusable cached poster')
    expect(store).toContain('Files.deleteIfExists(p)')
  })

  it('点击重试带 _r 必须绕过后端 60 秒失败短缓存并真正回源', () => {
    expect(api).toContain('boolean manualRetry = q.containsKey("_r")')
    expect(api).toContain('if (!manualRetry && imageRecentlyFailed(realUrl))')
  })

  it('前端网络抖动自动重试一次，仍失败才展示点击重试', () => {
    expect(posterImage).toContain('let autoRetried = false')
    expect(posterImage).toContain('function bustCache(base: string)')
    expect(posterImage).toContain('if (!autoRetried && sourceUrl.value)')
    expect(posterImage).toContain('url.value = bustCache(resolve(sourceUrl.value))')
  })

  it('CI 接入海报空图回归自测', () => {
    expect(ci).toContain('PosterImageGuardSelfTest')
  })
})

describe('海报获取稳定性根因防护', () => {
  it('图片代理安全跟随重定向，并逐跳校验目标', () => {
    expect(api).toContain('code == 301 || code == 302 || code == 303 || code == 307 || code == 308')
    expect(api).toContain('imageRedirectAllowed(realUrl, next)')
    expect(api).toContain('private static boolean imageRedirectAllowed')
    expect(api).toContain('IMAGE_REDIRECT_MAX = 3')
    expect(api).toContain('too many redirects')
  })

  it('只解析 @Referer/@User-Agent 尾巴，保留 URL 自身合法的 @', () => {
    expect(api).toContain('private static int imageHeaderMarker')
    expect(api).toContain('for (String marker : new String[]{"@referer=", "@user-agent=", "@accept=", "@meow-image-decrypt="})')
    expect(api).toContain('lower.indexOf(marker)')
    expect(api).not.toContain("int at = raw.indexOf('@')")
  })

  it('清洗协议相对 / 转义斜杠 / HTML 实体，并补齐常见图床 Referer', () => {
    expect(api).toContain('private static String normalizeImageUrl')
    expect(api).toContain('if (s.startsWith("//")) s = "https:" + s;')
    expect(api).toContain('replace("\\\\/", "/")')
    expect(api).toContain('replace("&amp;", "&")')
    expect(api).toContain('hostIs(h, "netease.com")')
    expect(api).toContain('h.contains("miguvideo.com")')
  })

  it('请求图片时声明 identity 编码，避免 gzip 响应导致魔数嗅探失败', () => {
    expect(api).toContain('setRequestProperty("Accept-Encoding", "identity")')
  })

  it('读 body 断流/超时收敛为 502 no-store，而不是 500', () => {
    expect(api).toContain('图片读取失败')
    expect(api).toContain('catch (IOException e)')
  })

  it('开启出站代理时 multi-IP 直连必须让位，图片同样走代理', () => {
    expect(urlSafety).toContain('if (!safeDnsEnabled() || Outbound.enabled()) return out;')
  })

  it('海报悬停层保持半透明，不拦截点击重试，失败时隐藏遮罩', () => {
    expect(posterCard).toContain('pointer-events-none absolute inset-0 grid place-items-center bg-black/20 zoom-fade')
    expect(posterCard).toContain('v-if="!posterFailed"')
    const library = read('client', 'apps', 'web', 'src', 'views', 'LibraryView.vue')
    expect(library).not.toMatch(/inset-0 grid place-items-center bg-field (zoom-fade|opacity-0)/)
  })

  it('TV 重试/刷新胶囊不占遥控焦点（走菜单键动作），点击不会冒泡打开详情', () => {
    expect(posterImage).toContain("import { isTvShell } from '@/compat/shell'")
    expect(posterImage).toContain('v-if="tvShell && (failed || retrying || refreshing || (!url && effectiveCanRefresh))"')
    expect(posterImage).toContain('data-poster-retry')
    expect(posterImage).toContain('data-poster-refresh')
    expect(posterImage).toContain('data-tv-skip')
    expect(posterImage).not.toContain('tabindex="0"')
    expect(posterImage).toContain('pointer-events-auto')
    expect(posterImage).toContain('@click.stop="onPillClick($event)"')
  })

  it('PosterImage 有加载超时兜底，且与后端总预算对齐', () => {
    expect(posterImage).toContain('LOAD_TIMEOUT_MS = 35_000')
    expect(posterImage).toContain('IntersectionObserver')
    expect(api).toContain('IMAGE_TOTAL_DEADLINE_MS = 30_000L')
  })
})