<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { haptic } from '@/utils/haptic'

/**
 * 手机竖屏「我的」体系统一胶囊栏：设置 / 历史 / 收藏 / 片库 / 私密空间。
 *
 * <p>★ 2026-12-31（用户口径）：把原「设置」「私密空间」两个独立胶囊并入
 * 原三页签胶囊，顺序固定为 设置 → 历史 → 收藏 → 片库 → 私密空间；
 * 五个页面（/settings、/me、/library、/private）都渲染同一条，胶囊常显。
 *
 * <p>★ 只在竖屏生效：根节点 `landscape:hidden`，横屏 / 横屏 TV 继续用
 * 各自既有的顶栏或页面内导航，不新增也不干扰。左右滑手势仍只覆盖
 * 内容三段（历史 → 收藏 → 片库），设置与私密空间不参与横滑。
 *
 * <p><b>导航语义</b>：历史 ↔ 收藏是同路由 query 切换，用 `router.replace`（不压栈）；
 * 片库 / 设置 / 私密空间是独立路由，用 `router.push` 压一条历史，系统手势返回能回到上一页。
 * 组件不持有状态：active 由调用方给（MeView 传自己的分区，
 * LibraryView 恒传 'library'，SettingsView 传 'settings'，PrivateView 传 'privateSpace'）。
 */
type MeTabId = 'settings' | 'history' | 'favorites' | 'library' | 'privateSpace'

const props = defineProps<{ active: MeTabId }>()
const router = useRouter()

const TABS: { id: MeTabId; label: string; go: () => void }[] = [
  { id: 'settings', label: '设置', go: () => router.push({ name: 'settings' }) },
  { id: 'history', label: '历史', go: () => router.replace({ name: 'me' }) },
  { id: 'favorites', label: '收藏', go: () => router.replace({ name: 'me', query: { tab: 'favorites' } }) },
  { id: 'library', label: '片库', go: () => router.push({ name: 'library' }) },
  { id: 'privateSpace', label: '私密空间', go: () => router.push({ name: 'privateSpace' }) },
]

/*
 * iOS segmented 的滑动选中块（2026-12-02）：accent 底不再跟着按钮「跳」，
 * 而是一条弹簧位移的滑块。只动 transform/width（低端 GPU 也安全）。
 *
 * 位置用 offsetLeft/offsetWidth 实测，不推 CSS 公式 —— gap-1 和 p-1
 * 参与 calc 会把表达式写脆，实测一次永远准。转屏（landscape:hidden
 * 来回切）由 ResizeObserver 兜底重算。
 */
const trackEl = ref<HTMLElement | null>(null)
const thumb = ref({ x: 0, w: 0 })
const thumbReady = ref(false)

function syncThumb() {
  const track = trackEl.value
  if (!track) return
  const order: MeTabId[] = ['settings', 'history', 'favorites', 'library', 'privateSpace']
  const btn = track.querySelectorAll('button')[order.indexOf(props.active)] as HTMLElement | undefined
  if (!btn) return
  thumb.value = { x: btn.offsetLeft, w: btn.offsetWidth }
  thumbReady.value = true
}

watch(
  () => props.active,
  () => nextTick(syncThumb),
)

let ro: ResizeObserver | null = null
onMounted(() => {
  nextTick(syncThumb)
  /*
   * 老 WebView（Chromium < 64 / 部分安卓系统内核）没有 ResizeObserver：
   * 跳过兜底重算（首次 nextTick 同步仍然生效）。
   * ★ 不能让这里抛 TypeError 把整个「我的 / 片库」页拖白屏 ——
   *   legacy-css 判定是按能力（color-mix 等），不是按版本号，
   *   portrait 老内核不会走任何排除分支，必须自己兜。
   */
  if (typeof ResizeObserver === 'function') {
    ro = new ResizeObserver(syncThumb)
    if (trackEl.value) ro.observe(trackEl.value)
  }
})
onBeforeUnmount(() => ro?.disconnect())
</script>

<template>
  <!--
    竖屏专用：横屏 / TV 横屏时 `landscape:hidden` 收起，页面沿用各自既有的横屏导航。
  -->
  <div
    ref="trackEl"
    class="relative mb-4 flex gap-1 rounded-full border border-line bg-card p-1 landscape:hidden"
    role="tablist"
    aria-label="我的与设置"
  >
    <!-- 滑动选中块：画在按钮层下面，按钮文字 z-10 浮在上面 -->
    <span
      v-show="thumbReady"
      aria-hidden="true"
      class="mtabs-thumb absolute top-1 bottom-1 rounded-full bg-accent"
      :style="{ width: thumb.w + 'px', transform: `translateX(${thumb.x}px)` }"
    />
    <button
      v-for="t in TABS"
      :key="t.id"
      type="button"
      role="tab"
      :aria-selected="props.active === t.id"
      class="relative z-10 flex-1 whitespace-nowrap rounded-full px-1 py-1.5 text-sm transition"
      :class="
        props.active === t.id
          ? 'font-medium text-on-accent'
          : 'text-ink-2 hover:text-ink'
      "
      @click="haptic(8); t.go()"
    >
      {{ t.label }}
    </button>
  </div>
</template>

<style scoped>
/*
 * 选中块弹簧位移。reduced-motion / legacy 的全局守卫会把时长压到 0.01ms，
 * 自动退化成瞬切，不需要另写分支。
 */
.mtabs-thumb {
  transition:
    transform 260ms var(--ease-spring),
    width 260ms var(--ease-spring);
}
</style>
