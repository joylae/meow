import { describe, expect, it, afterEach } from 'vitest'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { nextTick } from 'vue'
import { mount, type VueWrapper } from '@vue/test-utils'
import ShellStatusBar from '../src/components/layout/ShellStatusBar.vue'

const ROOT = join(__dirname, '..', '..', '..', '..')
const read = (...p: string[]) => readFileSync(join(ROOT, ...p), 'utf8')

describe('播放器右上角信息与底部迷你进度条（2026-12-31）', () => {
  const player = read('client', 'apps', 'web', 'src', 'components', 'player', 'VideoPlayer.vue')
  const settings = read('client', 'apps', 'web', 'src', 'views', 'SettingsView.vue')

  it('右上角信息支持时间/进度/进度+整点时间/关闭，默认时间', () => {
    expect(settings).toContain("value: 'clock', label: '时间'")
    expect(settings).toContain("value: 'progress', label: '进度'")
    expect(settings).toContain("value: 'both', label: '进度+整点时间'")
    expect(settings).toContain("value: 'off', label: '关闭'")
    expect(settings).toContain(':model-value="prefs.timeBadgeMode"')
    expect(player).toContain("prefs.timeBadgeMode !== 'off' && !miniMode")
    expect(player).toContain('timeBadgeShowProgress')
    expect(player).toContain('timeBadgeShowClock')
    expect(player).not.toContain('prefs.showTimeBadge')
  })

  it('底部迷你进度条由设置控制，默认值在 prefs 中为开', () => {
    const prefs = read('client', 'apps', 'web', 'src', 'stores', 'prefs.ts')
    expect(prefs).toContain('showMiniProgress: true')
    expect(prefs).toContain("timeBadgeMode: 'clock'")
    expect(player).toContain('prefs.showMiniProgress || tvSeekLive')
  })
})

describe('竖屏移动端顶部时间与电量', () => {
  const status = read('client', 'apps', 'web', 'src', 'components', 'layout', 'ShellStatusBar.vue')
  const header = read('client', 'apps', 'web', 'src', 'components', 'layout', 'AppHeader.vue')

  it('AppHeader 接入状态栏组件，仅在 ios/tv 壳显示', () => {
    expect(header).toContain("import ShellStatusBar from './ShellStatusBar.vue'")
    expect(header).toContain('<ShellStatusBar />')
    expect(status).toContain("shell === 'ios' || shell === 'tv'")
    expect(status).toContain('timeText')
    expect(status).toContain('batteryLevel')
  })

  it('使用壳留下的安全区高度，不额外占用顶栏高度', () => {
    expect(status).toContain("html[data-shell='ios'] .shell-status-bar")
    expect(status).toContain('height: env(safe-area-inset-top)')
    expect(status).toContain("html[data-shell='tv'] .shell-status-bar")
    expect(status).toContain('height: var(--meow-safe-top, 0px)')
    expect(status).toContain('@media (orientation: portrait)')
  })

  it('TV / iOS 原生桥都提供电量读取', () => {
    const tv = read(
      'client',
      'apps',
      'tv',
      'app',
      'src',
      'main',
      'java',
      'com',
      'meow',
      'tv',
      'TvBridge.java',
    )
    expect(tv).toContain('public String batteryInfo()')
    expect(tv).toContain('ACTION_BATTERY_CHANGED')
    expect(status).toContain('meowTv.batteryInfo')

    const boot = read('client', 'apps', 'ios', 'Meow', 'Bootstrap.swift')
    expect(boot).toContain('window.meowIos.getBattery')
    const webview = read('client', 'apps', 'ios', 'Meow', 'WebView.swift')
    expect(webview).toContain('case "battery":')
    expect(webview).toContain('window.__meowShellBattery')
    expect(status).toContain('meowIos.getBattery')
  })
})

describe('ShellStatusBar 组件行为', () => {
  let wrapper: VueWrapper | undefined
  afterEach(() => {
    wrapper?.unmount()
    wrapper = undefined
    delete document.documentElement.dataset.shell
    delete (window as unknown as Record<string, unknown>).meowTv
    delete (window as unknown as Record<string, unknown>).meowIos
    delete (window as unknown as Record<string, unknown>).__meowShellBattery
  })

  it('TV 壳显示时间与原生桥电量', async () => {
    document.documentElement.dataset.shell = 'tv'
    ;(window as unknown as Record<string, unknown>).meowTv = {
      batteryInfo: () => JSON.stringify({ level: 87, charging: false }),
    }
    wrapper = mount(ShellStatusBar)
    await nextTick()
    expect(wrapper.text()).toMatch(/\d{2}:\d{2}/)
    expect(wrapper.text()).toContain('87%')
    expect(wrapper.find('.shell-status-battery').exists()).toBe(true)
  })

  it('iOS 壳通过 getBattery 回调更新电量与充电态', async () => {
    document.documentElement.dataset.shell = 'ios'
    let asked = false
    ;(window as unknown as Record<string, unknown>).meowIos = {
      getBattery: () => {
        asked = true
      },
    }
    wrapper = mount(ShellStatusBar)
    await nextTick()
    expect(asked).toBe(true)
    const cb = (window as unknown as Record<string, unknown>).__meowShellBattery as (
      level: number,
      charging: boolean,
    ) => void
    expect(typeof cb).toBe('function')
    cb(42, true)
    await nextTick()
    expect(wrapper.text()).toContain('42%')
    expect(wrapper.find('.shell-status-battery').classes()).toContain('is-charging')
  })

  it('Web 壳不渲染该状态栏', () => {
    document.documentElement.dataset.shell = 'web'
    wrapper = mount(ShellStatusBar)
    expect(wrapper.find('.shell-status-bar').exists()).toBe(false)
  })
})
