<script setup lang="ts">
import type { Episode } from '@/api/types'

defineProps<{ episode: Episode; full?: boolean }>()
</script>

<template>
  <span class="ep-label flex min-w-0 items-center gap-2 text-left">
    <span class="shrink-0 font-medium text-accent">{{ episode.badge || episode.name }}</span>
    <span v-if="episode.title" class="min-w-0" :class="full ? 'break-words' : 'episode-subtitle truncate'">{{ episode.title }}</span>
  </span>
</template>

<style scoped>
:global(button.meow-tv-focus .episode-subtitle),
:global(button:focus-visible .episode-subtitle) {
  white-space: normal;
  overflow-wrap: anywhere;
}
</style>
