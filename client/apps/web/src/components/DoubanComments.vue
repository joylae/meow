<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { proxyImage, request } from '@/api'

interface ShortComment {
  id: string
  uname: string
  avatar: string
  rating: number
  votes: number
  time: string
  location?: string
  content: string
}

const props = defineProps<{ id?: string; title?: string; year?: string | number; lib?: string; direct?: boolean }>()
const sentinel = ref<HTMLElement>()
const comments = ref<ShortComment[]>([])
const seenIds = new Set<string>()
const total = ref(0)
const page = ref(0)
const expanded = ref<Record<string, boolean>>({})
const busy = ref(false)
let subject = props.id
let observer: IntersectionObserver | undefined

async function load() {
  if (busy.value) return
  busy.value = true
  try {
    const next = page.value + 1
    const q = new URLSearchParams({ sort: 'hot', page: String(next) })
    if (subject) q.set('id', subject)
    else if (props.title) {
      q.set('title', props.title)
      if (props.year) q.set('year', String(props.year))
      if (props.lib) q.set('lib', props.lib)
    } else return
    const result = await request<{ ok: boolean; subjectId: string; total: number; comments: ShortComment[] }>(
      '/api/douban/comments?' + q,
    )
    if (!result.ok) return
    subject = result.subjectId || subject
    page.value = next
    total.value = result.total
    for (const comment of result.comments) {
      if (comment.id && seenIds.has(comment.id)) continue
      seenIds.add(comment.id)
      comments.value.push(comment)
    }
  } catch {
    // 短评源可能限流，保留翻页前的可读内容。
  } finally {
    busy.value = false
  }
}

function stop() {
  observer?.disconnect()
  window.removeEventListener('scroll', check, true)
  window.removeEventListener('resize', check)
}

function enter() {
  stop()
  if (!page.value) void load()
}

function check() {
  const box = sentinel.value?.getBoundingClientRect()
  if (box && box.top < window.innerHeight + 320 && box.bottom > -320) enter()
}

onMounted(() => {
  if (typeof IntersectionObserver !== 'undefined') {
    observer = new IntersectionObserver(entries => {
      if (entries.some(e => e.isIntersecting)) enter()
    }, { rootMargin: '320px' })
    if (sentinel.value) observer.observe(sentinel.value)
  } else {
    window.addEventListener('scroll', check, true)
    window.addEventListener('resize', check)
    check()
  }
})
onBeforeUnmount(stop)
</script>

<template>
  <div ref="sentinel" />
  <section v-if="page && (direct || total || comments.length)" class="mt-6 space-y-3" aria-label="豆瓣短评">
    <h2 class="font-semibold">豆瓣短评 <span class="text-sm text-ink-3">{{ total }}</span></h2>
    <p v-if="!total && !comments.length" class="text-sm text-ink-3">暂无短评</p>
    <article v-for="c in comments" :key="c.id" class="flex gap-3 rounded-panel bg-card p-4 max-sm:p-3">
      <img v-if="c.avatar" :src="proxyImage(c.avatar)" alt="" loading="lazy" class="h-9 w-9 shrink-0 rounded-full">
      <div class="min-w-0 flex-1">
        <div class="flex flex-wrap items-center gap-2 text-xs text-ink-3">
          <strong class="text-sm text-ink">{{ c.uname }}</strong>
          <span v-if="c.rating >= 1 && c.rating <= 5" class="text-amber-500">{{ '★'.repeat(c.rating) }}</span>
          <time>{{ c.time }}</time>
          <span v-if="c.location">{{ c.location }}</span>
          <span v-if="c.votes > 0" class="ml-auto">{{ c.votes }} 有用</span>
        </div>
        <p class="mt-1 whitespace-pre-wrap break-words text-sm leading-relaxed">{{ c.content.length > 180 && !expanded[c.id] ? c.content.slice(0, 180) + '…' : c.content }}</p>
        <button v-if="c.content.length > 180" type="button" class="mt-1 text-xs text-accent" @click="expanded[c.id] = !expanded[c.id]">
          {{ expanded[c.id] ? '收起' : '展开全文' }}
        </button>
      </div>
    </article>
    <button v-if="page < 50 && page * 20 < total" type="button" class="w-full rounded-md bg-card py-2 text-sm text-accent" @click="load">
      {{ busy ? '加载中…' : '加载更多评论' }}
    </button>
  </section>
</template>
