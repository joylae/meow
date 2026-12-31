import { ref, shallowRef } from 'vue'
import { currentShell } from '@/compat/shell'
import { attachVod, bindScreenLock, canPlayVodNatively } from './libmedia'

export function supportsWebVod() {
  return currentShell() === 'web' && typeof ResizeObserver !== 'undefined' && typeof BigInt === 'function'
}

export function useWebVod(
  props: { src: string; playFormat?: string },
  onError: (message: string) => void,
  hint: (message: string) => void,
) {
  const webVod = supportsWebVod()
  const vodHost = ref<HTMLDivElement>()
  const releaseVod = shallowRef<() => void>()
  let releaseScreen: (() => void) | undefined

  function start(video: HTMLVideoElement, url: string, beforeNative: () => void) {
    if (!webVod || !vodHost.value) return false
    releaseScreen = bindScreenLock(video)
    if (canPlayVodNatively(video, url, props.playFormat)) {
      beforeNative()
      video.src = url
    } else {
      releaseVod.value = attachVod(video, vodHost.value, url, props.playFormat, onError, hint)
    }
    return true
  }

  function fallback(video: HTMLVideoElement, position: number) {
    const url = video.getAttribute('src')
    if (!webVod || releaseVod.value || !vodHost.value || !url || url !== props.src) return false
    video.removeAttribute('src')
    video.load()
    releaseVod.value = attachVod(video, vodHost.value, url, props.playFormat, onError, hint)
    if (position > 0) video.currentTime = position
    return true
  }

  function stop() {
    releaseScreen?.()
    releaseScreen = undefined
    releaseVod.value?.()
    releaseVod.value = undefined
  }

  function enterVideoFullscreen(video?: HTMLVideoElement) {
    const active = releaseVod.value ? vodHost.value?.shadowRoot?.querySelector('video') : video
    const v = active as (HTMLVideoElement & {
      webkitSupportsFullscreen?: boolean
      webkitEnterFullscreen?: () => void
    }) | undefined
    if (!v?.webkitEnterFullscreen || v.webkitSupportsFullscreen === false) return false
    try {
      v.webkitEnterFullscreen()
      return true
    } catch {
      return false
    }
  }

  return { webVod, vodHost, releaseVod, start, fallback, stop, enterVideoFullscreen }
}
