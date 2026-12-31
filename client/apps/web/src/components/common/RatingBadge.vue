<script setup lang="ts">
import { onMounted, onBeforeUnmount, ref } from 'vue'
import type { VodItem } from '@/api/types'
import { useRating } from '@/utils/rating'

const props = defineProps<{ item: VodItem; site: string }>()
const badge = ref<HTMLElement>()
const visible = ref(false)
const score = useRating(() => props.item, () => props.site, () => visible.value)
let observer: IntersectionObserver | undefined
onMounted(() => {
  const card = badge.value?.parentElement
  if (!card || typeof IntersectionObserver === 'undefined') {
    visible.value = true
    return
  }
  observer = new IntersectionObserver(([entry]) => {
    if (!entry.isIntersecting) return
    visible.value = true
    observer?.disconnect()
  })
  observer.observe(card)
})
onBeforeUnmount(() => observer?.disconnect())
</script>

<template>
  <span ref="badge" v-show="score">{{ score }}</span>
</template>
