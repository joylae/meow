<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { proxyImage } from '@/api'
import type { VodItem } from '@/api/types'
import PosterImage from './PosterImage.vue'
import VideoPlayer from '@/components/player/VideoPlayer.vue'
import RatingBadge from './RatingBadge.vue'
import { posterBadges } from '@/utils/remarks'
import {
  cancelPosterPreviewKey,
  markPosterPreviewError,
  posterPreviewKey,
  posterPreviewState,
  schedulePosterPreview,
} from '@/stores/posterPreview'

const props = withDefaults(defineProps<{
  item: VodItem
  site: string
  /** 首屏卡：海报 eager 加载 */
  priority?: boolean
  /** 提前 eager 加载（B 站小封面） */
  eager?: boolean
  /** 海报 src 为空时是否允许点击/遥控刷新（父组件已接 refresh 时使用） */
  canRefresh?: boolean
  /**
   * 是否让 PosterImage 自带 detail 缺图回补/刷新（默认 true）。
   * 搜索单站页已有自己的回补与会话快照，传 false 沿用父组件逻辑。
   */
  autoBackfill?: boolean
  /** B 站/红果海报：悬停或聚焦时在海报内按视频原始比例静音预览 */
  previewEnabled?: boolean
  /** B 站单 P 视频：点击直接进播放页（多 P / 番剧 / 直播仍走详情页） */
  directPlay?: boolean
}>(), {
  priority: false,
  eager: false,
  canRefresh: false,
  // ★ 必须显式默认 true：Vue 对未传的 Boolean prop 会转成 false，
  //   否则 props.autoBackfill !== false 恒为 false，首页/分类/空间回补全部失效。
  autoBackfill: true,
  previewEnabled: false,
  directPlay: false,
})
const emit = defineEmits<{ (e: 'open', item: VodItem): void; (e: 'refresh', done?: () => void): void }>()
const router = useRouter()

/** 评分（右上）与集数（左下）分开：豆瓣剧集两者都有时同时显示 */
const badges = computed(() => posterBadges(props.item))
/**
 * 卡下副标题：年份 · 地区。
 *
 * <p>2026-11-30：原来无内容时用全角空格占位（`|| '　'`），于是所有没年份的卡
 * 都白白多出 15px 行高；竖屏 3 列时首屏少露半行。改成无内容直接不渲染。
 */
const metaText = computed(() =>
  [props.item.vod_pubdate || props.item.vod_year, props.item.vod_area].filter(Boolean).join(' · '),
)
const isBiliItem = computed(() => !!(props.item.bili_mid || props.item.bili_face))
const biliAuthor = computed(() => String(props.item.vod_actor || '').trim())
const avatarFailed = ref(false)
const posterFailed = ref(false)
const autoBackfill = computed(() => props.autoBackfill !== false)
const posterSite = computed(() => (autoBackfill.value ? props.site : undefined))
const posterVodId = computed(() => (autoBackfill.value ? String(props.item.vod_id || '') : undefined))
const rootEl = ref<HTMLElement | null>(null)
const actionEl = ref<HTMLButtonElement | null>(null)
const previewKey = computed(() => posterPreviewKey(props.site, props.item))
const previewReady = computed(() =>
  props.previewEnabled
  && posterPreviewState.key === previewKey.value
  && posterPreviewState.status === 'ready'
  && !!posterPreviewState.info,
)
const previewInfo = computed(() => (previewReady.value ? posterPreviewState.info : null))
let tvFocusBound = false

function schedulePreview(): void {
  if (!props.previewEnabled) return
  schedulePosterPreview(props.site, props.item)
}
function cancelPreview(): void {
  cancelPosterPreviewKey(previewKey.value)
}
function onPointerEnter(e: PointerEvent): void {
  if (e.pointerType !== 'mouse') return
  schedulePreview()
}
function onPointerLeave(e: PointerEvent): void {
  if (e.pointerType !== 'mouse') return
  cancelPreview()
}
function onFocusIn(e: FocusEvent): void {
  if (!props.previewEnabled) return
  if (e.target === actionEl.value) schedulePreview()
}
function onFocusOut(e: FocusEvent): void {
  if (!props.previewEnabled) return
  const next = e.relatedTarget as Node | null
  if (!next || !rootEl.value?.contains(next)) cancelPreview()
}
function onTvFocus(): void {
  if (!props.previewEnabled) return
  if (actionEl.value?.classList.contains('meow-tv-focus')) schedulePreview()
  else cancelPreview()
}
function syncTvFocusListener(): void {
  if (typeof window === 'undefined') return
  if (props.previewEnabled && !tvFocusBound) {
    window.addEventListener('meow:tv-focus', onTvFocus)
    tvFocusBound = true
  } else if (!props.previewEnabled && tvFocusBound) {
    window.removeEventListener('meow:tv-focus', onTvFocus)
    tvFocusBound = false
  }
}
function onPreviewError(): void {
  markPosterPreviewError(props.site, props.item)
}

watch(previewKey, (next, prev) => {
  if (prev && prev !== next) cancelPosterPreviewKey(prev)
  if (!props.previewEnabled && posterPreviewState.key === next) cancelPreview()
})
watch(() => props.previewEnabled, syncTvFocusListener)
onMounted(syncTvFocusListener)
onBeforeUnmount(() => {
  if (tvFocusBound) {
    window.removeEventListener('meow:tv-focus', onTvFocus)
    tvFocusBound = false
  }
  cancelPreview()
})
watch(
  () => props.item.vod_id,
  () => {
    avatarFailed.value = false
    posterFailed.value = false
  },
)

function open() {
  emit('open', props.item)
  const biliId = String(props.item.vod_id || '').trim()
  if (
    props.directPlay
    && /^(?:BV[0-9A-Za-z]+|av\d+)$/i.test(biliId)
  ) {
    router.push({
      name: 'play',
      params: { site: props.site },
      query: {
        flag: 'B站视频',
        id: biliId,
        name: props.item.vod_name || '',
        ep: 'P1',
        vod: biliId,
      },
    })
    return
  }
  /*
   * name 必须带上：有些源（实测豆瓣）的 `/detail` 会返回空 list，
   * 详情页拿不到数据时靠这个片名转去搜索页（见 DetailView.load）。
   * 不带的话用户只能对着空白页按返回。
   */
  router.push({
    name: 'detail',
    params: { site: props.site, id: props.item.vod_id },
    query: props.item.vod_name ? { name: props.item.vod_name } : undefined,
  })
}
</script>

<template>
  <!--
    按钮自己必须带 rounded-lg（2026-11-04 用户报「海报聚焦边框要有弧度」）：
    tv-nav 的焦点环是 button 上的 box-shadow，会跟随该元素的 border-radius；
    原来圆角只加在内层 div 上，按钮是直角的，于是环也是直角 ——
    历史页那套（外层就带 rounded-lg）才是对的。

    ★ 2026-12-28 TV 焦点结构重构：
    外层不再是 <button>，改用「非交互容器 + 覆盖整张卡的透明主按钮 + 内容层」：
      - 主按钮 [data-poster-card-action] 和 PosterImage 里的重试/刷新胶囊不再是父子嵌套，
        避免非法嵌套交互元素与遥控器双重焦点语义；
      - 内容层 pointer-events-none，点击统一落到覆盖主按钮；海报失败占位/胶囊自己
        pointer-events-auto，会优先接管点击；
      - 点覆盖按钮只打开详情；点胶囊只重试/刷新，二者不会再串。
  -->
  <div
    ref="rootEl"
    class="poster-card group relative block w-full rounded-lg text-left"
    data-poster-card
    :data-poster-preview-enabled="previewEnabled ? '' : undefined"
    @pointerenter="onPointerEnter"
    @pointerleave="onPointerLeave"
    @focusin="onFocusIn"
    @focusout="onFocusOut"
    @click="open"
  >
    <div class="pointer-events-none relative z-10">
      <div class="surface-1 relative aspect-[2/3] overflow-hidden rounded-lg bg-elevated">
        <PosterImage
          :src="item.vod_pic"
          :alt="item.vod_name"
          :priority="priority"
          :eager="eager"
          :can-refresh="canRefresh"
          :site="posterSite"
          :vod-id="posterVodId"
          :auto-fill="autoBackfill"
          img-class="transition duration-300 group-hover:brightness-110"
          @state="posterFailed = $event"
          @refresh="$emit('refresh', $event)"
        />

        <!--
          海报聚焦/悬停预览：保持原始视频比例（VideoPlayer feedMode 固定
          object-contain），不拉伸、不裁切、不加模糊填充；整层 pointer-events-none，
          不新增焦点节点，点击仍落回海报主按钮打开详情。
        -->
        <div
          v-if="previewReady && previewInfo"
          class="pointer-events-none absolute inset-0 overflow-hidden bg-black"
          data-poster-preview
          aria-hidden="true"
        >
          <VideoPlayer
            :key="previewInfo.src"
            :src="previewInfo.src"
            :play-format="previewInfo.format || undefined"
            :poster="item.vod_pic ? proxyImage(item.vod_pic) : undefined"
            :title="item.vod_name"
            :auto-play="true"
            :muted-fallback="true"
            :force-muted="true"
            :feed-mode="true"
            @error="onPreviewError"
          />
        </div>

        <!--
          备注角标：评分（右上）+ 集数/备注（左下），样式在 tokens.css 的 .poster-badge。
          两者都有时同时显示，例如「8.1」+「30集全」。
        -->
        <span v-if="badges.remark" class="poster-badge font-medium">{{ badges.remark }}</span>
        <RatingBadge :item="item" :site="site" class="poster-badge poster-badge--score font-medium" />

        <!--
          hover 播放按钮：纯视觉层，必须 pointer-events-none。
          加载失败时隐藏，否则鼠标一悬停就把失败占位和重试入口盖掉。
        -->
        <div
          v-if="!posterFailed"
          v-show="!previewReady"
          class="pointer-events-none absolute inset-0 grid place-items-center bg-black/20 zoom-fade"
        >
          <span class="grid h-12 w-12 place-items-center rounded-full bg-accent/90 text-on-accent shadow-lg">
            <svg class="ml-0.5 h-5 w-5" viewBox="0 0 24 24" fill="currentColor">
              <path d="M8 5v14l11-7z" />
            </svg>
          </span>
        </div>

        <!-- 底部渐变 -->
        <div
          class="pointer-events-none absolute inset-x-0 bottom-0 h-16 bg-gradient-to-t from-black/80 to-transparent"
        />
      </div>

      <div class="mt-2 px-0.5">
        <div class="poster-title truncate font-medium text-ink group-hover:text-accent">
          {{ item.vod_name }}
        </div>
        <!-- 2026-11-18：标题与年份之间 2px → 4px，两行字不再糊成一块 -->
        <div
          v-if="metaText"
          class="poster-meta mt-1 truncate text-[11px] text-ink-3 max-sm:mt-0.5 max-sm:text-[10px]"
        >
          {{ metaText }}
        </div>
        <div
          v-if="isBiliItem && biliAuthor"
          class="mt-1 flex min-w-0 items-center gap-1.5 text-[11px] text-ink-3 max-sm:mt-0.5 max-sm:text-[10px]"
        >
          <img
            v-if="item.bili_face && !avatarFailed"
            :src="proxyImage(item.bili_face)"
            alt=""
            class="h-4 w-4 shrink-0 rounded-full bg-card object-cover"
            decoding="async"
            referrerpolicy="no-referrer"
            @error="avatarFailed = true"
          />
          <span
            v-else
            class="grid h-4 w-4 shrink-0 place-items-center rounded-full bg-accent/20 text-[9px] font-medium text-accent"
          >{{ biliAuthor.slice(0, 1) }}</span>
          <span class="min-w-0 truncate">{{ biliAuthor }}</span>
        </div>
      </div>
    </div>

    <button
      ref="actionEl"
      type="button"
      data-poster-card-action
      class="absolute inset-0 z-0 rounded-lg outline-none"
      :aria-label="`打开 ${item.vod_name}`"
      @click.stop="open"
    ></button>
  </div>
</template>