import { fetchStatePrefs, pushStatePrefs, SYNCED_PREF_KEYS, type SyncedPrefs } from '@/api'
import {
  getPrefs, migrateDanmakuDefaults, migrateSearchThreadsDefault, migrateTimeBadge, savePrefs,
  wasSearchThreadsDefaultMigrated, type Prefs,
} from './prefs'
import { isIncognito } from './recordPolicy'

function pickSyncedPrefs(patch: Partial<Prefs>): SyncedPrefs {
  return Object.fromEntries(SYNCED_PREF_KEYS.filter(k => patch[k] !== undefined).map(k => [k, patch[k]]))
}

export async function startPrefsSync(scopeKey: () => string) {
  let pending: SyncedPrefs = {}
  let scope = scopeKey()
  let revision = 0
  let pushing = false
  let pulling = false
  let timer: number | undefined

  function currentScope() {
    const key = scopeKey()
    if (scope !== key) {
      // 更换后端时不能把旧后端的待写设置带过去。
      scope = key
      pending = {}
      revision++
    }
    return key
  }

  function queue(patch: Partial<Prefs>) {
    if (isIncognito()) return
    const delta = pickSyncedPrefs(patch)
    if (!Object.keys(delta).length) return
    currentScope()
    Object.assign(pending, delta)
    revision++
    clearTimeout(timer)
    timer = window.setTimeout(flush, 800)
  }

  async function flush() {
    const key = currentScope()
    if (pushing || isIncognito() || !Object.keys(pending).length) return
    clearTimeout(timer)
    pushing = true
    const delta = pending
    pending = {}
    const result = await pushStatePrefs(delta)
    pushing = false
    if (key === currentScope() && !result?.at) {
      pending = { ...delta, ...pending }
      return
    }
    if (Object.keys(pending).length) void flush()
  }

  async function refresh() {
    if (pulling || pushing || isIncognito()) return
    const key = currentScope()
    if (Object.keys(pending).length) return flush()
    const before = revision
    pulling = true
    const remote = await fetchStatePrefs()
    pulling = false
    // 请求途中编辑过设置时，旧响应不能覆盖本地改动。
    if (!remote || before !== revision || key !== currentScope() || isIncognito()) return
    try {
      if (remote.at <= Number(localStorage.getItem(key))) return
    } catch {}
    migrateTimeBadge(remote.prefs)
    const patch = pickSyncedPrefs(remote.prefs)
    migrateDanmakuDefaults(patch)
    const migrated = migrateSearchThreadsDefault(patch)
    savePrefs(patch, { external: true })
    try { localStorage.setItem(key, String(remote.at)) } catch {}
    if (migrated) queue({ searchThreads: patch.searchThreads })
  }

  window.addEventListener('meow:prefs-patch', ev => queue((ev as CustomEvent).detail))
  window.addEventListener('focus', refresh)
  window.addEventListener('pagehide', flush)
  document.addEventListener('visibilitychange', () => {
    if (document.hidden) void flush()
    else void refresh()
  })
  window.setInterval(() => {
    if (document.visibilityState === 'visible') void refresh()
  }, 30000)
  await refresh()
  if (wasSearchThreadsDefaultMigrated()) queue({ searchThreads: getPrefs().searchThreads })
}
