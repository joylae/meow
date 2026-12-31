import { startPrefsSync } from '@/stores/prefsSync'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { expect, it, vi } from 'vitest'
import { getPrefs, savePrefs } from '@/stores/prefs'
import { fetchStatePrefs, pushStatePrefs, SYNCED_PREF_KEYS } from '@/api'

it('本地编辑只发送改动项，应用云端设置不回写', () => {
  const listener = vi.fn()
  window.addEventListener('meow:prefs-patch', listener)
  try {
    savePrefs({ danmakuBlock: '测试', danmakuTypes: 'scroll,top' }, { external: true })
    expect(listener).not.toHaveBeenCalled()
    savePrefs({ rate: 1.25 }, { silent: true })
    expect(listener.mock.calls[0][0].detail).toEqual({ rate: 1.25 })
  } finally {
    window.removeEventListener('meow:prefs-patch', listener)
  }
})

it('只扩展观看偏好，设备音量和凭据保持本地', () => {
  for (const key of ['showMiniProgress', 'timeBadgeMode', 'rate', 'videoFit', 'skipMiddle', 'danmakuBlock', 'danmakuTypes', 'biliDmHideLong']) {
    expect(SYNCED_PREF_KEYS).toContain(key)
  }
  expect(SYNCED_PREF_KEYS.join(' ')).not.toMatch(/token|secret|password|pass|url|llm|webdav|volume|muted|wallpaper/i)
})

vi.mock('@/api', async importOriginal => ({
  ...await importOriginal<typeof import('@/api')>(),
  fetchStatePrefs: vi.fn(),
  pushStatePrefs: vi.fn(),
}))

it('前后端允许同步的设置逐项一致', () => {
  const routes = readFileSync(join(__dirname, '../../../../server/host/src/shared/routes/StateRoutes.java'), 'utf8')
  const list = routes.split('STATE_PREFS_SYNC =')[1].split('));')[0]
  const keys = Array.from(list.matchAll(/"([^"]+)"/g), m => m[1])
  expect(keys.sort()).toEqual([...SYNCED_PREF_KEYS].sort())
})

it('忽略过期拉取，合并增量重试，切换后端时隔离待写偏好', async () => {
  vi.useFakeTimers()
  let scope = 'prefs.a'
  const pull = vi.mocked(fetchStatePrefs)
  const push = vi.mocked(pushStatePrefs).mockResolvedValue({ applied: 1, at: 12 })
  const legacy = { rate: 1.5, danmakuBlock: '旧', showTimeBadge: true }
  pull.mockResolvedValue({ at: 10, prefs: legacy })
  try {
    const starting = startPrefsSync(() => scope)
    savePrefs({ rate: 1.25, volume: 0.25 })
    await starting
    expect(getPrefs().rate).toBe(1.25)
    push.mockResolvedValueOnce(null)
    await vi.advanceTimersByTimeAsync(800)
    expect(push).toHaveBeenLastCalledWith({ rate: 1.25 })
    savePrefs({ rate: 2, danmakuBlock: '新' })
    window.dispatchEvent(new Event('pagehide'))
    await vi.advanceTimersByTimeAsync(0)
    expect(push).toHaveBeenLastCalledWith({ rate: 2, danmakuBlock: '新' })
    savePrefs({ rate: 1.75 })
    scope = 'prefs.b'
    window.dispatchEvent(new Event('focus'))
    await vi.advanceTimersByTimeAsync(800)
    expect(getPrefs().rate).toBe(1.5)
    expect(getPrefs().timeBadgeMode).toBe('both')
    expect(push).toHaveBeenCalledTimes(2)
    pull.mockResolvedValue({ at: 11, prefs: { danmakuBlock: '其他设备', timeBadgeMode: 'progress' } })
    await vi.advanceTimersByTimeAsync(30000)
    expect(getPrefs().danmakuBlock).toBe('其他设备')
    expect(getPrefs().timeBadgeMode).toBe('progress')
    expect(push).toHaveBeenCalledTimes(2)
  } finally {
    vi.useRealTimers()
  }
})
