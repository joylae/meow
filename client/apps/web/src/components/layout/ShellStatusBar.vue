<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { currentShell } from '@/compat/shell'

/**
 * 竖屏移动端壳（TV APK 装手机竖屏 / iOS WKWebView）的自定义状态信息。
 *
 * <p>两种壳都隐藏了系统状态栏，但顶栏按安全区留出了空白（iOS 用
 * env(safe-area-inset-top)，安卓 TV 壳用原生注入的 --meow-safe-top）。
 * 这里把本机时间和电量放进那段空白，不额外占用顶栏内容高度；
 * 只在竖屏且壳身份为 ios/tv 时由 CSS 显示，横屏/桌面/Web 完全不受影响。
 *
 * <p>电量来源：Android 走 meowTv.batteryInfo() 同步桥；iOS 走
 * meowIos.getBattery() → 原生回调 window.__meowShellBattery。取不到时
 * 只显示时间，不显示假电量。
 */
const enabled = computed(() => {
  const shell = currentShell()
  return shell === 'ios' || shell === 'tv'
})

const now = ref(new Date())
const timeText = computed(() => {
  const d = now.value
  const p = (n: number) => String(n).padStart(2, '0')
  return `${p(d.getHours())}:${p(d.getMinutes())}`
})

const batteryLevel = ref<number | null>(null)
const batteryCharging = ref(false)
const batteryFillWidth = computed(() => {
  const pct = Math.max(0, Math.min(100, batteryLevel.value ?? 0))
  return Math.max(1, Math.round((17 * pct) / 100))
})

let alive = true
let syncTimer: number | undefined
let batteryTimer: number | undefined

function applyBattery(level: unknown, charging?: unknown) {
  if (!alive) return
  const n = Number(level)
  if (Number.isFinite(n) && n >= 0) {
    batteryLevel.value = Math.max(0, Math.min(100, Math.round(n)))
    batteryCharging.value = !!charging
  } else {
    batteryLevel.value = null
    batteryCharging.value = false
  }
}

function tick() {
  if (alive) now.value = new Date()
}

function pollBattery() {
  if (!alive) return
  const w = window as unknown as {
    meowTv?: { batteryInfo?: () => string }
    meowIos?: { getBattery?: () => void }
  }
  try {
    if (w.meowTv && typeof w.meowTv.batteryInfo === 'function') {
      const raw = w.meowTv.batteryInfo()
      if (raw) {
        const info = JSON.parse(String(raw)) as { level?: unknown; charging?: unknown }
        applyBattery(info?.level, info?.charging)
      }
      return
    }
    if (w.meowIos && typeof w.meowIos.getBattery === 'function') {
      w.meowIos.getBattery()
    }
  } catch {
    /* 桥不可用/老壳：保留已读到的值，不显示假数据 */
  }
}

const onBatteryCallback = (level: number, charging?: boolean) => applyBattery(level, charging)

onMounted(() => {
  if (!enabled.value) return
  tick()
  syncTimer = window.setInterval(tick, 1_000)
  try {
    ;(window as unknown as { __meowShellBattery?: typeof onBatteryCallback }).__meowShellBattery =
      onBatteryCallback
  } catch {
    /* 老 WebView 不允许挂 window 属性时，依赖原生桥同步返回值 */
  }
  pollBattery()
  batteryTimer = window.setInterval(pollBattery, 15_000)
})

onBeforeUnmount(() => {
  alive = false
  if (syncTimer) clearInterval(syncTimer)
  if (batteryTimer) clearInterval(batteryTimer)
  try {
    const w = window as unknown as { __meowShellBattery?: typeof onBatteryCallback }
    if (w.__meowShellBattery === onBatteryCallback) delete w.__meowShellBattery
  } catch {
    /* ignore */
  }
})
</script>

<template>
  <div v-if="enabled" class="shell-status-bar" aria-hidden="true">
    <span class="shell-status-time">{{ timeText }}</span>
    <span
      v-if="batteryLevel !== null"
      class="shell-status-battery"
      :class="batteryCharging ? 'is-charging' : ''"
    >
      <svg class="shell-status-battery-icon" viewBox="0 0 24 12" fill="none">
        <rect
          x="0.5"
          y="0.5"
          width="21"
          height="11"
          rx="2.5"
          stroke="currentColor"
          stroke-opacity="0.55"
        />
        <rect x="2" y="2" :width="batteryFillWidth" height="8" rx="1.2" fill="currentColor" />
        <path
          v-if="batteryCharging"
          d="M12.5 1.5 8.5 6.5h3l-1 4 5-5h-3.2z"
          fill="var(--color-accent, #03dac5)"
        />
        <path
          d="M23 4v4"
          stroke="currentColor"
          stroke-width="1.6"
          stroke-linecap="round"
          stroke-opacity="0.55"
        />
      </svg>
      <span>{{ batteryLevel }}%</span>
    </span>
  </div>
</template>

<style>
/*
 * 非 scoped：要跟 html[data-shell='ios'/'tv'] 和全应用主题变量配合。
 * 高度直接取壳留出的安全区，因此不会改变顶栏内容区高度。
 */
.shell-status-bar {
  display: none;
  position: absolute;
  top: 0;
  left: 0;
  right: 0;
  height: 0;
  overflow: hidden;
  align-items: center;
  justify-content: space-between;
  padding: 0 1rem;
  pointer-events: none;
  color: var(--color-ink-2, rgba(255, 255, 255, 0.75));
  font-size: 0.8125rem;
  font-weight: 600;
  line-height: 1;
  font-variant-numeric: tabular-nums;
}
.shell-status-battery {
  display: inline-flex;
  align-items: center;
  gap: 0.3rem;
}
.shell-status-battery-icon {
  width: 21px;
  height: 11px;
  flex: 0 0 auto;
}
@media (orientation: portrait) {
  html[data-shell='ios'] .shell-status-bar {
    display: flex;
    height: env(safe-area-inset-top);
  }
  html[data-shell='tv'] .shell-status-bar {
    display: flex;
    height: var(--meow-safe-top, 0px);
  }
}
/* 盖过 tokens.css 的 TV 全顶栏 svg 放大规则，电量图标保持状态栏尺寸 */
html[data-tv='1'] .app-header .shell-status-bar svg {
  width: 21px;
  height: 11px;
}
</style>
