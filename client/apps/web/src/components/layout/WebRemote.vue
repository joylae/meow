<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { request } from '@/api'
import { relay, tvLabel, type Command } from '@/api/remote'
import { isMobileForm } from '@/compat/deviceForm'
import { askAi, controlMedia, remoteDialog as open, remotePaired as paired, screenState, searchSong } from '@/stores/webRemote'
import { qrSvg } from '@/utils/qr'
import tvNavUrl from '../../../../tv/app/src/main/assets/tv-nav.js?url'

const props = defineProps<{ back: () => boolean }>()
const router = useRouter()
const storageKey = 'meow.remote.screen'
const pair = ref('')
const directId = ref('')
const creating = ref(false)
const message = ref('')
const needsToken = ref(false)
const closeButton = ref<HTMLButtonElement>()
const link = computed(() => new URL('remote.html#' + pair.value, location.href).href)
const tv = window as typeof window & {
  __meowTvNav?: (key: string) => boolean
  __meowTvDispose?: () => void
  __meowTvFocus?: (target: HTMLElement, pin: boolean) => void
  __meowTvConsumeBack?: () => boolean
  __meowTvRemoteInput?: (text: string) => void
}
let token = ''
let ack = 0
let lastState: string | undefined
let timer = 0
let nav: HTMLScriptElement | undefined
let disposed = false
let directEnabled = false

async function loadNav() {
  if (tv.__meowTvNav) return
  await new Promise<void>((resolve, reject) => {
    nav = document.createElement('script')
    nav.src = tvNavUrl
    nav.onload = () => resolve()
    nav.onerror = () => { nav?.remove(); nav = undefined; reject(new Error('加载遥控导航失败')) }
    document.head.appendChild(nav)
  })
}

function reset() {
  clearTimeout(timer)
  token = pair.value = directId.value = ''
  ack = 0
  lastState = undefined
  paired.value = false
  try { sessionStorage.removeItem(storageKey) } catch {}
  if (nav) {
    tv.__meowTvDispose?.()
    delete tv.__meowTvNav
    delete tv.__meowTvFocus
    delete tv.__meowTvDispose
    nav.remove()
    nav = undefined
  }
}

async function disconnect() {
  const old = token
  reset()
  open.value = false
  if (old) await relay('close', old).catch(() => {})
}

async function execute({ key, value }: Command) {
  if (key === 'back') {
    if (open.value) open.value = false
    else if (!tv.__meowTvConsumeBack?.() && !props.back() && router.currentRoute.value.name !== 'home') {
      if (history.state?.back) router.back()
      else await router.push('/')
    }
  } else if (key === 'home') {
    await router.push('/')
  } else if (key === 'search') {
    tv.__meowTvRemoteInput?.(value)
  } else if (key === 'song') {
    await router.push({ name: 'music', query: { tab: 'online' } })
    await nextTick()
    searchSong(value)
  } else if (key === 'ai') {
    if (router.currentRoute.value.name !== 'ai') await router.push({ name: 'ai' })
    await nextTick()
    if (value) askAi(value)
  } else if (['left', 'right', 'up', 'down', 'enter'].includes(key)) {
    await loadNav()
    tv.__meowTvNav?.(key)
  } else {
    controlMedia(key, value)
  }
}

function saveScreen(screen: string) {
  try { sessionStorage.setItem(storageKey, JSON.stringify({ screen, ack, id: directId.value })) } catch {}
}

async function register() {
  if (disposed || token || creating.value || isMobileForm()) return
  creating.value = true
  try {
    const result = await relay('register', '')
    if (disposed) return
    if (result.token && result.id) {
      directEnabled = true
      token = result.token
      directId.value = result.id
      message.value = ''
      saveScreen(token)
      void poll(token)
    } else if (result.code === 'busy') {
      timer = window.setTimeout(register, 5000)
    }
  } catch {
    if (!disposed) timer = window.setTimeout(register, 5000)
  } finally {
    creating.value = false
    if (!disposed && open.value && !token) void create()
  }
}

async function poll(screen: string) {
  let delay = 1000
  try {
    const state = directId.value || paired.value ? screenState() : undefined
    const json = JSON.stringify(state)
    const result = await relay('poll', screen, { ack, state: json === lastState ? undefined : state })
    if (screen !== token) return
    if (!result.ok) {
      const restore = !!directId.value || paired.value
      reset()
      message.value = '配对已失效，请重新生成二维码'
      if (restore) void register()
      return
    }
    lastState = json
    message.value = ''
    if (directId.value) {
      paired.value = !!result.online
    } else if (result.paired && !paired.value) {
      paired.value = true
      pair.value = ''
      open.value = false
      saveScreen(screen)
    }
    delay = result.online ? 250 : directId.value ? 2000 : paired.value ? 1600 : 600
    for (const cmd of result.commands || []) {
      if (token !== screen || cmd.id <= ack) continue
      ack = cmd.id
      saveScreen(screen)
      await execute(cmd)
    }
  } catch {
    message.value = '连接中断，正在重试…'
  }
  if (screen === token) timer = window.setTimeout(() => void poll(screen), delay)
}

async function create() {
  if (creating.value || token) return
  creating.value = true
  needsToken.value = false
  message.value = '正在生成二维码…'
  try {
    const result = await request<{ ok: boolean; token: string; pair: string }>('/api/remote/open', {
      method: 'POST', body: {}, timeout: 6000,
    })
    if (!result.ok) throw new Error('busy')
    token = result.token
    if (!open.value) return void disconnect()
    pair.value = result.pair
    message.value = ''
    void poll(token)
  } catch (error) {
    needsToken.value = String(error).includes('401')
    message.value = needsToken.value
      ? '请先在本机「设置 → 连接」保存写操作令牌。手机无需填写。'
      : '暂时无法开启手机遥控，请重试'
  } finally {
    creating.value = false
  }
}

async function openSettings() {
  open.value = false
  await router.push({ name: 'settings', query: { sec: 'conn' } })
  await nextTick()
  window.dispatchEvent(new CustomEvent('meow:auth-required'))
}

function escape(e: KeyboardEvent) {
  if (open.value && e.key === 'Escape') open.value = false
}
watch(open, async (visible) => {
  if (!visible) {
    if (!paired.value && !directId.value) void disconnect()
    return
  }
  if (!token) {
    if (directEnabled) void register()
    else void create()
  }
  await nextTick()
  closeButton.value?.focus()
  if (closeButton.value) tv.__meowTvFocus?.(closeButton.value, true)
})
onMounted(() => {
  document.addEventListener('keydown', escape)
  try {
    const saved = JSON.parse(sessionStorage.getItem(storageKey) || 'null')
    if (saved?.screen) {
      token = saved.screen
      ack = saved.ack || 0
      directId.value = saved.id || ''
      directEnabled = !!directId.value
      paired.value = !directId.value
      void poll(token)
    }
  } catch { /* 隐私浏览可能禁用存储 */ }
  if (!token) void register()
})
onBeforeUnmount(() => {
  disposed = true
  document.removeEventListener('keydown', escape)
  clearTimeout(timer)
  token = ''
})
</script>

<template>
  <Teleport to="body">
    <div v-if="open" class="fixed inset-0 z-[200] grid place-items-center bg-black/70 p-4" @click.self="open = false">
      <section role="dialog" aria-modal="true" aria-label="手机遥控" data-tv-scope
        class="max-h-full w-full max-w-sm overflow-auto rounded-2xl border border-line bg-card p-5 text-center text-ink shadow-xl">
        <div class="flex items-center justify-between">
          <h2 class="text-lg font-semibold">手机遥控</h2>
          <button ref="closeButton" type="button" data-tv-first class="rounded-lg px-3 py-2 text-sm hover:bg-card-hover" @click="open = false">关闭</button>
        </div>
        <p v-if="message" class="my-4 text-sm">{{ message }}</p>
        <template v-if="directId">
          <p class="mt-4 text-lg font-semibold">{{ tvLabel(directId) }}</p>
          <p class="my-4 text-sm">手机打开猫窝，点底栏「遥控器」即可控制此页面。</p>
          <button class="rounded-xl bg-accent px-5 py-3 text-white" @click="disconnect">停止接受遥控</button>
        </template>
        <template v-else-if="paired">
          <p class="my-4">已配对。手机打开遥控页即可重连。</p>
          <button class="rounded-xl bg-accent px-5 py-3 text-white" @click="disconnect">解除配对</button>
        </template>
        <template v-else-if="pair">
          <p class="mt-2 text-sm">用手机相机扫码，控制此页面</p>
          <div class="remote-qr mx-auto my-4 w-fit rounded-xl bg-white p-1" v-html="qrSvg(link, 232)"></div>
          <p class="text-sm text-ink-2">两分钟内有效，仅限一台手机。请勿分享。</p>
        </template>
        <button v-else-if="needsToken" class="rounded-xl bg-accent px-5 py-3 text-white" @click="openSettings">前往连接设置</button>
        <button v-else-if="!creating" class="rounded-xl bg-accent px-5 py-3 text-white" @click="create">重新生成</button>
      </section>
    </div>
  </Teleport>
</template>
