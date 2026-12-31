import { onBeforeUnmount, onMounted, ref } from 'vue'
import type { RemoteState } from '@/api/remote'
import {
  musicPlayer as player, nextTrack, prevTrack, playQueueItem, removeQueueItem, seekToMs, setVolume, togglePlay,
} from '@/stores/musicPlayer'

export const remoteDialog = ref(false)
export const remotePaired = ref(false)

interface Choice {
  key: string
  label: string
  pick: () => void
  remove?: () => void
}

interface Controls {
  media?: () => RemoteState
  choices?: () => { list: string; items: Choice[] } | undefined
  searchSong?: (text: string) => void
  askAi?: (text: string) => void
}

let controls: Controls | undefined

export function useRemoteControls(source: Controls) {
  onMounted(() => { controls = source })
  onBeforeUnmount(() => {
    if (controls === source) controls = undefined
  })
}

export function searchSong(text: string) {
  controls?.searchSong?.(text)
}

export function askAi(text: string) {
  controls?.askAi?.(text)
}

function musicState(): RemoteState | undefined {
  const t = player.current
  if (!t) return
  return {
    kind: 'music', title: [t.title, t.artists?.join(' / ')].filter(Boolean).join(' · '),
    seekable: player.output?.provider !== 'xiaomi',
    playing: player.playing, position: player.positionMs / 1000, duration: player.durationMs / 1000,
    volume: Math.round(player.volume * 100),
  }
}

function musicQueue() {
  if (!player.queue.length) return
  const start = Math.max(0, player.index - 4)
  return {
    list: '播放队列 · ' + player.queue.length,
    items: player.queue.slice(start, start + 32).map((track, i) => {
      const n = i + start
      return {
        key: n + ':' + track.id,
        label: (n === player.index ? '▶ ' : (n + 1) + '. ') + track.title,
        pick: () => playQueueItem(n),
        remove: () => removeQueueItem(n),
      }
    }),
  }
}

let revision = Date.now()
let lastKeys = ''

function currentList() {
  const result = controls?.choices?.() ?? (controls?.media ? undefined : musicQueue())
  const keys = JSON.stringify([result?.list, result?.items.map(i => i.key)])
  if (keys !== lastKeys) {
    revision++
    lastKeys = keys
  }
  return result
}

export function screenState(): RemoteState {
  const media = controls?.media?.() ?? musicState() ?? { title: '猫窝' }
  const result = currentList()
  return {
    ...media,
    title: media.title.slice(0, 120),
    position: Math.floor(media.position || 0),
    duration: Math.floor(media.duration || 0),
    list: result?.list,
    choices: result?.items.map((item, i) => ({
      id: revision + '-' + i, label: item.label.slice(0, 88), removable: !!item.remove,
    })),
  }
}

export function controlMedia(key: string, value: string) {
  if (key === 'pick' || key === 'remove') {
    const list = currentList()
    const [version, i] = value.split('-').map(Number)
    // 搜索结果会随新站点返回而重排，旧手机列表里的下标不能用于新列表。
    const item = version === revision && list?.items[i]
    if (item) key === 'pick' ? item.pick() : item.remove?.()
  } else if (controls?.media) {
    window.dispatchEvent(new CustomEvent('meow-remote-media', { detail: key }))
  } else if (player.current) {
    if (key === 'play_pause') void togglePlay()
    else if (key === 'prev') void prevTrack()
    else if (key === 'next') void nextTrack()
    else if (key === 'seek_back' || key === 'seek_forward') seekToMs(player.positionMs + (key === 'seek_back' ? -10000 : 10000))
    else if (key === 'volume_up' || key === 'volume_down') setVolume(player.volume + (key === 'volume_up' ? 0.05 : -0.05))
  }
}
