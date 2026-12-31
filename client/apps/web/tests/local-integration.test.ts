import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { expect, it } from 'vitest'

const read = (path: string) => readFileSync(resolve(__dirname, '..', path), 'utf8')
const server = (path: string) => read('../../../server/host/src/shared/' + path)

it('片库只给网页 OpenList 的普通 MKV 加直连标记，不覆盖 HLS 地址', () => {
  const play = read('src/views/PlayView.vue')
  expect(play).toContain('const webVod = supportsWebVod()')
  expect(play).toMatch(/webVod && isLibraryPlay.value && !libraryHls.value && libraryLib.value === 'openlist' && .*mkv/)
  expect(play).toContain("if (openListMkv.value) return libraryStream(libraryLib.value, libraryFile.value) + '&libmedia=1'")
  expect(play).toContain('if (libraryPollTimer !== timer) return')
  expect(play).toContain('stopLibraryPoll()\n  void cancelTranscode(old)')
  expect(play).toContain('cancelTranscode({ lib, path: file, copy, start: startAt })')
})

it('列表、详情、续播、搜索共用评分匹配，聚合搜索保留评分判据', () => {
  for (const view of ['HomeView', 'DetailView']) {
    expect(read('src/views/' + view + '.vue')).toContain('= useRating(')
  }
  for (const view of ['components/common/PosterCard', 'views/SearchView']) {
    expect(read('src/' + view + '.vue')).toContain('<RatingBadge ')
  }
  const api = server('ApiServer.java')
  for (const key of ['vod_score', 'vod_year', 'type_name']) {
    expect(api).toContain('.put("' + key + '", item.optString("' + key + '"')
    expect(read('src/views/SearchView.vue')).toContain(key + ': s.' + key)
  }
  expect(api).toContain('Scrape.searchCandidates(title, "1".equals(q.get("ratings")))')
  expect(server('core/Scrape.java')).toContain('item.put("score", rating.optDouble("value", 0))')
  expect(server('sources/DoubanSource.java')).toContain('double sc = score(d)')
})

it('只有弹幕显示区域下限为 10%，字幕避让不能扩大区域', () => {
  const settings = read('src/views/SettingsView.vue')
  expect(read('src/main.ts')).toContain('await startPrefsSync(syncedAtKey)')
  expect(settings).toContain('if (dmBlockInput.value === prefs.value.danmakuBlock)')
  expect(settings).toContain('const areaOptions = [0.1,')
  expect(settings).toContain('const opacityOptions = [1, 0.9, 0.75, 0.5]')
  const player = read('src/components/player/VideoPlayer.vue')
  for (const [key, min] of Object.entries({ area: 10, opacity: 20, scale: 70 })) {
    expect(player).toMatch(new RegExp('min="' + min + '"[^>]*:value="dmOpts\\.' + key + ' \\* 100"'))
  }
  expect(player).toContain('prefs.value.danmakuBlock ?? props.dmBlockWords')
  expect(player).toContain('Math.min(base, Math.max(0.35, base * 0.72))')
})

it('两种 Web 镜像都从同一官方提交提供播放器和校验过的 WASM', () => {
  const docker = read('../../../deploy/docker/Dockerfile.web')
  const rev = docker.match(/ARG LIBMEDIA_REV=([a-f0-9]{40})/)?.[1]
  expect(rev).toBeTruthy()
  const assets = '/assets/libmedia-' + rev!.slice(0, 7)
  expect(read('src/components/player/libmedia.ts')).toContain(assets)
  expect(docker).toContain('COPY --from=libmedia /player/ /usr/share/nginx/html' + assets + '/')
  expect(docker).toContain('sha256sum -c /tmp/libmedia.sha256')
  expect(docker).toContain('COPYING.LGPLv3')
  expect(docker).not.toContain('git apply')
})
