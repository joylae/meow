<script setup lang="ts">
/**
 * 私密空间：PIN 门禁 + 本机私密收藏/历史。
 *
 * <p>PIN 未设置时可直接在这里设置；设好后每次新会话进入都要解锁。
 * 普通收藏/历史列表与跨端同步都过滤掉私密条目的，只有这里解锁后可见。
 */
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import PosterImage from '@/components/common/PosterImage.vue'
import MeTabs from '@/components/common/MeTabs.vue'
import { confirmDialog } from '@/composables/useConfirm'
import { colsStyle, useCardCols } from '@/composables/useCardCols'
import { libraryStream, prewarmLibrary } from '@/api/library'
import { listFavorites } from '@/stores/favorites'
import { listHistory } from '@/stores/history'
import { registerTvMenuHandler } from '@/stores/tvMenu'
import {
  changePrivacyPin,
  isPrivate,
  lockPrivacy,
  privacyOpen,
  privacyPinSet,
  resetPrivacy,
  setPrivacyPin,
  togglePrivate,
  verifyPrivacyPin,
} from '@/stores/privacy'
import { resetPrivacyAndPurge } from '@/stores/privacyPurge'

const router = useRouter()

const pinInput = ref('')
const pinConfirm = ref('')
const oldPin = ref('')
const newPin = ref('')
const err = ref('')
const msg = ref('')
const busy = ref(false)
const tab = ref<'fav' | 'history'>('fav')
const tick = ref(0)
const pinDialogOpen = ref(false)

const favItems = computed(() => {
  void tick.value
  return listFavorites().filter((x) => isPrivate(x.site, x.vod_id))
})
const historyItems = computed(() => {
  void tick.value
  return listHistory().filter((x) => isPrivate(x.site, x.vod_id))
})
type PrivateItem = {
  site: string
  vod_id: string
  vod_name?: string
  vod_pic?: string
  vod_remarks?: string
  ep_url?: string
  flag?: string
  ep?: string
  pos?: number
  dur?: number
}
const shownItems = computed<PrivateItem[]>(() =>
  (tab.value === 'fav' ? favItems.value : historyItems.value) as PrivateItem[],
)
const { cols } = useCardCols()

function libraryOf(x: PrivateItem): { lib: string; dir: string } | null {
  if (x.site !== '__library__') return null
  const i = (x.vod_id || '').indexOf('|')
  if (i <= 0) return null
  return { lib: x.vod_id.slice(0, i), dir: x.vod_id.slice(i + 1) }
}

function openItem(x: PrivateItem) {
  router.push({
    name: 'detail',
    params: { site: x.site, id: x.vod_id },
    query: x.vod_name ? { name: x.vod_name } : undefined,
  })
}

/** 私密历史：与观看历史一致，点海报优先续播，没有进度再回详情 */
function openHistory(x: PrivateItem) {
  const l = libraryOf(x)
  if (l && x.ep_url) {
    void prewarmLibrary(l.lib, x.ep_url)
    router.push({
      name: 'play',
      params: { site: '__library__' },
      query: {
        library: l.lib,
        file: x.ep_url,
        direct: libraryStream(l.lib, x.ep_url),
        name: x.vod_name,
        ep: x.ep || '',
        vod: x.vod_id,
        id: x.ep_url,
        pic: x.vod_pic || undefined,
      },
    })
    return
  }
  if (x.ep_url && x.flag) {
    router.push({
      name: 'play',
      params: { site: x.site },
      query: {
        flag: x.flag,
        id: x.ep_url,
        name: x.vod_name,
        ep: x.ep || '',
        vod: x.vod_id,
      },
    })
    return
  }
  openItem(x)
}

function openHistoryDetail(x: PrivateItem, ev?: Event) {
  ev?.stopPropagation()
  const l = libraryOf(x)
  if (l) {
    router.push({ name: 'library', query: { lib: l.lib, path: l.dir } })
    return
  }
  openItem(x)
}

function openCard(x: PrivateItem) {
  if (tab.value === 'fav') openItem(x)
  else openHistory(x)
}

function clock(s: number): string {
  const h = Math.floor(s / 3600)
  const m = Math.floor((s % 3600) / 60)
  const sec = Math.floor(s % 60)
  const p = (n: number) => String(n).padStart(2, '0')
  return h > 0 ? `${h}:${p(m)}:${p(sec)}` : `${m}:${p(sec)}`
}
function progressText(x: PrivateItem): string {
  if (typeof x.pos !== 'number' || x.pos < 1) return ''
  const part = x.ep ? `${x.ep} · ` : ''
  return `${part}看到 ${clock(x.pos)}`
}
function progressPct(x: PrivateItem): number {
  if (typeof x.pos !== 'number' || !x.dur || x.dur <= 0) return 0
  return Math.max(0, Math.min(100, (x.pos / x.dur) * 100))
}

/** TV 返回键 / Esc：弹框打开时先关弹框，不直接退出私密页 */
function onPinDialogKey(e: KeyboardEvent) {
  if (!pinDialogOpen.value) return
  const t = e.target as HTMLElement | null
  const editing = !!t && (t.tagName === 'INPUT' || t.tagName === 'TEXTAREA')
  if (e.key === 'Escape' || (e.key === 'Backspace' && !editing)) {
    e.preventDefault()
    e.stopPropagation()
    closePinDialog()
  }
}
function handleTvBackHere(): boolean {
  if (!pinDialogOpen.value) return false
  closePinDialog()
  return true
}

let offMenu: (() => void) | null = null
onMounted(() => {
  window.addEventListener('keydown', onPinDialogKey, true)
  ;(window as unknown as { __meowTvPageBack?: () => boolean }).__meowTvPageBack =
    handleTvBackHere
  window.dispatchEvent(new Event('meow:tv-pageback'))
  offMenu = registerTvMenuHandler((focused) => {
    const li = focused?.closest?.('[data-private-key]') as HTMLElement | null
    if (!li) return null
    const key = li.dataset.privateKey || ''
    const x = shownItems.value.find((it) => `${it.site}|${it.vod_id}` === key)
    if (!x) return null
    const actions: Array<{ label: string; hint?: string; run: () => void }> = []
    if (tab.value === 'history') {
      if (x.ep_url && x.flag) {
        actions.push({
          label: '继续播放',
          hint: x.ep || '接着上次',
          run: () => openHistory(x),
        })
      }
      actions.push({ label: '打开详情', hint: '换线路 / 选集', run: () => openHistoryDetail(x) })
    } else {
      actions.push({ label: '打开详情', run: () => openItem(x) })
    }
    actions.push({ label: '取消私密', run: () => removePrivate(x.site, x.vod_id) })
    return { title: x.vod_name || '未命名', actions }
  })
})
onBeforeUnmount(() => {
  offMenu?.()
  offMenu = null
  window.removeEventListener('keydown', onPinDialogKey, true)
  const w = window as unknown as { __meowTvPageBack?: () => boolean }
  if (w.__meowTvPageBack === handleTvBackHere) w.__meowTvPageBack = undefined
  window.dispatchEvent(new Event('meow:tv-pageback'))
})

function refresh() {
  tick.value++
}

async function setupPin() {
  err.value = ''
  msg.value = ''
  if (pinInput.value !== pinConfirm.value) {
    err.value = '两次输入的 PIN 不一致'
    return
  }
  busy.value = true
  try {
    await setPrivacyPin(pinInput.value)
    pinInput.value = ''
    pinConfirm.value = ''
    msg.value = 'PIN 已设置，本会话保持解锁'
  } catch (e) {
    err.value = e instanceof Error ? e.message : String(e)
  } finally {
    busy.value = false
  }
}

async function unlock() {
  err.value = ''
  if (!/^\d{4,6}$/.test(pinInput.value)) {
    err.value = '请输入 4–6 位数字 PIN'
    return
  }
  busy.value = true
  try {
    const ok = await verifyPrivacyPin(pinInput.value)
    if (!ok) {
      err.value = 'PIN 不正确'
      return
    }
    pinInput.value = ''
  } finally {
    busy.value = false
  }
}

async function doChangePin() {
  err.value = ''
  msg.value = ''
  if (newPin.value !== pinConfirm.value) {
    err.value = '两次输入的新 PIN 不一致'
    return
  }
  busy.value = true
  try {
    await changePrivacyPin(oldPin.value, newPin.value)
    oldPin.value = ''
    newPin.value = ''
    pinConfirm.value = ''
    msg.value = 'PIN 已修改'
  } catch (e) {
    err.value = e instanceof Error ? e.message : String(e)
  } finally {
    busy.value = false
  }
}

function doClearPin() {
  resetPrivacy()
  oldPin.value = ''
  newPin.value = ''
  pinConfirm.value = ''
  err.value = ''
  pinDialogOpen.value = false
  msg.value = '已清除 PIN 与私密标记，条目已回到普通收藏 / 历史'
  refresh()
}

function openPinDialog() {
  oldPin.value = ''
  newPin.value = ''
  pinConfirm.value = ''
  err.value = ''
  msg.value = ''
  pinDialogOpen.value = true
}
function closePinDialog() {
  pinDialogOpen.value = false
  oldPin.value = ''
  newPin.value = ''
  pinConfirm.value = ''
  err.value = ''
  msg.value = ''
}

/** 忘记 PIN：本机不做账号找回，只能确认后重置；私密内容永久删除，避免重置后泄漏到普通列表 */
async function forgotPin() {
  const ok = await confirmDialog(
    '忘记 PIN 无法找回，只能重置。\n重置会永久删除本机私密收藏与私密历史（不会回到普通列表），并清除 PIN 与私密标记；普通收藏和历史不受影响。',
    { title: '忘记 PIN', okText: '重置并删除', danger: true },
  )
  if (!ok) return
  const n = resetPrivacyAndPurge()
  pinInput.value = ''
  pinConfirm.value = ''
  err.value = ''
  msg.value = n
    ? `PIN 已重置；已删除 ${n} 条私密条目的收藏与历史，普通收藏和历史未受影响`
    : 'PIN 已重置，私密标记已清除；请重新设置新的 PIN'
  refresh()
}

function onLock() {
  lockPrivacy()
  pinInput.value = ''
  err.value = ''
  msg.value = ''
}

function removePrivate(site: string, vodId: string) {
  togglePrivate(site, vodId, false)
  refresh()
}
</script>

<template>
  <div class="mx-auto max-w-[1600px] px-6 py-8 max-sm:px-3 max-sm:py-5">
    <!-- 竖屏统一胶囊栏：设置 / 历史 / 收藏 / 片库 / 私密空间；横屏与横屏 TV 由 landscape:hidden 收起 -->
    <MeTabs active="privateSpace" />
    <div class="mb-4 flex items-center gap-2">
      <button
        type="button"
        class="rounded-md px-2 py-1 text-sm text-ink-2 transition hover:bg-card hover:text-ink"
        @click="router.back()"
      >← 返回</button>
      <h1 class="text-lg font-semibold text-ink">私密空间</h1>
      <span class="text-xs text-ink-3">仅本机 · 不参与跨端同步</span>
      <button
        v-if="privacyPinSet && privacyOpen"
        type="button"
        class="ml-auto rounded-md bg-card px-3 py-1 text-xs text-ink-2 transition hover:bg-card-hover hover:text-ink"
        @click="openPinDialog"
      >修改 / 清除 PIN</button>
      <button
        v-if="privacyPinSet && privacyOpen"
        type="button"
        class="rounded-md bg-card px-3 py-1 text-xs text-ink-2 transition hover:bg-card-hover hover:text-ink"
        @click="onLock"
      >立即上锁</button>
    </div>

    <!-- 未设置 PIN：首次设置 -->
    <section v-if="!privacyPinSet" class="surface-1 mx-auto max-w-3xl rounded-panel p-4">
      <h2 class="text-sm font-medium text-ink">设置 4–6 位数字 PIN</h2>
      <p class="mt-1 text-xs leading-relaxed text-ink-3">
        设置后，本机把标记为「私密」的收藏与历史收进这里；普通列表不显示、也不随 WebDAV/后端同步。
        不做内容加密；忘记 PIN 只能在锁屏页重置（会永久删除私密收藏与私密历史，并清除 PIN 与私密标记）。
      </p>
      <div class="mt-3 flex flex-wrap items-center gap-2">
        <input
          v-model="pinInput"
          type="password"
          inputmode="numeric"
          maxlength="6"
          autocomplete="new-password"
          placeholder="4–6 位数字 PIN"
          data-tv-first
          class="w-40 rounded-md border border-line bg-card px-2.5 py-1.5 text-sm text-ink outline-none focus:border-accent/60"
        />
        <input
          v-model="pinConfirm"
          type="password"
          inputmode="numeric"
          maxlength="6"
          autocomplete="new-password"
          placeholder="再输一次"
          class="w-40 rounded-md border border-line bg-card px-2.5 py-1.5 text-sm text-ink outline-none focus:border-accent/60"
          @keydown.enter="setupPin"
        />
        <button
          type="button"
          class="rounded-md bg-accent px-4 py-1.5 text-sm font-medium text-on-accent disabled:opacity-50"
          :disabled="busy"
          @click="setupPin"
        >设置 PIN</button>
      </div>
      <p v-if="err" class="mt-2 text-xs text-hot">{{ err }}</p>
      <p v-if="msg" class="mt-2 text-xs text-accent">{{ msg }}</p>
    </section>

    <!-- 已设 PIN 且未解锁：门禁 -->
    <section v-else-if="!privacyOpen" class="surface-1 mx-auto max-w-3xl rounded-panel p-6 text-center">
      <div class="mx-auto grid h-12 w-12 place-items-center rounded-full bg-accent/15 text-accent">
        <svg class="h-6 w-6" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
          <rect x="5" y="11" width="14" height="9" rx="2" />
          <path d="M8 11V8a4 4 0 0 1 8 0v3" />
        </svg>
      </div>
      <h2 class="mt-3 text-lg font-semibold text-ink">输入 PIN 进入私密空间</h2>
      <p class="mt-1 text-xs text-ink-3">解锁仅在本次会话有效，重启应用/关闭标签后自动上锁</p>
      <div class="mt-4 flex flex-wrap items-center justify-center gap-2">
        <input
          v-model="pinInput"
          type="password"
          inputmode="numeric"
          maxlength="6"
          autocomplete="off"
          placeholder="4–6 位数字 PIN"
          data-tv-first
          class="w-40 rounded-md border border-line bg-card px-2.5 py-1.5 text-center text-sm tracking-widest text-ink outline-none focus:border-accent/60"
          @keydown.enter="unlock"
        />
        <button
          type="button"
          class="rounded-md bg-accent px-4 py-1.5 text-sm font-medium text-on-accent disabled:opacity-50"
          :disabled="busy"
          @click="unlock"
        >解锁</button>
      </div>
      <p v-if="err" class="mt-2 text-xs text-hot">{{ err }}</p>
      <button
        type="button"
        class="mt-3 text-xs text-ink-3 underline-offset-2 transition hover:text-ink hover:underline"
        @click="forgotPin"
      >忘记 PIN？</button>
    </section>

    <!-- 已解锁 -->
    <section v-else>
      <div class="mb-3 flex gap-2">
        <button
          type="button"
          class="rounded-full px-3 py-1 text-xs transition"
          :class="tab === 'fav' ? 'bg-accent text-on-accent' : 'bg-card text-ink-2 hover:bg-card-hover'"
          @click="tab = 'fav'"
        >私密收藏 {{ favItems.length }}</button>
        <button
          type="button"
          class="rounded-full px-3 py-1 text-xs transition"
          :class="tab === 'history' ? 'bg-accent text-on-accent' : 'bg-card text-ink-2 hover:bg-card-hover'"
          @click="tab = 'history'"
        >私密历史 {{ historyItems.length }}</button>
      </div>

      <div v-if="!shownItems.length" class="surface-1 rounded-panel p-6 text-center text-sm text-ink-3">
        {{ tab === 'fav'
          ? '还没有私密收藏：在影片详情页点「设为私密」即可加入，普通收藏列表里不会显示。'
          : '还没有私密历史：在历史上点条目上的「设为私密」即可加入。' }}
      </div>

      <ul v-else class="poster-grid mt-4" :style="colsStyle(cols)">
        <li
          v-for="x in shownItems"
          :key="x.site + '|' + x.vod_id"
          :data-private-key="x.site + '|' + x.vod_id"
          data-poster-card
          class="group relative cursor-pointer rounded-lg outline-none"
          :aria-label="tab === 'history' && progressText(x) ? `${x.vod_name || '未命名'} ${progressText(x)}` : (x.vod_name || '未命名')"
          @click="openCard(x)"
        >
          <div class="pointer-events-none relative z-10">
            <div class="relative overflow-hidden rounded-lg bg-elevated aspect-[2/3]">
              <PosterImage :src="x.vod_pic || ''" :alt="x.vod_name" img-class="zoom-media" />
              <div
                class="pointer-events-none absolute inset-0 bg-gradient-to-t from-black/70 via-transparent to-transparent zoom-fade"
              />
              <span v-if="x.vod_remarks" class="poster-badge">{{ x.vod_remarks }}</span>
              <button
                type="button"
                tabindex="-1"
                class="pointer-events-auto absolute right-1.5 top-1.5 z-20 grid h-7 w-7 place-items-center rounded-full bg-black/60 text-white/80 opacity-0 transition hover:bg-hot/80 hover:text-on-hot group-hover:opacity-100 max-sm:h-10 max-sm:w-10 max-sm:bg-black/55 max-sm:opacity-100"
                title="取消私密"
                aria-label="取消私密"
                @click.stop="removePrivate(x.site, x.vod_id)"
              >
                <svg class="h-3.5 w-3.5" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5">
                  <path d="M18 6 6 18M6 6l12 12" />
                </svg>
              </button>
              <template v-if="tab === 'history'">
                <button
                  type="button"
                  tabindex="-1"
                  class="pointer-events-auto absolute bottom-1.5 right-1.5 z-20 rounded bg-black/65 px-1.5 py-0.5 text-[10px] text-white/80 opacity-0 transition hover:bg-black/85 hover:text-white group-hover:opacity-100 max-sm:hidden"
                  title="打开详情（换线路 / 选集）"
                  @click.stop="openHistoryDetail(x, $event)"
                >详情</button>
                <div v-if="progressPct(x) > 0" class="absolute inset-x-0 bottom-0 h-[3px] bg-card-hover">
                  <div class="h-full bg-player" :style="{ width: progressPct(x) + '%' }" />
                </div>
              </template>
            </div>
            <p class="poster-title mt-2 flex items-center gap-1">
              <span class="min-w-0 flex-1 truncate text-ink">{{ x.vod_name || '未命名' }}</span>
              <button
                v-if="tab === 'history'"
                type="button"
                class="hit-44 pointer-events-auto relative z-20 shrink-0 rounded px-2 py-1.5 text-[11px] text-ink-3 active:text-accent sm:hidden"
                title="打开详情（换线路 / 选集）"
                @click.stop="openHistoryDetail(x, $event)"
              >详情 ›</button>
            </p>
            <p v-if="tab === 'history' && progressText(x)" class="mt-0.5 truncate text-[11px] text-player max-sm:text-[10px]">
              {{ progressText(x) }}
            </p>
            <p class="mt-0.5 truncate text-[11px] text-ink-3">
              {{ tab === 'fav' ? '私密收藏' : '私密历史' }}
            </p>
          </div>
          <button
            type="button"
            data-poster-card-action
            class="absolute inset-0 z-0 rounded-lg outline-none"
            :aria-label="tab === 'history' && progressText(x) ? `${x.vod_name || '未命名'} ${progressText(x)}` : (x.vod_name || '未命名')"
            @click.stop="openCard(x)"
          ></button>
        </li>
      </ul>
    </section>

    <!-- 修改 / 清除 PIN：按钮放在标题栏，表单走居中弹框 -->
    <Teleport to="body">
      <div
        v-if="pinDialogOpen"
        class="fixed inset-0 z-[120] grid place-items-center bg-black/55 px-4 py-6"
        role="presentation"
        @click.self="closePinDialog"
      >
        <section
          class="glass-dialog dialog-enter flex max-h-dialog-lg w-full max-w-md flex-col overflow-y-auto rounded-panel border border-line-hover p-4 text-sm shadow-2xl"
          role="dialog"
          aria-modal="true"
          aria-label="修改或清除 PIN"
          data-tv-scope
          @click.stop
        >
          <div class="flex items-center gap-2">
            <h2 class="flex-1 text-[15px] font-semibold text-ink">修改或清除 PIN</h2>
            <button
              type="button"
              class="rounded-md px-2 py-1 text-xs text-ink-3 transition hover:bg-card hover:text-ink"
              @click="closePinDialog"
            >关闭</button>
          </div>
          <p class="mt-1 text-xs leading-relaxed text-ink-3">
            修改 PIN 需要输入原 PIN；清除会同时清除本机 PIN 与私密标记，私密条目回到普通列表。
          </p>
          <div class="mt-3 grid gap-2">
            <input
              v-model="oldPin"
              type="password"
              inputmode="numeric"
              maxlength="6"
              placeholder="原 PIN"
              data-tv-first
              class="w-full rounded-md border border-line bg-card px-2.5 py-1.5 text-sm text-ink outline-none focus:border-accent/60"
            />
            <input
              v-model="newPin"
              type="password"
              inputmode="numeric"
              maxlength="6"
              placeholder="新 PIN（4–6 位数字）"
              class="w-full rounded-md border border-line bg-card px-2.5 py-1.5 text-sm text-ink outline-none focus:border-accent/60"
            />
            <input
              v-model="pinConfirm"
              type="password"
              inputmode="numeric"
              maxlength="6"
              placeholder="再输新 PIN"
              class="w-full rounded-md border border-line bg-card px-2.5 py-1.5 text-sm text-ink outline-none focus:border-accent/60"
            />
          </div>
          <p v-if="err" class="mt-2 text-xs text-hot">{{ err }}</p>
          <p v-if="msg" class="mt-2 text-xs text-accent">{{ msg }}</p>
          <div class="mt-4 flex flex-wrap items-center justify-end gap-2">
            <button
              type="button"
              class="rounded-md bg-hot/20 px-3 py-1.5 text-xs text-hot transition hover:bg-hot/30"
              @click="doClearPin"
            >清除 PIN</button>
            <button
              type="button"
              class="rounded-md bg-accent px-4 py-1.5 text-sm font-medium text-on-accent transition hover:bg-accent-dim"
              @click="doChangePin"
            >修改 PIN</button>
          </div>
        </section>
      </div>
    </Teleport>
  </div>
</template>