import { beforeEach, describe, expect, it } from 'vitest'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import {
  clearPrivacyPin,
  isPrivate,
  lockPrivacy,
  privacyPinSet,
  resetPrivacy,
  setPrivacyPin,
  togglePrivate,
} from '@/stores/privacy'

const WEB_SRC = join(__dirname, '..', 'src')

beforeEach(() => {
  clearPrivacyPin()
  localStorage.clear()
  sessionStorage.clear()
})

describe('PC 体验补全（2026-12-29）', () => {
  it('忘记 PIN / 重置会清除 PIN 与私密标记，条目回到普通列表', async () => {
    await setPrivacyPin('1234')
    togglePrivate('s', '1', true)
    expect(isPrivate('s', '1')).toBe(true)
    lockPrivacy()
    resetPrivacy()
    expect(privacyPinSet.value).toBe(false)
    expect(isPrivate('s', '1')).toBe(false)
    expect(localStorage.getItem('meow.privacy.flags')).toBeNull()
  })

  it('忘记 PIN：重置前永久删除私密收藏与私密历史（只删本机）', async () => {
    const { listFavorites, toggleFavorite } = await import('@/stores/favorites')
    const { listHistory, pushHistory } = await import('@/stores/history')
    const { resetPrivacyAndPurge } = await import('@/stores/privacyPurge')
    await setPrivacyPin('1234')
    toggleFavorite({ site: 's', vod_id: '1', vod_name: '私密片', vod_pic: '', vod_remarks: '' })
    pushHistory({ site: 's', vod_id: '1', vod_name: '私密片' })
    togglePrivate('s', '1', true)
    expect(listFavorites()).toHaveLength(1)
    expect(listHistory()).toHaveLength(1)
    const n = resetPrivacyAndPurge()
    expect(n).toBe(1)
    expect(listFavorites()).toHaveLength(0)
    expect(listHistory()).toHaveLength(0)
    expect(privacyPinSet.value).toBe(false)
    expect(isPrivate('s', '1')).toBe(false)
  })

  it('首页续播排除私密记录；收藏/历史卡片可直接设为私密（PC/触屏/TV 菜单）', () => {
    const home = readFileSync(join(WEB_SRC, 'views', 'HomeView.vue'), 'utf8')
    expect(home).toContain('!isPrivate(h.site, h.vod_id)')
    expect(home).toContain("addEventListener('meow:privacy-changed', refreshResume)")
    for (const f of ['FavoritesView.vue', 'HistoryView.vue']) {
      const s = readFileSync(join(WEB_SRC, 'views', f), 'utf8')
      expect(s).toContain('function makePrivate')
      expect(s).toContain('设为私密')
      expect(s).toContain("label: '设为私密'")
      expect(s).toContain('@click.stop="makePrivate(it)"')
      expect(s).toContain("showToast('已移入私密空间')")
      expect(s).toContain('v-if="privacyPinSet"')
      expect(s).toContain("router.push({ name: 'privateSpace' })")
      expect(s).toContain('已设为私密')
      expect(s).toContain('data-tv-skip')
      expect(s.indexOf('data-tv-skip')).toBeLessThan(s.indexOf('@click.stop="makePrivate(it)"'))
    }
    const pv = readFileSync(join(WEB_SRC, 'views', 'PrivateView.vue'), 'utf8')
    expect(pv).toContain('resetPrivacyAndPurge()')
    expect(pv).toContain('永久删除本机私密收藏与私密历史')
  })

  it('老板键设置页显示可读按键、支持按键录入并保留手动输入兜底', () => {
    const s = readFileSync(join(WEB_SRC, 'views', 'SettingsView.vue'), 'utf8')
    expect(s).toContain('onBossKeyCapture')
    expect(s).toContain('bossManual ? \'按键录入\' : \'手动输入\'')
    expect(s).toContain('点击后按下组合键')
    expect(s).not.toContain('placeholder="CommandOrControl+Alt+B"')
    expect(s).toContain('选择程序…')
    expect(s).toContain('用系统默认')
  })

  it('小窗隐藏返回键与左上红绿灯，顶栏给退出小窗预留右侧空间', () => {
    const player = readFileSync(join(WEB_SRC, 'components', 'player', 'VideoPlayer.vue'), 'utf8')
    expect(player).toContain('v-if="showBackButton"')
    expect(player).toContain('v-show="!miniMode"')
    expect(player).toContain("padding: '0.5rem 6rem 0.5rem 0.75rem'")
    expect(player).toContain('v-if="canCast"')
    expect(player).toContain("prefs.timeBadgeMode !== 'off' && !miniMode")
    expect(player).toContain("dmHeat && !miniMode")
    expect(player).toContain('if (isIosShell() && Date.now() < overlayGuardUntil)')
    expect(player).toContain('if (isIosShell() && userPausedAt && Date.now() - userPausedAt < 900)')
    const chrome = readFileSync(join(WEB_SRC, 'components', 'layout', 'DesktopTopChrome.vue'), 'utf8')
    expect(chrome).toContain("html[data-mini='1'] .desktop-top-chrome-winctl")
  })

  it('私密空间使用与片库/收藏一致的卡片海报布局', () => {
    const s = readFileSync(join(WEB_SRC, 'views', 'PrivateView.vue'), 'utf8')
    expect(s).toContain('class="poster-grid mt-4"')
    expect(s).toContain('colsStyle(cols)')
    expect(s).toContain('aspect-[2/3]')
    expect(s).not.toContain('class="aspect-[2/3] w-12')
    expect(s).toContain('data-poster-card-action')
    expect(s).toContain('registerTvMenuHandler')
    expect(s).toContain("label: '继续播放'")
    expect(s).toContain('function openHistory(')
  })

  it('修改/清除 PIN 收进标题栏按钮并用弹框显示', () => {
    const s = readFileSync(join(WEB_SRC, 'views', 'PrivateView.vue'), 'utf8')
    expect(s).toContain('@click="openPinDialog"')
    expect(s).toContain('修改 / 清除 PIN')
    expect(s).toContain('pinDialogOpen')
    expect(s).not.toContain('<details')
    expect(s.indexOf('@click="openPinDialog"')).toBeLessThan(s.indexOf('@click="onLock"'))
    expect(s).toContain('data-tv-scope')
    expect(s).toContain('data-tv-first')
    expect(s).toContain('glass-dialog')
    expect(s).not.toContain('surface-1 w-full max-w-md rounded-panel p-4 text-sm shadow-2xl')
    expect(s).toContain('__meowTvPageBack')
    expect(s).toContain('handleTvBackHere')
  })

  it('快捷键说明修正触屏过期文案', () => {
    const player = readFileSync(join(WEB_SRC, 'components', 'player', 'VideoPlayer.vue'), 'utf8')
    expect(player).toContain('鼠标：全屏；触屏：播放 / 暂停')
    expect(player).toContain('长按左/右区')
    expect(player).not.toContain('双击左/右半')
    expect(player).not.toContain('双击中间区域')
  })

  it('私密空间锁屏页提供忘记 PIN 入口', () => {
    const s = readFileSync(join(WEB_SRC, 'views', 'PrivateView.vue'), 'utf8')
    expect(s).toContain('@click="forgotPin"')
    expect(s).toContain('忘记 PIN？')
    expect(s).toContain('resetPrivacy()')
  })
})