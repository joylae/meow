<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { relay, tvLabel, type RemoteScreen, type RemoteState } from '@/api/remote'

const props = defineProps<{ embedded?: boolean }>()
const storageKey = 'meow.remote.phone'
const saved = () => {
  try { return localStorage.getItem(storageKey) || '' } catch { return '' }
}
let pair = props.embedded ? '' : location.hash.slice(1)
let token = pair ? '' : saved()
const screens = ref<RemoteScreen[]>([])
const target = ref('')
let timer = 0
const stopped = ref(false)
let refreshing = false
let sending = Promise.resolve()
const state = ref<RemoteState>({ title: '' })
const online = ref(false)
const status = ref('正在连接…')
const warning = ref('')
const query = ref('')
const mode = ref('search')
const tabs = [{ key: 'search', label: '影视' }, { key: 'ai', label: 'AI 助手' }]
const isAi = computed(() => mode.value === 'ai')
const canSend = computed(() => !!query.value.trim() && !(isAi.value && state.value.aiBusy))
const directions = { up: '上', down: '下', left: '左', right: '右' }
const step = computed(() => state.value.kind === 'live' ? '台' : state.value.kind === 'music' ? '首' : '集')

function time(sec = 0) {
  return Math.floor(sec / 60) + ':' + String(sec % 60).padStart(2, '0')
}

function forgetPhone() {
  try { if (token && saved() === token) localStorage.removeItem(storageKey) } catch {}
  token = ''
}

function stop(text: string) {
  stopped.value = true
  clearTimeout(timer)
  forgetPhone()
  online.value = false
  status.value = text
  state.value = { title: '' }
}

async function refresh() {
  clearTimeout(timer)
  if (stopped.value || refreshing) return
  refreshing = true
  try {
    if (pair) {
      const r = await relay('pair', pair)
      if (!r.token) return stop('二维码已失效，请重新扫码')
      token = r.token
      pair = ''
      history.replaceState(null, '', location.pathname)
      try { localStorage.setItem(storageKey, token) } catch { /* 本页仍可遥控 */ }
    }
    if (token) {
      const r = await relay('status', token)
      if (stopped.value) return
      if (r.ok) {
        online.value = !!r.online
        status.value = online.value ? '已连接' : '等待大屏恢复…'
        if (r.state) state.value = r.state
        return
      }
      forgetPhone()
    }
    const requested = target.value
    const result = await relay('screens', requested)
    if (stopped.value || requested !== target.value) return
    if (!result.ok) return stop('请先扫描大屏上的二维码')
    screens.value = result.screens || []
    target.value = result.target || ''
    online.value = !!target.value
    state.value = result.state || { title: '' }
    status.value = online.value ? '已连接' : screens.value.length ? '选择 TV' : '等待 TV 上线'
  } catch {
    if (stopped.value) return
    online.value = false
    status.value = '网络中断，正在重连…'
  } finally {
    refreshing = false
    if (!stopped.value && !document.hidden) timer = window.setTimeout(refresh, 1000)
  }
}

function selectScreen(event: Event) {
  target.value = (event.target as HTMLSelectElement).value
  online.value = false
  status.value = '正在连接…'
  warning.value = ''
  state.value = { title: '' }
  void refresh()
}

function press(key: string, value = '') {
  if (!online.value) return
  const receiver = token || target.value
  const at = Date.now()
  warning.value = ''
  sending = sending.then(async () => {
    if (!online.value || receiver !== (token || target.value) || Date.now() - at > 1800) return
    const r = await relay('send', receiver, { key, value })
    if (receiver !== (token || target.value)) return
    if (r.code === 'expired' || r.code === 'offline') void refresh()
    else if (!r.ok) warning.value = '大屏暂未接收，请重试'
  }).catch(() => { warning.value = '发送失败，请重试' })
}

function selectMode(key: string) {
  if (mode.value !== key) query.value = ''
  mode.value = key
  if (isAi.value) press('ai')
}

function submit() {
  if (!canSend.value) return
  press(mode.value, query.value.trim())
}

async function disconnect() {
  try {
    await relay('close', token)
    stop('已断开，请重新扫码连接')
  } catch {
    warning.value = '解除配对失败，请重试或在大屏解除'
  }
}

function visibility() {
  if (!document.hidden) void refresh()
  else clearTimeout(timer)
}
onMounted(() => {
  void refresh()
  document.addEventListener('visibilitychange', visibility)
})
onBeforeUnmount(() => {
  stopped.value = true
  clearTimeout(timer)
  document.removeEventListener('visibilitychange', visibility)
})
</script>

<template>
  <div class="remote" :class="{ embedded }">
    <header>
      <strong>猫窝遥控</strong>
      <span role="status" :class="{ online }">{{ status }}</span>
    </header>
    <p v-if="stopped" class="hint">在电脑或电视浏览器打开猫窝，点击顶栏设置旁的遥控器图标，用手机相机扫码。</p>
    <select v-else-if="screens.length > 1" :value="target" aria-label="选择 TV" @change="selectScreen">
      <option disabled value="">选择要控制的 TV</option>
      <option v-for="screen in screens" :key="screen.id" :value="screen.id">
        {{ tvLabel(screen.id) }} · {{ screen.title || '猫窝' }}
      </option>
    </select>
    <fieldset v-if="!stopped" :disabled="!online">
      <div class="now">
        <div class="caption">
          <span>{{ state.kind === 'music' ? '音乐' : state.kind === 'live' ? '直播' : state.kind === 'video' ? '点播' : '当前大屏' }}</span>
          <span v-if="target">{{ tvLabel(target) }}</span>
          <span v-if="state.volume != null">音量 {{ state.volume }}%</span>
        </div>
        <h2 v-if="online">{{ state.title || '猫窝' }}</h2>
        <p v-else>{{ screens.length ? status : '在电视或电脑浏览器打开猫窝，手机会自动连接。' }}</p>
        <div v-if="state.duration" class="progress">
          {{ time(state.position) }}
          <progress :value="state.position" :max="state.duration"></progress>
          {{ time(state.duration) }}
        </div>
      </div>
      <div class="controls">
        <div class="pad">
          <button v-for="(name, key) in directions" :key="key" :class="key" :aria-label="name" @click="press(key)">
            <svg viewBox="0 0 24 24"><path d="m5 15 7-7 7 7" /></svg>
          </button>
          <button class="ok" aria-label="确定" @click="press('enter')">OK</button>
        </div>
        <div class="side">
          <button aria-label="返回" @click="press('back')"><svg viewBox="0 0 24 24"><path d="M9 4 3 10l6 6M3 10h11q7 0 7 7v2" /></svg></button>
          <button aria-label="首页" @click="press('home')"><svg viewBox="0 0 24 24"><path d="m3 10 9-8 9 8v11h-6v-7H9v7H3z" /></svg></button>
          <button :disabled="!state.kind" aria-label="调高音量" @click="press('volume_up')">音量 ＋</button>
          <button :disabled="!state.kind" aria-label="调低音量" @click="press('volume_down')">音量 −</button>
        </div>
      </div>
      <div class="transport">
        <button :disabled="!state.kind" @click="press('prev')">上一{{ step }}</button>
        <button :disabled="!state.kind || state.kind === 'live' || state.seekable === false" aria-label="快退 10 秒" @click="press('seek_back')">−10s</button>
        <button :disabled="!state.kind" class="play" aria-label="播放或暂停" @click="press('play_pause')">
          <svg viewBox="0 0 24 24"><path v-if="state.playing" d="M8 5v14M16 5v14" stroke-width="4" /><path v-else d="M6 4v16l14-8z" fill="currentColor" /></svg>
        </button>
        <button :disabled="!state.kind || state.kind === 'live' || state.seekable === false" aria-label="快进 10 秒" @click="press('seek_forward')">+10s</button>
        <button :disabled="!state.kind" @click="press('next')">下一{{ step }}</button>
      </div>
      <form @submit.prevent="submit">
        <button v-for="t in tabs" :key="t.key" type="button" :aria-pressed="t.key === mode" @click="selectMode(t.key)">{{ t.label }}</button>
        <input v-model="query" type="search" maxlength="100" :placeholder="isAi ? '向 AI 提问' : '片名或演员'" :aria-label="isAi ? '向 AI 提问' : '搜索关键词'">
        <button class="submit" :disabled="!canSend">{{ isAi ? '发送' : '搜索' }}</button>
      </form>
      <p v-if="isAi" class="ai-hint" role="status">{{ state.aiBusy ? 'AI 正在回答…' : '回答显示在大屏上' }}</p>
      <p v-if="warning" role="alert">{{ warning }}</p>
      <section v-if="!isAi && state.list">
        <h3>{{ state.list }}</h3>
        <div v-for="item in state.choices" :key="item.id" class="item">
          <button @click="press('pick', item.id)">{{ item.label }}</button>
          <button v-if="item.removable" aria-label="移出队列" @click="press('remove', item.id)">移除</button>
        </div>
      </section>
    </fieldset>
    <button v-if="!stopped && token" class="leave" @click="disconnect">解除配对</button>
  </div>
</template>

<style scoped>
* { box-sizing: border-box }
.remote { max-width: 460px; margin: auto; padding: max(18px, env(safe-area-inset-top)) 16px max(24px, env(safe-area-inset-bottom)); color: #f7f9ff; font: 15px/1.4 system-ui, sans-serif; color-scheme: dark }
.embedded { color: var(--color-ink); padding-top: 12px }
.embedded fieldset, .hint { color: #f7f9ff }
select { width: 100%; padding: 10px; background: #1b2332; color: #f7f9ff; border: 1px solid #33435c; border-radius: 14px; font-size: 16px; margin-bottom: 10px }
.now p { margin: 6px 0 0; color: #c1cadd; font-size: 14px }
header, .caption, .progress, .item, form { display: flex; align-items: center; justify-content: space-between }
header { margin: 6px 2px 20px; font-size: 21px }
header span, .caption, .progress { color: #a6b4cc; font-size: 13px }
.online { color: #74ddbc }
.online::before { content: ''; display: inline-block; width: 7px; height: 7px; margin-right: 6px; border-radius: 50%; background: currentColor }
fieldset { padding: 0; margin: 0; min-width: 0; border: 0 }
.now, .hint { padding: 16px; background: #1b2332; border: 1px solid #2c3648; border-radius: 18px }
h2 { margin: 6px 0 0; font-size: 18px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis }
h3 { margin-bottom: 6px; font-size: 14px; color: #a6b4cc }
.progress { gap: 10px; margin-top: 10px; font-variant-numeric: tabular-nums }
progress { flex: 1; height: 5px; accent-color: #8ebcff }
button, input { font: inherit; color: inherit; border: 0; min-width: 0 }
button { touch-action: manipulation; user-select: none; -webkit-user-select: none; background: #232d40; border-radius: 14px; min-height: 44px; cursor: pointer; padding: 0 5px; -webkit-tap-highlight-color: transparent }
button:disabled { opacity: .45 }
button:active:enabled { background: #465b7a; transform: scale(.96) }
svg { display: block; margin: auto; width: 24px; height: 24px; fill: none; stroke: currentColor; stroke-width: 2; stroke-linecap: round; stroke-linejoin: round }
.controls { display: grid; grid-template-columns: 1fr 24%; gap: 6%; margin: 22px 0; align-items: stretch }
.pad { display: grid; grid-template: repeat(3, 1fr) / repeat(3, 1fr); background: #20293a; border-radius: 50%; aspect-ratio: 1; align-self: center }
.pad button { background: transparent; border-radius: 50% }
.up { grid-area: 1/2 } .down { grid-area: 3/2 } .down svg { transform: rotate(180deg) }
.left { grid-area: 2/1 } .left svg { transform: rotate(-90deg) }
.right { grid-area: 2/3 } .right svg { transform: rotate(90deg) }
.pad .ok, .play { background: #96c2ff; color: #102b52; font-weight: 700 }
.pad .ok { grid-area: 2/2; font-size: 19px }
.side { display: grid; grid-template-rows: repeat(4, 1fr); gap: 8px; font-size: 14px }
.transport { display: grid; grid-template-columns: repeat(5, 1fr); gap: 5px; font-size: 13px }
.transport button { height: 54px }
form { gap: 3px; background: #1b2332; padding: 4px; margin-top: 20px; border-radius: 16px }
form button { padding: 0 8px; background: transparent; font-size: 14px }
button[aria-pressed=true] { background: #33435c }
.ai-hint { text-align: center; color: #a6b4cc; font-size: 13px }
.submit { color: #96c2ff; font-weight: 600 }
input { flex: 1; background: transparent; font-size: 16px; padding: 4px 6px }
.item { border-bottom: 1px solid #2c3648 }
.item button { text-align: left; background: transparent; padding: 12px 4px; overflow-wrap: anywhere }
.item button:first-child { flex: 1 }
.item button + button { color: #a6b4cc; font-size: 13px }
.leave { display: block; margin: 20px auto 0; color: #a6b4cc; font-size: 14px; background: transparent }
</style>
