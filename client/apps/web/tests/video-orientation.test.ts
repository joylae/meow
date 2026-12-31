import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'
import {
  hongguoOrientationFromPlayUrl,
  orientationFromSize,
  resolvePlayOrientation,
} from '../src/utils/videoOrientation'

const playView = readFileSync(resolve(process.cwd(), 'src/views/PlayView.vue'), 'utf8')
const player = readFileSync(resolve(process.cwd(), 'src/components/player/VideoPlayer.vue'), 'utf8')

describe('视频源方向判定', () => {
  it('B 站宽高：高大于宽=竖屏，其余横屏，缺失/非法返回 null', () => {
    expect(orientationFromSize(720, 1280)).toBe('portrait')
    expect(orientationFromSize('720', '1280')).toBe('portrait')
    expect(orientationFromSize(1920, 1080)).toBe('landscape')
    expect(orientationFromSize(1080, 1080)).toBe('landscape')
    expect(orientationFromSize(0, 1280)).toBeNull()
    expect(orientationFromSize(undefined, 1280)).toBeNull()
    expect(orientationFromSize(null, null)).toBeNull()
  })

  it('红果：只认 /hongguo/stream 的 vertical=1/0，兼容 proxy 包装', () => {
    expect(hongguoOrientationFromPlayUrl('http://127.0.0.1:9978/hongguo/stream?vid=1&vertical=1')).toBe('portrait')
    expect(hongguoOrientationFromPlayUrl('http://127.0.0.1:9978/hongguo/stream?vid=1&vertical=0')).toBe('landscape')
    const target = encodeURIComponent('http://127.0.0.1:9978/hongguo/stream?vid=1&vertical=1')
    expect(hongguoOrientationFromPlayUrl(`http://127.0.0.1:9978/api/proxy/stream?url=${target}`)).toBe('portrait')
  })

  it('红果：非红果路径/缺参数返回 null，不误伤其他源', () => {
    expect(hongguoOrientationFromPlayUrl('https://example.com/video.mp4?vertical=1')).toBeNull()
    expect(hongguoOrientationFromPlayUrl('http://127.0.0.1:9978/hongguo/stream?vid=1')).toBeNull()
    expect(hongguoOrientationFromPlayUrl('')).toBeNull()
    expect(hongguoOrientationFromPlayUrl(null)).toBeNull()
  })

  it('resolvePlayOrientation：B 站看宽高，红果按 URL 兜底，未知源返回 null', () => {
    expect(resolvePlayOrientation({ isBili: true, isHongguo: false, width: 360, height: 640 })).toBe('portrait')
    expect(resolvePlayOrientation({ isBili: true, isHongguo: false, width: 1920, height: 1080 })).toBe('landscape')
    expect(resolvePlayOrientation({ isBili: true, isHongguo: false })).toBeNull()
    expect(resolvePlayOrientation({
      isBili: false,
      isHongguo: true,
      urls: ['http://127.0.0.1:9978/hongguo/stream?vid=1&vertical=1'],
    })).toBe('portrait')
    expect(resolvePlayOrientation({
      isBili: false,
      isHongguo: true,
      urls: ['http://127.0.0.1:9978/hongguo/stream?vid=1&vertical=0'],
    })).toBe('landscape')
    expect(resolvePlayOrientation({
      isBili: false,
      isHongguo: true,
      urls: ['http://127.0.0.1:9978/hongguo/stream?vid=1'],
    })).toBeNull()
    expect(resolvePlayOrientation({
      isBili: false,
      isHongguo: false,
      urls: ['http://127.0.0.1:9978/hongguo/stream?vid=1&vertical=1'],
    })).toBeNull()
  })

  it('播放页接线：B 站宽高/红果 vertical 透传为 orientation-hint，预取也保留宽高', () => {
    expect(playView).toContain(':orientation-hint="videoOrientationHint || \'\'"')
    expect(playView).toContain('resolvePlayOrientation({')
    expect(playView).toContain('width: play.value?.width')
    expect(playView).toContain('height: play.value?.height')
    expect(playView).toMatch(/putPlayPrefetch\(key,\s*\{[\s\S]*?width:\s*r\.width,[\s\S]*?height:\s*r\.height/)
    expect(playView).toMatch(/danmaku:\s*hit\.danmaku,\s*width:\s*hit\.width,\s*height:\s*hit\.height/)
    expect(player).toContain("orientationHint?: 'portrait' | 'landscape' | ''")
    expect(player).toMatch(/async function tryLandscape\(\)\s*\{\s*if \(isPortraitPlayback\.value\) return/)
  })

  it('相关推荐站内换片不闪首页，SVG/SPA 重建时仍带横屏归属', () => {
    expect(player).toContain('function restorePlaybackShellOrientation()')
    expect(player).toMatch(/function onPageHide\(e: PageTransitionEvent\)\s*\{[\s\S]*?__meowBiliRelatedNav[\s\S]*?restorePlaybackShellOrientation\(\)/)
    expect(player).toContain('if (webVod && !e.persisted) stopPlayback()')
    expect(player).toContain('CARRY_LANDSCAPE_KEY')
    expect(playView).toContain('__meowBiliRelatedNav')
    expect(playView).toContain('bili_related: String(Date.now())')
    const app = readFileSync(resolve(process.cwd(), 'src/App.vue'), 'utf8')
    expect(app).toContain("route.name === 'play' && route.query.bili_related")
  })
})