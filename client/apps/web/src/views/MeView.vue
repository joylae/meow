<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import HistoryView from './HistoryView.vue'
import FavoritesView from './FavoritesView.vue'
import MeTabs from '@/components/common/MeTabs.vue'
import { useSwipeTabs } from '@/composables/useSwipeTabs'
import { isLandscapeViewport } from '@/compat/deviceForm'

/**
 * 「我的」：历史 + 收藏 + 片库（片库是入口页签）为一个一级入口
 * （2026-11-12 用户口径）。
 *
 * <p><b>为什么不是两张跳转卡片</b>：手机底栏加「我的」的目的就是少一次点击。
 * 做成卡片再点一次等于「…菜单 → 历史」换个地方，白加一格。
 * 所以历史/收藏用分段控件直接内嵌两个视图（`embedded`），点一下就到。
 *
 * <p><b>统一胶囊栏</b>（2026-12-31）：竖屏底栏把「设置」换成「音乐」后，
 * 设置 / 历史 / 收藏 / 片库 / 私密空间合并进同一条 MeTabs 胶囊（顺序固定），
 * 并在设置页、片库页、私密空间页同步常显；横屏与横屏 TV 隐藏，保持原导航。
 *
 * <p><b>为什么片库是路由不是内嵌</b>：LibraryView 的目录层级写在 URL query
 * 里并会整体覆盖 `router.replace({query})`，内嵌会把「我的」的 `?tab=` 抹掉
 * （翻两层目录页签就跳回历史）。所以片库保持独立路由，页签只做入口；
 * 片库页顶部也渲染同一条页签栏（MeTabs），三个分区在哪都可见。
 *
 * <p><b>为什么只挂一个</b>：两个视图各自有回源补封面、收藏更新检查、
 * TV 菜单注册、滚动恢复等副作用，同时挂着会互相抢（tvMenu 后注册的覆盖前面的，
 * useReturnRestore 两套 key 同时保存）。`v-if` 切换 = 只留当前分区在跑。
 *
 * <p><b>为什么分区写进 query</b>：从「我的」点进详情再返回，组件会重新挂载；
 * 不写 query 就会弹回「历史」，用户刚才在收藏里翻的位置就丢了。
 * 用 `replace` 而不是 `push`：切分区不该在返回栈里多一层。
 */
type Tab = 'history' | 'favorites'

const route = useRoute()
const router = useRouter()

const tabFromQuery = (v: unknown): Tab => (v === 'favorites' ? 'favorites' : 'history')
const tab = ref<Tab>(tabFromQuery(route.query.tab))

watch(
  () => route.query.tab,
  (v) => {
    const next = tabFromQuery(v)
    if (next !== tab.value) tab.value = next
  },
)

// 进页面先同步一次（深链 / 从详情返回都走这里）
onMounted(() => {
  tab.value = tabFromQuery(route.query.tab)
})

/*
 * 左右滑动切换页签（2026-11-30，用户口径「这个页面增加左右滑动切换」）。
 *
 * 顺序：历史 → 收藏 → 片库。片库是独立路由，滑过去是 replace 跳转
 * （不是内嵌，原因见文件头）；到片库页后它自己也挂了同一条 MeTabs 与手势。
 */
const rootEl = ref<HTMLElement | null>(null)

function goTab(next: 'history' | 'favorites' | 'library') {
  if (next === 'library') {
    // ★ push 而非 replace（2026-12-02）：片库是独立路由，从「我的」进去要压一条
    //   历史，否则手机竖屏手势返回会跳过「我的」直接退到进入前的页面。
    //   history/favorites 是同页 tab，仍用 replace（tab 切换不压历史）。
    void router.push({ name: 'library' })
    return
  }
  void router.replace(next === 'favorites' ? { name: 'me', query: { tab: 'favorites' } } : { name: 'me' })
}

useSwipeTabs(rootEl, {
  // 页签是竖屏专属：横屏用顶栏进入，手势同步禁用，避免"页签藏了还能无声切页"
  enabled: () => !isLandscapeViewport(),
  onPrev: () => {
    if (tab.value === 'favorites') goTab('history')
  },
  onNext: () => {
    // 历史 → 收藏 → 片库
    goTab(tab.value === 'history' ? 'favorites' : 'library')
  },
})
</script>

<template>
  <div ref="rootEl" class="mx-auto max-w-[1600px] px-6 py-6 max-sm:px-3 max-sm:py-4">
    <!-- 统一胶囊栏：设置 / 历史 / 收藏 / 片库 / 私密空间（竖屏专属，横屏隐藏） -->
    <MeTabs :active="tab" />
    <!-- 横屏/TV 沿用的原入口：统一胶囊横屏隐藏时仍保留设置与私密空间，不改横屏布局 -->
    <div class="mb-1 hidden items-center justify-end gap-2 landscape:flex">
      <button
        type="button"
        class="shrink-0 rounded-full border border-line bg-card px-3 py-1 text-xs text-ink-2 transition hover:border-accent/40 hover:text-accent"
        title="设置"
        @click="router.push({ name: 'settings' })"
      >
        ⚙ 设置
      </button>
      <button
        type="button"
        class="shrink-0 rounded-full border border-line bg-card px-3 py-1 text-xs text-ink-2 transition hover:border-accent/40 hover:text-accent"
        title="PIN 门禁的私密收藏/历史（仅本机）"
        @click="router.push({ name: 'privateSpace' })"
      >
        🔒 私密空间
      </button>
    </div>

    <HistoryView v-if="tab === 'history'" embedded />
    <FavoritesView v-else embedded />
  </div>
</template>
