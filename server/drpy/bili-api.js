// B 站（bilibili）接口客户端与 DASH/MPD 生成（bili: 引擎专用）
//
// 纯 Node、无第三方依赖；HTTP / Cookie 由 bili-host.js 注入（测试可替换 transport）。
// 参考开源实现：
//   · PiliPlus（GPL-3.0）lib/http/*.dart、lib/utils/wbi_sign.dart
//   · newBV（MIT）BiliHttpApi.kt / ApiSign.kt / LoginRepository.kt
// 只使用 Web 端公开接口（含 seg.so 弹幕 protobuf 与直播 WebSocket 公开协议），
// 不依赖 App 签名 / gRPC。

'use strict'

const nodeCrypto = require('crypto')
const host = require('./bili-host')
const danmakuProto = require('./bili-danmaku-proto')

const API = 'https://api.bilibili.com'
const PASSPORT = 'https://passport.bilibili.com'
const LIVE_BASE = 'https://api.live.bilibili.com'
const VC_BASE = 'https://api.vc.bilibili.com'
// B 站官方「高能进度条」数据（原 api.bilibili.com/pbp/data 已 404，现走 bvc 域名）
const PBP_BASE = 'https://bvc.bilivideo.com'
const REFERER = 'https://www.bilibili.com'
const LIVE_REFERER = 'https://live.bilibili.com'

const ACCOUNT_TID = '__bili_account__'
const MESSAGE_TID = '__bili_messages__'
// archive/related 单页候选上限；官方接口通常返回约 40 条，且没有分页参数。
const BILI_RELATED_LIMIT = 40

/** WBI 混淆表（与 PiliPlus wbi_sign.dart / newBV ApiSign.kt 一致） */
const MIXIN_TAB = [
  46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35,
  27, 43, 5, 49, 33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13,
  37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
  22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36, 20, 34, 44, 52,
]

const QUALITY_NAMES = {
  6: '240P 极速',
  16: '360P 流畅',
  32: '480P 清晰',
  64: '720P 高清',
  74: '720P60 高帧率',
  80: '1080P 高清',
  112: '1080P+ 高码率',
  116: '1080P60 高帧率',
  120: '4K 超清',
  125: 'HDR 真彩',
  126: '杜比视界',
  127: '8K 超高清',
}

const RANK_ZONES = [
  { n: '全站', v: '0' },
  { n: '动画', v: '1005' },
  { n: '音乐', v: '1003' },
  { n: '舞蹈', v: '1004' },
  { n: '游戏', v: '1008' },
  { n: '知识', v: '1010' },
  { n: '科技', v: '1012' },
  { n: '运动', v: '1018' },
  { n: '汽车', v: '1013' },
  { n: '美食', v: '1020' },
  { n: '动物', v: '1024' },
  { n: '鬼畜', v: '1007' },
  { n: '时尚', v: '1014' },
  { n: '娱乐', v: '1002' },
  { n: '影视', v: '1001' },
]

const HOME_CLASSES = [
  { type_id: ACCOUNT_TID, type_name: '配置' },
  { type_id: MESSAGE_TID, type_name: '消息' },
  { type_id: 'recommend', type_name: '推荐' },
  { type_id: 'popular', type_name: '热门' },
  { type_id: 'weekly', type_name: '每周必看' },
  { type_id: 'precious', type_name: '入站必刷' },
  { type_id: 'ranking', type_name: '排行榜' },
  { type_id: 'rank', type_name: '分区' },
  { type_id: 'dynamic', type_name: '动态' },
  { type_id: 'bangumi', type_name: '番剧' },
  { type_id: 'cinema', type_name: '影视' },
  { type_id: 'live', type_name: '直播' },
  { type_id: 'follow', type_name: '追番' },
  { type_id: 'favorite', type_name: '收藏' },
  { type_id: 'history', type_name: '历史' },
  { type_id: 'later', type_name: '稍后再看' },
]

const HOME_FILTERS = {
  rank: [{ key: 'rid', name: '分区', value: RANK_ZONES }],
  follow: [{
    key: 'type',
    name: '类型',
    value: [
      { n: '番剧', v: '1' },
      { n: '电影', v: '2' },
      { n: '纪录片', v: '3' },
      { n: '电视剧', v: '4' },
      { n: '综艺', v: '5' },
      { n: '国创', v: '6' },
    ],
  }],
  bangumi: [{
    key: 'season_type',
    name: '类型',
    value: [{ n: '番剧', v: '1' }, { n: '国创', v: '4' }],
  }],
  cinema: [{
    key: 'season_type',
    name: '类型',
    value: [
      { n: '电影', v: '2' },
      { n: '纪录片', v: '3' },
      { n: '剧集', v: '5' },
      { n: '综艺', v: '7' },
    ],
  }],
}

class BiliError extends Error {
  constructor(code, message) {
    super(message || ('B 站接口错误（code ' + code + '）'))
    this.name = 'BiliError'
    this.biliCode = code
  }
}

function md5(s) {
  return nodeCrypto.createHash('md5').update(String(s), 'utf8').digest('hex')
}

function decodeEntities(s) {
  return String(s == null ? '' : s)
    .replace(/&amp;/g, '&')
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&#39;|&apos;/g, "'")
    .replace(/&#(\d+);/g, (_, n) => {
      const code = parseInt(n, 10)
      return Number.isFinite(code) && code > 0 ? String.fromCharCode(code) : _
    })
}

function cleanText(s) {
  return decodeEntities(String(s == null ? '' : s).replace(/<[^>]*>/g, ' '))
    .replace(/\s+/g, ' ')
    .trim()
}

function cleanMultiline(s) {
  return decodeEntities(String(s == null ? '' : s).replace(/<br\s*\/?>/gi, '\n').replace(/<[^>]*>/g, ''))
    .replace(/\r\n?/g, '\n')
    .replace(/[ \t]+\n/g, '\n')
    .replace(/\n{3,}/g, '\n\n')
    .trim()
}

function normalizePic(u) {
  let s = String(u == null ? '' : u).trim()
  if (!s) return ''
  if (s.startsWith('//')) s = 'https:' + s
  if (/^http:\/\/([^/]*\.(?:hdslb\.com|bilibili\.com|biliimg\.com))/i.test(s)) {
    s = 'https://' + s.slice(7)
  }
  // B 站封面原图常是 1280x720/1920x1080 大图（实测单张 ~589KB，首页卡片墙首屏会拉数 MB）。
  // 封面/直播封面走 CDN 缩略图后缀（960x540 WebP，实测 ~73KB，清晰度仍够 2:3 卡片裁切）；
  // 头像（/bfs/face/）不套 16:9 裁切，避免把脸裁坏。
  try {
    const parsed = new URL(s)
    const host = parsed.hostname.toLowerCase()
    const isBili = host === 'hdslb.com' || host.endsWith('.hdslb.com')
      || host === 'biliimg.com' || host.endsWith('.biliimg.com')
    const isCover = /\/(?:bfs\/)?(?:archive|live)\//i.test(parsed.pathname)
      && /\.(?:jpe?g|png|webp)$/i.test(parsed.pathname)
      && !parsed.pathname.includes('@')
    if (isBili && isCover) {
      return parsed.origin + parsed.pathname + '@960w_540h_1c.webp' + parsed.search
    }
  } catch (_) { /* 非标准 URL 保持原样 */ }
  return s
}

function formatCount(n) {
  const v = Number(n) || 0
  if (v >= 1e8) return (v / 1e8).toFixed(v >= 1e9 ? 0 : 1).replace(/\.0$/, '') + '亿'
  if (v >= 1e4) return (v / 1e4).toFixed(v >= 1e5 ? 0 : 1).replace(/\.0$/, '') + '万'
  return String(Math.max(0, Math.round(v)))
}

function formatDuration(sec) {
  const s = Math.max(0, Math.round(Number(sec) || 0))
  const h = Math.floor(s / 3600)
  const m = Math.floor((s % 3600) / 60)
  const r = s % 60
  const mm = String(m).padStart(2, '0')
  const rr = String(r).padStart(2, '0')
  return h > 0 ? h + ':' + mm + ':' + rr : m + ':' + rr
}

function formatTime(ts) {
  const n = Number(ts) || 0
  if (!n) return ''
  const d = new Date(n * 1000)
  if (!Number.isFinite(d.getTime())) return ''
  const now = Date.now()
  const diff = Math.max(0, Math.floor((now - d.getTime()) / 1000))
  if (diff < 60) return '刚刚'
  if (diff < 3600) return Math.floor(diff / 60) + '分钟前'
  if (diff < 86400) return Math.floor(diff / 3600) + '小时前'
  if (diff < 86400 * 30) return Math.floor(diff / 86400) + '天前'
  const y = d.getFullYear()
  const m = String(d.getMonth() + 1).padStart(2, '0')
  const day = String(d.getDate()).padStart(2, '0')
  return y + '-' + m + '-' + day
}

/** 卡片/详情展示用的完整发布日期（YYYY-MM-DD）；以前只有 vod_year，卡片下方只剩一个「2026」。 */
function formatDate(ts) {
  const n = Number(ts) || 0
  if (!n) return ''
  const d = new Date(n * 1000)
  if (!Number.isFinite(d.getTime())) return ''
  return d.getFullYear() + '-' + String(d.getMonth() + 1).padStart(2, '0') + '-' + String(d.getDate()).padStart(2, '0')
}

function sanitizeLabel(s) {
  return String(s == null ? '' : s)
    .replace(/[\r\n]+/g, ' ')
    .replace(/[$#|]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
}

function mapBiliCode(code, message) {
  const c = Number(code)
  const m = cleanText(message || '')
  if (c === -101) return '需要登录 B 站账号（请到首页「配置」扫码登录或填写 Cookie）'
  if (c === -401) return 'B 站风控校验未通过（-401）：请稍后重试；如仍失败请重新扫码登录或检查 Cookie 是否完整'
  if (c === -403) return '账号权限不足或当前操作被拒绝（-403）'
  if (c === -412) return 'B 站风控拦截（-412）：请求过于频繁或环境异常，请稍后重试；登录 Cookie 可降低触发概率'
  if (c === -352) return 'B 站风控校验失败（-352）：请稍后重试或登录 Cookie'
  if (c === -509) return '请求过于频繁，请稍后再试（-509）'
  if (c === -10403) return '该内容受地区或权限限制（-10403），当前账号不可观看'
  if (c === -404) return '内容不存在或已下架（-404）'
  if (c === -400) return 'B 站接口请求参数有误（-400）'
  if (c === 87007 || c === 87008) return '该内容需要充电专属或大会员权限'
  if (c === 12002) return '该视频已关闭评论区'
  if (c === 12006) return '评论不存在或已被删除'
  if (c === 12008) return '已经举报过这条评论'
  if (c === 12019) return '举报过于频繁，请稍后再试'
  if (c === 36201) return '举报的弹幕不存在或已被删除'
  if (c === 36203) return '举报原因类型错误'
  if (c === 36204) return '已经举报过这条弹幕'
  if (c === 36701) return '弹幕包含被禁止的内容'
  if (c === 36702) return '弹幕长度超过 100 字'
  if (c === 36703) return '发送频率过快，请稍后再试'
  if (c === 36705) return '账号等级不足，不能发送弹幕'
  if (c === 36711) return '该视频禁止发送弹幕'
  if (c === 36712) return '等级 1 账号弹幕最多 20 字'
  if (c === 36715) return '今日发送弹幕数量已达上限'
  if (c === 65004) return '取消点赞失败：之前没有点赞过'
  if (c === 65006) return '已经点赞过了'
  if (c === 11201) return '已经收藏过了'
  if (c === 11202) return '已经取消收藏了'
  if (c === 11203) return '收藏夹已满'
  return 'B 站接口错误：' + (m || '未知错误') + '（code ' + c + '）'
}

/** WBI：把 img_key + sub_key 按混淆表取前 32 位得到 mixinKey。 */
function mixinKey(imgKey, subKey) {
  const orig = String(imgKey || '') + String(subKey || '')
  let out = ''
  for (let i = 0; i < MIXIN_TAB.length; i++) out += orig.charAt(MIXIN_TAB[i])
  return out.slice(0, 32)
}

/** 按 WBI 规则签名，返回完整 query（含 wts / w_rid）。 */
function signParams(params, key, nowSec) {
  const p = Object.assign({}, params || {})
  p.wts = Math.floor((nowSec == null ? Date.now() / 1000 : nowSec))
  const query = Object.keys(p)
    .filter((k) => p[k] !== undefined && p[k] !== null)
    .sort()
    .map((k) => encodeURIComponent(k) + '=' + encodeURIComponent(String(p[k]).replace(/[!'()*]/g, '')))
    .join('&')
  const w_rid = md5(query + key)
  return query + '&w_rid=' + w_rid
}

/** 从 Set-Cookie 头文本里提取登录所需 Cookie（兼容多行与逗号合并两种形态）。 */
function extractBiliCookies(raw) {
  const text = String(raw || '')
  if (!text) return ''
  const names = ['DedeUserID__ckMd5', 'DedeUserID', 'SESSDATA', 'bili_jct', 'sid']
  const got = {}
  const re = /(?:^|[\r\n,;]\s*)(DedeUserID__ckMd5|DedeUserID|SESSDATA|bili_jct|sid)=([^;\r\n,]*)/g
  let m
  while ((m = re.exec(text)) !== null) {
    if (!got[m[1]] && m[2]) got[m[1]] = m[2]
  }
  const parts = []
  for (const n of names) {
    if (got[n]) parts.push(n + '=' + got[n])
  }
  return parts.join('; ')
}

function xmlEscape(s) {
  return String(s == null ? '' : s)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&apos;')
}

/** 相对 /api/bili/mpd 的代理地址：../proxy/stream 在根路径与 fnOS 前缀下都落到 /api/proxy/stream。 */
function proxiedBaseUrl(url) {
  return '../proxy/stream?url=' + encodeURIComponent(String(url || ''))
    + '&referer=' + encodeURIComponent(REFERER)
    + '&ua=' + encodeURIComponent(host.UA)
}

function dashVideoCodecTag(v) {
  if (!v) return ''
  const codecs = String(v.codecs || '').toLowerCase()
  if (Number(v.codecid) === 7 || codecs.startsWith('avc1')) return 'avc'
  if (Number(v.codecid) === 12 || /^(hev1|hvc1)/.test(codecs)) return 'hevc'
  if (Number(v.codecid) === 13 || codecs.startsWith('av01')) return 'av1'
  return ''
}

function pickDashVideo(dash, qn, codec) {
  const arr = Array.isArray(dash && dash.video) ? dash.video : []
  const isAvc = (v) => v && (Number(v.codecid) === 7 || String(v.codecs || '').startsWith('avc1'))
  const isHevc = (v) => v && (Number(v.codecid) === 12 || /^(hev1|hvc1)/i.test(String(v.codecs || '')))
  const isAv1 = (v) => v && (Number(v.codecid) === 13 || String(v.codecs || '').startsWith('av01'))
  const want = String(codec || 'auto').toLowerCase()
  let src = arr
  if (want === 'hevc') src = arr.filter(isHevc)
  else if (want === 'av1') src = arr.filter(isAv1)
  else if (want === 'avc') src = arr.filter(isAvc)
  else {
    const avc = arr.filter(isAvc)
    src = avc.length ? avc : arr
  }
  // 指定编码没有可用流时回落到 AVC（ExoPlayer/浏览器对 AVC 兼容性最好）
  if (!src.length) {
    const avc = arr.filter(isAvc)
    src = avc.length ? avc : arr
  }
  // 同清晰度同编码取最高码率，不同清晰度按 id 升序（MPD 里 dash.js 会自行选最高）
  const best = new Map()
  for (const v of src) {
    if (!v || !v.baseUrl && !v.base_url) continue
    const id = Number(v.id) || 0
    if (qn > 0 && id > qn) continue
    const prev = best.get(id)
    const bw = Number(v.bandwidth) || 0
    if (!prev || bw > (Number(prev.bandwidth) || 0)) best.set(id, v)
  }
  return Array.from(best.values()).sort((a, b) => (Number(a.id) || 0) - (Number(b.id) || 0))
}

function pickDashAudio(dash) {
  const arr = Array.isArray(dash && dash.audio) ? dash.audio : []
  const usable = arr.filter((a) => a && (a.baseUrl || a.base_url))
  if (!usable.length) return null
  const aac = usable.filter((a) => String(a.codecs || '').startsWith('mp4a') || String(a.mimeType || '').includes('audio/mp4'))
  const pool = aac.length ? aac : usable
  return pool.slice().sort((a, b) => (Number(b.bandwidth) || 0) - (Number(a.bandwidth) || 0))[0]
}

function buildMpdXml(dash, durationSec, maxQn, codec) {
  const videos = pickDashVideo(dash, Number(maxQn) || 0, codec)
  const audio = pickDashAudio(dash)
  if (!videos.length) throw new Error('playurl 没有返回可用的 DASH 视频流')
  const maxW = Math.max.apply(null, videos.map((v) => Number(v.width) || 0))
  const maxH = Math.max.apply(null, videos.map((v) => Number(v.height) || 0))
  const dur = Number(durationSec || (dash && dash.duration) || 0)
  const durAttr = dur > 0 ? ' mediaPresentationDuration="PT' + dur.toFixed(3) + 'S"' : ''
  const lines = []
  lines.push('<?xml version="1.0" encoding="UTF-8"?>')
  lines.push('<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" profiles="urn:mpeg:dash:profile:isoff-on-demand:2011" type="static"' + durAttr + ' minBufferTime="PT1.5S">')
  lines.push('  <Period id="0" start="PT0.0S">')
  lines.push('    <AdaptationSet id="0" contentType="video" mimeType="video/mp4" segmentAlignment="true" startWithSAP="1" subsegmentAlignment="true" subsegmentStartsWithSAP="1"'
    + (maxW > 0 ? ' maxWidth="' + maxW + '"' : '') + (maxH > 0 ? ' maxHeight="' + maxH + '"' : '') + ' par="16:9">')
  for (const v of videos) {
    const base = v.baseUrl || v.base_url || ''
    const id = Number(v.id) || 0
    const bw = Number(v.bandwidth) || 1
    const seg = v.SegmentBase || v.segment_base || null
    lines.push('      <Representation id="v-' + id + '" bandwidth="' + bw + '"'
      + (v.width ? ' width="' + Number(v.width) + '"' : '')
      + (v.height ? ' height="' + Number(v.height) + '"' : '')
      + (v.sar ? ' sar="' + xmlEscape(v.sar) + '"' : '')
      + ' mimeType="' + xmlEscape(v.mimeType || v.mime_type || 'video/mp4') + '"'
      + ' codecs="' + xmlEscape(v.codecs || '') + '"'
      + ' startWithSAP="' + (Number(v.startWithSap || v.start_with_sap) || 1) + '">')
    if (seg && (seg.indexRange || seg.IndexRange)) {
      const idx = seg.indexRange || seg.IndexRange
      const init = seg.Initialization || seg.initialization
      lines.push('        <SegmentBase indexRange="' + xmlEscape(idx) + '">'
        + (init ? '<Initialization range="' + xmlEscape(init) + '"/>' : '')
        + '</SegmentBase>')
    }
    lines.push('        <BaseURL>' + xmlEscape(proxiedBaseUrl(base)) + '</BaseURL>')
    lines.push('      </Representation>')
  }
  lines.push('    </AdaptationSet>')
  if (audio) {
    const base = audio.baseUrl || audio.base_url || ''
    const id = Number(audio.id) || 0
    const seg = audio.SegmentBase || audio.segment_base || null
    lines.push('    <AdaptationSet id="1" contentType="audio" mimeType="' + xmlEscape(audio.mimeType || audio.mime_type || 'audio/mp4') + '" segmentAlignment="true" startWithSAP="1" subsegmentAlignment="true" subsegmentStartsWithSAP="1" lang="und">')
    lines.push('      <Representation id="a-' + id + '" bandwidth="' + (Number(audio.bandwidth) || 1) + '"'
      + ' mimeType="' + xmlEscape(audio.mimeType || audio.mime_type || 'audio/mp4') + '"'
      + ' codecs="' + xmlEscape(audio.codecs || 'mp4a.40.2') + '"'
      + ' audioSamplingRate="' + (Number(audio.sampleRate || audio.samplingRate) || 48000) + '"'
      + ' startWithSAP="' + (Number(audio.startWithSap || audio.start_with_sap) || 1) + '">')
    if (seg && (seg.indexRange || seg.IndexRange)) {
      const idx = seg.indexRange || seg.IndexRange
      const init = seg.Initialization || seg.initialization
      lines.push('        <SegmentBase indexRange="' + xmlEscape(idx) + '">'
        + (init ? '<Initialization range="' + xmlEscape(init) + '"/>' : '')
        + '</SegmentBase>')
    }
    lines.push('        <BaseURL>' + xmlEscape(proxiedBaseUrl(base)) + '</BaseURL>')
    lines.push('      </Representation>')
    lines.push('    </AdaptationSet>')
  }
  lines.push('  </Period>')
  lines.push('</MPD>')
  return lines.join('\n')
}

// ---------------------------------------------------------------- 客户端

function createClient(overrides) {
  const D = Object.assign({
    request: host.request,
    setCookiesOf: host.setCookiesOf,
    readCookie: host.readCookie,
    saveCookie: host.saveCookie,
    clearCookie: host.clearCookie,
    readConfig: host.readConfig,
    saveConfig: host.saveConfig,
  }, overrides || {})

  /** WBI key 缓存（1 小时） */
  let wbi = { key: '', at: 0 }
  /** BV → aid（评论/播放兜底解析） */
  const aidCache = new Map()
  /** ss<season_id> → 第一集 aid（PGC 评论 oid 用单集 aid，不是 season_id） */
  const pgcAidCache = new Map()
  /** 评论 cursor 分页：oid|mode → { all_count, [page]: offset }（主接口是 offset 游标） */
  const commentCursorCache = new Map()
  /** 播放地址缓存：key → { at, dash, duration, quality, kind } */
  const playCache = new Map()
  const PLAY_CACHE_TTL = 90 * 1000
  const PLAY_CACHE_MAX = 64
  /** 需要登录的分页接口游标（历史是按 max/view_at 翻页、动态是按 offset 翻页） */
  const historyCursorCache = new Map()
  const dynamicOffsetCache = new Map()
  const spaceDynamicOffsetCache = new Map()
  /** 字幕 JSON → VTT 缓存（同一个字幕地址失效前不用重复拉） */
  const subtitleCache = new Map()
  const SUBTITLE_CACHE_TTL = 30 * 60 * 1000
  const SUBTITLE_CACHE_MAX = 24
  const playerInfoCache = new Map()
const pgcSkipCache = new Map()
const pbpCache = new Map()
  /** seg.so protobuf 弹幕转换结果缓存：cid|duration → { at, xml, format, count } */
  const danmakuCache = new Map()
  const DANMAKU_CACHE_TTL = 10 * 60 * 1000
  const DANMAKU_CACHE_MAX = 24
  /** 官方 AI 总结缓存：bvid|cid|ep → { at, value } */
  const aiSummaryCache = new Map()
  const AI_SUMMARY_CACHE_TTL = 10 * 60 * 1000
  /** 直播弹幕认证信息缓存：roomid → { at, value } */
  const liveDanmuInfoCache = new Map()
  let guestBuvidCookie = ''

  function hasLoginCookie() {
    try {
      return /(?:^|;\s*)SESSDATA=/.test(String(D.readCookie() || ''))
    } catch (_) {
      return false
    }
  }

  let buvidTriedAt = 0
  /**
   * 投币等写接口要求 Cookie 里带有效的 buvid3，否则会返回 -401 非法访问。
   * 扫码登录默认只保存 SESSDATA/bili_jct/DedeUserID，这里按需从 B 站
   * `/x/frontend/finger/spi` 补一对设备指纹 cookie 并持久化。
   */
  function ensureBuvidCookie() {
    const ck = String(D.readCookie() || '')
    if (!ck || /(?:^|;\s*)buvid3=/.test(ck)) return ck
    if (Date.now() - buvidTriedAt < 60 * 1000) return ck
    buvidTriedAt = Date.now()
    try {
      const r = D.request(API + '/x/frontend/finger/spi', { timeout: 4000, referer: REFERER })
      const d = (r && r.json && r.json.data) || {}
      const b3 = String(d.b_3 || d.buvid3 || '').trim()
      const b4 = String(d.b_4 || d.buvid4 || '').trim()
      if (!b3) return ck
      const parts = [ck]
      if (!/(?:^|;\s*)buvid4=/.test(ck) && b4) parts.push('buvid4=' + b4)
      parts.push('buvid3=' + b3)
      if (!/(?:^|;\s*)b_nut=/.test(ck)) parts.push('b_nut=' + Math.floor(Date.now() / 1000))
      try {
        D.saveCookie(parts.join('; '))
        return String(D.readCookie() || parts.join('; '))
      } catch (_) {
        return parts.join('; ')
      }
    } catch (_) {
      return ck
    }
  }

  function needLoginResult(page, msg) {
    return {
      page: Math.max(1, parseInt(page || '1', 10) || 1),
      pagecount: 0,
      limit: 20,
      total: 0,
      list: [],
      msg: msg || mapBiliCode(-101, '账号未登录'),
    }
  }

  /** 当前账号 mid：优先 Cookie 里的 DedeUserID，兜底 nav。 */
  function myMid() {
    const ck = String(D.readCookie() || '')
    const m = /(?:^|;\s*)DedeUserID=(\d+)/.exec(ck)
    if (m) return m[1]
    if (!hasLoginCookie()) return ''
    try {
      const r = D.request(API + '/x/web-interface/nav', { timeout: 3500 })
      const d = r.json && r.json.data
      if (d && d.isLogin && d.mid) return String(d.mid)
    } catch (_) { /* ignore */ }
    return ''
  }

  function getWbiKey(force) {
    if (!force && wbi.key && Date.now() - wbi.at < 3600 * 1000) return wbi.key
    const r = D.request(API + '/x/web-interface/nav', { timeout: 3500 })
    const j = r.json
    const img = j && j.data && j.data.wbi_img && j.data.wbi_img.img_url
    const sub = j && j.data && j.data.wbi_img && j.data.wbi_img.sub_url
    if (!img || !sub) throw new BiliError(-1, '无法获取 B 站 WBI 签名密钥（nav 接口未返回 wbi_img）')
    const imgKey = String(img).split('/').pop().split('.')[0]
    const subKey = String(sub).split('/').pop().split('.')[0]
    wbi = { key: mixinKey(imgKey, subKey), at: Date.now() }
    return wbi.key
  }

  function queryString(params, signed) {
    if (signed) return signParams(params, getWbiKey())
    return Object.keys(params || {})
      .filter((k) => params[k] !== undefined && params[k] !== null && params[k] !== '')
      .sort()
      .map((k) => encodeURIComponent(k) + '=' + encodeURIComponent(String(params[k])))
      .join('&')
  }

  function requestApi(path, params, opts) {
    const o = opts || {}
    const signed = o.wbi === true || /\/wbi\//.test(path) || /\/pgc\/player\/web\//.test(path)
    const q = queryString(params || {}, signed)
    const url = API + path + (q ? '?' + q : '')
    const r = D.request(url, {
      timeout: o.timeout || 4500,
      referer: o.referer || REFERER,
      method: o.method || 'GET',
      headers: o.headers,
      body: o.body,
      cookie: o.cookie,
    })
    if (!r.json) {
      if (r.status >= 400) throw new BiliError(-1, 'B 站接口 HTTP ' + r.status + '（' + path + '）')
      throw new BiliError(-1, 'B 站接口返回非 JSON（' + path + '）')
    }
    const j = r.json
    if (Number(j.code) !== 0) throw new BiliError(Number(j.code) || -1, mapBiliCode(j.code, j.message || j.msg))
    return j
  }

  /** 直播 / 大会员等 vc 域接口（api.vc.bilibili.com）。 */
  function requestVc(path, params, opts) {
    const o = opts || {}
    const q = queryString(params || {}, false)
    const url = VC_BASE + path + (q ? '?' + q : '')
    const r = D.request(url, {
      timeout: o.timeout || 4500,
      referer: o.referer || REFERER,
      method: o.method || 'GET',
      headers: o.headers,
      body: o.body,
      cookie: o.cookie,
    })
    if (!r.json) {
      if (r.status >= 400) throw new BiliError(-1, 'B 站消息接口 HTTP ' + r.status + '（' + path + '）')
      throw new BiliError(-1, 'B 站消息接口返回非 JSON（' + path + '）')
    }
    const j = r.json
    if (Number(j.code) !== 0) throw new BiliError(Number(j.code) || -1, mapBiliCode(j.code, j.message || j.msg))
    return j
  }

  /** 直播接口（api.live.bilibili.com），不走账号 API 域名；opts.wbi=true 时带 WBI 签名。 */
  function requestLive(path, params, opts) {
    const o = opts || {}
    const q = queryString(params || {}, o.wbi === true)
    const url = LIVE_BASE + path + (q ? '?' + q : '')
    const r = D.request(url, {
      timeout: o.timeout || 4500,
      referer: o.referer || LIVE_REFERER,
      method: o.method || 'GET',
      headers: o.headers,
      body: o.body,
      cookie: o.cookie,
    })
    if (!r.json) {
      if (r.status >= 400) throw new BiliError(-1, 'B 站直播接口 HTTP ' + r.status + '（' + path + '）')
      throw new BiliError(-1, 'B 站直播接口返回非 JSON（' + path + '）')
    }
    const j = r.json
    if (Number(j.code) !== 0) throw new BiliError(Number(j.code) || -1, mapBiliCode(j.code, j.message || j.msg))
    return j
  }

  /** 写操作 POST（表单 + csrf=bili_jct，Cookie 由 host.request 自动带）。 */
  function requestPost(path, params, opts) {
    const o = opts || {}
    ensureBuvidCookie()
    const ck = String(D.readCookie() || '')
    if (!ck || !/(?:^|;\s*)SESSDATA=/.test(ck)) {
      throw new BiliError(-101, mapBiliCode(-101, '账号未登录'))
    }
    const jm = /(?:^|;\s*)bili_jct=([^;]+)/.exec(ck)
    const jct = jm ? decodeURIComponent(jm[1]) : ''
    if (!jct) throw new BiliError(-101, '当前登录 Cookie 缺少 bili_jct（csrf），请重新扫码登录或补充完整 Cookie')
    const form = new URLSearchParams()
    for (const k of Object.keys(params || {})) {
      if (params[k] !== undefined && params[k] !== null) form.set(k, String(params[k]))
    }
    form.set('csrf', jct)
    const r = D.request(API + path, {
      method: 'POST',
      body: form.toString(),
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
      timeout: o.timeout || 5000,
      referer: o.referer || REFERER,
      cookie: ck,
    })
    if (!r.json) {
      if (r.status >= 400) throw new BiliError(-1, 'B 站接口 HTTP ' + r.status + '（' + path + '）')
      throw new BiliError(-1, 'B 站接口返回非 JSON（' + path + '）')
    }
    const j = r.json
    if (Number(j.code) !== 0) throw new BiliError(Number(j.code) || -1, mapBiliCode(j.code, j.message || j.msg))
    return j
  }

  function normalizeVod(base) {
    const out = {
      vod_id: String(base.vod_id || ''),
      vod_name: cleanText(base.vod_name || ''),
      vod_pic: normalizePic(base.vod_pic || ''),
      vod_remarks: base.vod_remarks || '',
    }
    for (const k of ['vod_year', 'vod_pubdate', 'vod_area', 'vod_actor', 'vod_director', 'vod_content', 'vod_score', 'vod_tag', 'vod_class']) {
      if (base[k] !== undefined && base[k] !== null && base[k] !== '') out[k] = String(base[k])
    }
    // 多季关系只在源明确给出时透传（B 站 PGC 用官方 season.seasons）
    if (base.vod_series && typeof base.vod_series === 'object') out.vod_series = base.vod_series
    return out
  }

  /** 官方 season.seasons → 统一 SeriesInfo；只保留能定位的条目，不猜标题 */
  function pgcSeriesInfo(x) {
    const cur = Number(x && x.season_id) || 0
    const raw = Array.isArray(x && x.seasons) ? x.seasons : []
    if (!cur || raw.length <= 1) return null
    const list = []
    let curNo = 0
    for (const s of raw) {
      if (!s || typeof s !== 'object') continue
      const sid = Number(s.season_id) || 0
      if (!sid) continue
      const no = list.length + 1
      if (sid === cur) curNo = no
      list.push({
        vod_id: 'ss' + sid,
        title: cleanText(String(s.season_title || s.title || '').trim()) || ('第 ' + no + ' 季'),
        season_no: no,
      })
    }
    if (list.length <= 1 || !curNo) return null
    return { series_id: String(cur), season_no: curNo, seasons: list }
  }

  const pgcSeriesCache = new Map()
  function pgcSeries(epId) {
    const key = 'ep' + String(epId || '')
    if (!epId) return null
    const hit = pgcSeriesCache.get(key)
    if (hit && Date.now() - hit.at < 10 * 60 * 1000) return hit.value
    try {
      const j = requestApi('/pgc/view/web/season', { ep_id: epId }, { timeout: 3500 })
      const x = j.result || j.data || {}
      const value = pgcSeriesInfo(x)
      pgcSeriesCache.set(key, { at: Date.now(), value })
      if (pgcSeriesCache.size > 32) pgcSeriesCache.delete(pgcSeriesCache.keys().next().value)
      return value
    } catch (_) {
      pgcSeriesCache.set(key, { at: Date.now(), value: null })
      return null
    }
  }

  function mapUgcItem(it, opts) {
    if (!it || typeof it !== 'object') return null
    const bvid = String(it.bvid || '')
    const aid = Number(it.aid || it.id || 0) || 0
    if (!bvid && !aid) return null
    const owner = it.owner || {}
    const stat = it.stat || {}
    let remarks = ''
    if (opts && opts.search) {
      const parts = []
      if (it.play != null) parts.push(formatCount(it.play) + '播放')
      if (it.duration) parts.push(String(it.duration))
      remarks = parts.join(' · ')
    } else if (stat.view != null) {
      remarks = formatCount(stat.view) + '播放'
    } else if (it.duration != null) {
      remarks = formatDuration(it.duration)
    }
    const v = normalizeVod({
      vod_id: bvid || ('av' + aid),
      vod_name: it.title || '',
      vod_pic: it.pic || it.cover || '',
      vod_remarks: remarks,
      vod_year: it.pubdate ? String(new Date(Number(it.pubdate) * 1000).getFullYear()) : '',
      vod_pubdate: it.pubdate ? formatDate(it.pubdate) : '',
      vod_area: it.tname || it.typename || '',
      vod_actor: owner.name || it.author || '',
      vod_content: it.desc || it.description || '',
      vod_tag: it.tname || it.typename || '',
      vod_class: it.tname || it.typename || '',
    })
    const mid = owner.mid || it.mid || it.uid
    if (mid) v.bili_mid = String(mid)
    const face = normalizePic(owner.face || it.face || '')
    if (face) v.bili_face = face
    // 分 P 数：首页单 P 海报直达播放页的唯一判据（缺失/0 时前端保守进详情页）
    const videos = Number(it.videos)
    if (Number.isFinite(videos) && videos > 0) v.bili_videos = String(Math.floor(videos))
    return v
  }

  function mapPgcItem(it, opts) {
    if (!it || typeof it !== 'object') return null
    const seasonId = Number(it.season_id || 0) || 0
    if (!seasonId) return null
    const o = opts || {}
    let remarks = ''
    if (o.index) {
      remarks = String(it.index_show || '')
    } else {
      const typeName = it.season_type_name || (Number(it.season_type) === 1 ? '番剧' : '影视')
      remarks = typeName + (it.index_show ? ' · ' + it.index_show : (it.ep_size ? ' · ' + it.ep_size + '集' : ''))
    }
    const scoreObj = it.media_score && typeof it.media_score === 'object' ? it.media_score : null
    const score = it.score != null ? String(it.score) : (scoreObj && scoreObj.score != null ? String(scoreObj.score) : '')
    return normalizeVod({
      vod_id: 'ss' + seasonId,
      vod_name: it.title || '',
      vod_pic: it.cover || '',
      vod_remarks: remarks,
      vod_score: score,
      vod_year: it.pubtime ? String(new Date(Number(it.pubtime) * 1000).getFullYear()) : '',
      vod_pubdate: it.pubtime ? formatDate(it.pubtime) : '',
      vod_content: it.desc || it.subTitle || '',
      vod_actor: it.cv || '',
      vod_area: Array.isArray(it.areas)
        ? it.areas.map((a) => (typeof a === 'string' ? a : (a && (a.name || a.label)) || '')).filter(Boolean).join(' / ')
        : '',
    })
  }

  /** 直播列表/搜索结果统一映射到 VodItem（vod_id 以 live: 开头）。 */
  function mapLiveItem(it) {
    if (!it || typeof it !== 'object') return null
    const roomid = Number(it.roomid || it.room_id || 0) || 0
    if (!roomid) return null
    const uname = cleanText(String(it.uname || '').trim())
    const title = cleanText(String(it.title || '').trim()) || ('直播间 ' + roomid)
    const area = [it.parent_name, it.area_name].filter(Boolean).join(' / ')
    const online = it.online != null && Number(it.online) >= 0 ? ' · ' + formatCount(it.online) + '人气' : ''
    return normalizeVod({
      vod_id: 'live:' + roomid,
      vod_name: title,
      vod_pic: it.cover || it.user_cover || it.keyframe || it.uface || '',
      vod_remarks: '直播' + online + (uname ? ' · ' + uname : ''),
      vod_actor: uname,
      vod_area: area,
      vod_tag: '直播',
      vod_content: title + (uname ? '\nUP主：' + uname : '') + (area ? '\n分区：' + area : ''),
    })
  }

  function liveCategory(pg) {
    // 网页端直播推荐页：room_list 是按模块分组的房间列表（每页 10 个模块，够铺好几屏）
    const j = requestLive('/xlive/web-interface/v1/index/getList', { platform: 'web', page: pg, page_size: 10 }, { timeout: 4500 })
    const d = j.data || {}
    const groups = Array.isArray(d.room_list) ? d.room_list : []
    const rooms = []
    const seen = new Set()
    const push = (it) => {
      const rid = Number(it && (it.roomid || it.room_id)) || 0
      if (!rid || seen.has(rid)) return
      seen.add(rid)
      const v = mapLiveItem(it)
      if (v) rooms.push(v)
    }
    for (const g of groups) {
      for (const it of (g && g.list) || []) push(it)
    }
    if (!rooms.length) for (const it of (d.recommend_room_list || [])) push(it)
    return { page: pg, pagecount: rooms.length ? pg + 1 : pg, limit: 20, total: 0, list: rooms }
  }

  function liveDetail(roomid) {
    const j = requestLive('/xlive/web-room/v1/index/getH5InfoByRoom', { room_id: roomid }, {
      referer: LIVE_REFERER + '/' + roomid,
    })
    const d = j.data || {}
    const info = d.room_info || {}
    const anchor = (d.anchor_info && d.anchor_info.base_info) || {}
    const uname = anchor.uname || ''
    const area = [info.parent_area_name, info.area_name].filter(Boolean).join(' / ')
    const living = Number(info.live_status) === 1
    const vod = normalizeVod({
      vod_id: 'live:' + roomid,
      vod_name: info.title || ('直播间 ' + roomid),
      vod_pic: info.cover || info.keyframe || '',
      vod_remarks: living ? '直播中' : '未开播',
      vod_actor: uname,
      vod_area: area,
      vod_tag: '直播',
      vod_content: (info.title || '') + (uname ? '\nUP主：' + uname : '') + (area ? '\n分区：' + area : '')
        + (info.online != null ? '\n人气：' + formatCount(info.online) : ''),
    })
    vod.vod_play_from = 'B站直播'
    vod.vod_play_url = '直播$bili:live:' + roomid
    return { list: [vod] }
  }

  function historyCategory(pg) {
    if (!hasLoginCookie()) return needLoginResult(pg)
    if (pg === 1) historyCursorCache.clear()
    const cur = pg === 1 ? { max: 0, view_at: 0 } : historyCursorCache.get(pg)
    if (pg > 1 && !cur) return { page: pg, pagecount: pg, limit: 20, total: 0, list: [] }
    const j = requestApi('/x/web-interface/history/cursor', {
      type: 'all',
      ps: 20,
      max: (cur && cur.max) || 0,
      view_at: (cur && cur.view_at) || 0,
    }, { timeout: 4500 })
    const d = j.data || {}
    const items = Array.isArray(d.list) ? d.list : []
    const list = []
    for (const it of items) {
      if (!it || typeof it !== 'object') continue
      const h = it.history && typeof it.history === 'object' ? it.history : {}
      const biz = String(h.business || '')
      let vid = ''
      if (biz === 'live') {
        const rid = Number(h.oid || it.kid || 0) || 0
        if (rid) vid = 'live:' + rid
      } else if (biz === 'pgc' && h.epid) {
        vid = 'ep' + h.epid
      } else if (h.bvid) {
        vid = String(h.bvid)
      } else if (biz === 'pgc' && h.oid) {
        vid = 'ss' + h.oid
      }
      if (!vid) continue
      const dur = Number(it.duration) || 0
      const prog = Number(it.progress)
      let remarks = it.badge || '历史'
      if (prog === -1) remarks = '已看完 · 历史'
      else if (Number.isFinite(prog) && prog > 0 && dur > 0) {
        remarks = '看到 ' + Math.min(99, Math.round((prog / dur) * 100)) + '% · 历史'
      } else if (dur > 0 && biz !== 'live') {
        remarks = formatDuration(dur) + ' · 历史'
      }
      const v = normalizeVod({
        vod_id: vid,
        vod_name: it.title || ('历史记录 ' + vid),
        vod_pic: it.cover || '',
        vod_remarks: remarks,
        vod_actor: it.author_name || '',
        vod_area: '观看历史',
        vod_tag: '历史',
        vod_content: (it.title || '') + (it.author_name ? '\nUP主：' + it.author_name : '') + (it.show_title ? '\n' + it.show_title : ''),
      })
      // 历史记录删除标识：优先用接口原样返回的 kid（{业务}_{id}），缺失时按业务拼装
      const rawKid = String((it && it.kid) || h.kid || '').trim()
      let delKid = /^[a-z-]+_\d+/i.test(rawKid) ? rawKid : ''
      if (!delKid) {
        if (biz === 'live') {
          const rid = Number(h.oid || rawKid || 0) || 0
          if (rid) delKid = 'live_' + rid
        } else if (biz === 'pgc') {
          if (h.oid) delKid = 'pgc_' + h.oid
        } else if (biz === 'article-list' && h.oid) {
          delKid = 'article-list_' + h.oid
        } else if (biz === 'article' && h.oid) {
          delKid = 'article_' + h.oid
        } else if (biz === 'archive' && h.oid) {
          delKid = 'archive_' + h.oid
        } else if (h.oid && /^BV/i.test(String(h.bvid || ''))) {
          delKid = 'archive_' + h.oid
        }
      }
      if (delKid) v.bili_kid = delKid
      if (biz && biz !== 'live') v.bili_biz = biz
      if (h.oid && biz !== 'pgc' && biz !== 'live') v.bili_aid = String(h.oid)
      if (dur > 0) v.bili_duration = String(Math.round(dur))
      if (Number.isFinite(prog)) v.bili_progress = String(Math.round(prog))
      const viewAt = Number(it.view_at || h.view_at) || 0
      if (viewAt) v.bili_view_at = viewAt
      list.push(v)
    }
    const next = d.cursor && typeof d.cursor === 'object' ? d.cursor : null
    if (next && (next.max || next.view_at) && list.length) {
      historyCursorCache.set(pg + 1, { max: next.max || 0, view_at: next.view_at || 0 })
    }
    return { page: pg, pagecount: next && (next.max || next.view_at) && list.length ? pg + 1 : pg, limit: 20, total: 0, list }
  }

  function laterCategory(pg) {
    if (!hasLoginCookie()) return needLoginResult(pg)
    const j = requestApi('/x/v2/history/toview/web', {
      pn: pg,
      ps: 20,
      viewed: 0,
      key: '',
      asc: false,
      need_split: true,
      web_location: 333.881,
    }, { wbi: true, timeout: 4500 })
    const d = j.data || {}
    const items = Array.isArray(d.list) ? d.list : []
    const list = []
    for (const it of items) {
      if (!it || typeof it !== 'object') continue
      const bvid = String(it.bvid || '')
      const aid = Number(it.aid || 0) || 0
      let vid = bvid || (aid ? 'av' + aid : '')
      if (!vid && it.is_pgc && it.bangumi && it.bangumi.season_id) vid = 'ss' + it.bangumi.season_id
      if (!vid) continue
      const dur = Number(it.duration) || 0
      const prog = Number(it.progress)
      let remarks = '稍后再看'
      if (prog === -1) remarks = '已看完 · 稍后再看'
      else if (Number.isFinite(prog) && prog > 0 && dur > 0) remarks = '看到 ' + Math.min(99, Math.round((prog / dur) * 100)) + '%'
      else if (dur > 0) remarks = formatDuration(dur) + ' · 稍后再看'
      const owner = it.owner || {}
      const v = normalizeVod({
        vod_id: vid,
        vod_name: it.title || ('稍后再看 ' + vid),
        vod_pic: it.pic || it.cover || '',
        vod_remarks: remarks,
        vod_actor: owner.name || '',
        vod_area: '稍后再看',
        vod_tag: '稍后再看',
        vod_content: (it.title || '') + (owner.name ? '\nUP主：' + owner.name : ''),
      })
      if (aid) v.bili_aid = String(aid)
      if (owner.mid) v.bili_mid = String(owner.mid)
      const face = normalizePic(owner.face || '')
      if (face) v.bili_face = face
      if (dur > 0) v.bili_duration = String(Math.round(dur))
      if (Number.isFinite(prog)) v.bili_progress = String(Math.round(prog))
      const addAt = Number(it.add_at || it.ctime || it.pubdate) || 0
      if (addAt) v.bili_add_at = addAt
      list.push(v)
    }
    const count = Number(d.count) || 0
    const hasMore = list.length >= 20 || (count > 0 && pg * 20 < count)
    return { page: pg, pagecount: hasMore ? pg + 1 : pg, limit: 20, total: count, list }
  }

  function mapDynamicItem(it) {
    if (!it || typeof it !== 'object') return null
    const idStr = String(it.id_str || it.id || '')
    if (!idStr) return null
    const mod = it.modules || {}
    const dyn = mod.module_dynamic || {}
    const major = dyn.major || {}
    const author = (mod.module_author && mod.module_author.name) || ''
    const pubTs = Number((mod.module_author && mod.module_author.pub_ts) || 0) || 0
    const desc = (dyn.desc && dyn.desc.text) || ''
    const archive = major.archive
    if (archive && archive.bvid) {
      const v = mapUgcItem({
        bvid: archive.bvid,
        aid: archive.aid,
        title: archive.title || desc,
        pic: archive.cover,
        desc: archive.desc || desc,
        owner: { name: author },
        stat: { view: archive.stat && archive.stat.play },
        pubdate: pubTs || 0,
      })
      if (v) {
        v.vod_remarks = '动态 · 视频'
        v.vod_area = '动态'
        v.vod_tag = '动态'
        return v
      }
    }
    const opus = major.opus || null
    const draw = major.draw || null
    const pics = (opus && opus.pics) || (draw && draw.items) || []
    const firstPic = pics[0] && (pics[0].url || pics[0].src || '')
    const summary = (opus && opus.summary && opus.summary.text) || desc || ''
    const title = (opus && opus.title) || (major.article && major.article.title) || summary || (author ? author + ' 的动态' : '动态')
    return normalizeVod({
      vod_id: 'dyn:' + idStr,
      vod_name: String(title).slice(0, 80),
      vod_pic: firstPic || (mod.module_author && mod.module_author.face) || '',
      vod_remarks: '动态',
      vod_actor: author,
      vod_area: '动态',
      vod_tag: '动态',
      vod_year: pubTs ? String(new Date(pubTs * 1000).getFullYear()) : '',
      vod_content: summary + (firstPic && pics.length > 1 ? '\n（共 ' + pics.length + ' 张图片）' : ''),
    })
  }

  function dynamicCategory(pg) {
    if (!hasLoginCookie()) return needLoginResult(pg)
    if (pg === 1) dynamicOffsetCache.clear()
    const offset = pg === 1 ? '' : dynamicOffsetCache.get(pg)
    if (pg > 1 && offset === undefined) return { page: pg, pagecount: pg, limit: 20, total: 0, list: [] }
    const params = {
      timezone_offset: -480,
      type: 'all',
      features: 'itemOpusStyle',
    }
    if (offset) params.offset = offset
    const j = requestApi('/x/polymer/web-dynamic/v1/feed/all', params, { timeout: 4500 })
    const d = j.data || {}
    const items = Array.isArray(d.items) ? d.items : []
    const list = []
    for (const it of items) {
      const v = mapDynamicItem(it)
      if (v) list.push(v)
    }
    if (d.has_more && d.offset) dynamicOffsetCache.set(pg + 1, String(d.offset))
    return { page: pg, pagecount: d.has_more && d.offset ? pg + 1 : pg, limit: 20, total: 0, list }
  }

  function dynamicTextDetail(idStr) {
    const j = requestApi('/x/polymer/web-dynamic/v1/detail', {
      id: idStr,
      timezone_offset: -480,
      features: 'itemOpusStyle',
    }, { timeout: 4500 })
    const d = j.data || {}
    const it = d.item || null
    if (!it) throw new BiliError(-404, '动态不存在或已删除')
    const mod = it.modules || {}
    const dyn = mod.module_dynamic || {}
    const major = dyn.major || {}
    const author = (mod.module_author && mod.module_author.name) || ''
    const pubTs = Number((mod.module_author && mod.module_author.pub_ts) || 0) || 0
    const desc = (dyn.desc && dyn.desc.text) || ''
    const opus = major.opus || null
    const draw = major.draw || null
    const pics = (opus && opus.pics) || (draw && draw.items) || []
    const firstPic = pics[0] && (pics[0].url || pics[0].src || '')
    const summary = (opus && opus.summary && opus.summary.text) || desc || ''
    const title = (opus && opus.title) || (major.article && major.article.title) || summary || '动态'
    const lines = []
    if (summary) lines.push(cleanMultiline(summary))
    if (pics.length > 1) lines.push('（共 ' + pics.length + ' 张图片）')
    if (author) lines.push('UP主：' + author + (pubTs ? ' · ' + formatTime(pubTs) : ''))
    const vod = normalizeVod({
      vod_id: 'dyn:' + idStr,
      vod_name: String(title).slice(0, 80),
      vod_pic: firstPic || (mod.module_author && mod.module_author.face) || '',
      vod_remarks: '动态',
      vod_actor: author,
      vod_area: '动态',
      vod_tag: '动态',
      vod_year: pubTs ? String(new Date(pubTs * 1000).getFullYear()) : '',
      vod_content: lines.join('\n'),
    })
    return { list: [vod] }
  }

  // ---------------------------------------------------------------- 首页与分类

  function favFolders() {
    if (!hasLoginCookie()) {
      return { ok: false, loggedIn: false, msg: mapBiliCode(-101, '账号未登录'), list: [] }
    }
    const mid = myMid()
    if (!mid) return { ok: false, loggedIn: false, msg: '无法获取当前账号 UID，请重新登录', list: [] }
    const j = requestApi('/x/v3/fav/folder/created/list-all', { up_mid: mid }, {
      timeout: 4500,
      referer: 'https://space.bilibili.com/' + mid + '/favlist',
    })
    const raw = (j.data && j.data.list) || []
    const list = raw.map((it) => ({
      id: String(it && it.id != null ? it.id : ''),
      title: cleanText((it && it.title) || '未命名收藏夹') || '未命名收藏夹',
      count: Number(it && it.media_count) || 0,
    })).filter((it) => it.id)
    return { ok: true, loggedIn: true, mid, list }
  }

  function favoriteCategory(pg, f) {
    if (!hasLoginCookie()) {
      return needLoginResult(pg, '登录后可查看收藏夹（请到首页「配置」登录）')
    }
    let mediaId = String(f.media_id || f.id || '').trim()
    if (!mediaId) {
      const ff = favFolders()
      const first = ff.list && ff.list[0]
      if (!first) return { page: pg, pagecount: 0, limit: 20, total: 0, list: [], msg: '收藏夹里还没有内容' }
      mediaId = first.id
    }
    const mid = myMid()
    const j = requestApi('/x/v3/fav/resource/list', {
      media_id: mediaId,
      pn: pg,
      ps: 20,
      platform: 'web',
      keyword: '',
      order: 'mtime',
      type: 0,
      tid: 0,
    }, {
      timeout: 5000,
      referer: 'https://space.bilibili.com/' + (mid || '') + '/favlist?fid=' + mediaId,
    })
    const d = j.data || {}
    const medias = Array.isArray(d.medias) ? d.medias : []
    const list = []
    for (const m of medias) {
      if (!m) continue
      const bvid = String(m.bvid || '')
      const aid = m.id
      if (!bvid && !aid) continue
      const upper = m.upper || {}
      const cnt = m.cnt_info || {}
      const parts = []
      if (cnt.play != null) parts.push(formatCount(cnt.play) + '播放')
      if (m.duration) parts.push(formatDuration(m.duration))
      const v = normalizeVod({
        vod_id: bvid || ('av' + aid),
        vod_name: m.title || m.intro || '',
        vod_pic: m.cover || '',
        vod_remarks: parts.join(' · ') || '收藏',
        vod_actor: upper.name || '',
        vod_content: m.intro || '',
      })
      if (upper.mid) v.bili_mid = String(upper.mid)
      list.push(v)
    }
    const hasMore = d.has_more !== false && medias.length > 0
    return {
      page: pg,
      pagecount: hasMore ? pg + 1 : pg,
      limit: 20,
      total: Number(d.info && d.info.media_count) || 0,
      list,
    }
  }

  function followCategory(pg, f) {
    if (!hasLoginCookie()) {
      return needLoginResult(pg, '登录后可查看追番/追剧列表（请到首页「配置」登录）')
    }
    const mid = myMid()
    if (!mid) return needLoginResult(pg, '无法获取当前账号 UID，请重新登录')
    const type = String(f.type || '1')
    const j = requestApi('/x/space/bangumi/follow/list', {
      vmid: mid,
      type,
      follow_status: 0,
      pn: pg,
      ps: 20,
    }, {
      timeout: 4500,
      referer: 'https://space.bilibili.com/' + mid + '/bangumi',
    })
    const d = j.data || {}
    const items = Array.isArray(d.list) ? d.list : []
    const list = items.map((it) => mapPgcItem(it, {})).filter(Boolean)
    const total = Number(d.total) || 0
    const hasMore = total ? pg * 20 < total : list.length >= 20
    return { page: pg, pagecount: hasMore ? pg + 1 : pg, limit: 20, total, list }
  }

  /** UP 主信息（完整空间页头部：头像/昵称/签名/等级/粉丝/关注/是否已关注）。 */
  function spaceInfo(mid) {
    const m = String(mid || '').replace(/[^\d]/g, '')
    if (!m) return { ok: false, msg: '缺少 UP 主 UID', mid: '', name: '', face: '', sign: '', level: 0, fans: 0, following: 0, followed: false }
    let name = ''
    let face = ''
    let sign = ''
    let level = 0
    let official = ''
    let fans = 0
    try {
      const j = requestApi('/x/space/wbi/acc/info', { mid: m }, {
        wbi: true,
        timeout: 5000,
        referer: 'https://space.bilibili.com/' + m,
      })
      const d = j.data || {}
      name = String(d.name || '')
      face = String(d.face || '')
      sign = String(d.sign || '')
      level = Number(d.level) || 0
      official = String((d.official && d.official.title) || '')
      if (d.fans != null) fans = Number(d.fans) || 0
    } catch (_) {
      // acc/info 偶发风控时退回 web-interface/card（游客也能读）
      try {
        const j = requestApi('/x/web-interface/card', { mid: m }, {
          timeout: 4500,
          referer: 'https://space.bilibili.com/' + m,
        })
        const d = j.data || {}
        const c = d.card || {}
        name = name || String(c.name || '')
        face = face || String(c.face || '')
        sign = sign || String(c.sign || '')
        level = level || Number(c.level_info && c.level_info.current_level) || 0
        fans = fans || Number(d.follower) || 0
        official = official || String((c.official && c.Official && c.official.title) || '')
      } catch (_e) { /* 下面按空信息返回 */ }
    }
    let following = 0
    try {
      const s = requestApi('/x/relation/stat', { vmid: m }, {
        timeout: 4000,
        referer: 'https://space.bilibili.com/' + m,
      })
      const sd = s.data || {}
      fans = Number(sd.follower) || fans
      following = Number(sd.following) || 0
    } catch (_) { /* 统计读取失败不影响空间页主体 */ }
    let followed = false
    if (hasLoginCookie()) {
      try {
        const r = requestApi('/x/relation', { fid: m }, {
          timeout: 3500,
          referer: 'https://space.bilibili.com/' + m,
        })
        const attr = Number(r.data && r.data.attribute) || 0
        followed = attr === 2 || attr === 6
      } catch (_) { /* 登录态异常时按未关注展示 */ }
    }
    return {
      ok: true,
      mid: m,
      name: cleanText(name) || ('UID ' + m),
      face: normalizePic(face),
      sign: cleanText(sign),
      level,
      fans,
      following,
      followed,
      official,
    }
  }

  /** UP 主投稿列表；可选 keyword 做空间内搜索。 */
  function spaceVideos(mid, page, order, keyword) {
    const m = String(mid || '').replace(/[^\d]/g, '')
    const pg = Math.max(1, parseInt(page || '1', 10) || 1)
    const kw = String(keyword || '').trim()
    if (!m) return { page: pg, pagecount: 0, limit: 12, total: 0, list: [] }
    const params = {
      mid: m,
      pn: pg,
      ps: 12,
      tid: 0,
      order: String(order || 'pubdate'),
      platform: 'web',
      web_location: 333.1387,
      order_avoided: true,
      dm_img_list: '[]',
      dm_img_str: nodeCrypto.randomBytes(24).toString('base64').slice(0, 32),
      dm_cover_img_str: nodeCrypto.randomBytes(32).toString('base64').slice(0, 44),
      dm_img_inter: '{"ds":[],"wh":[0,0,0],"of":[0,0,0]}',
    }
    if (kw) params.keyword = kw
    const j = requestApi('/x/space/wbi/arc/search', params, {
      wbi: true,
      timeout: 5000,
      referer: 'https://space.bilibili.com/' + m,
    })
    const d = j.data || {}
    const vlist = (d.list && d.list.vlist) || []
    const list = []
    for (const it of vlist) {
      if (!it) continue
      const v = mapUgcItem(Object.assign({}, it, {
        owner: { mid: m, name: it.author || '' },
        pubdate: it.created,
      }), { search: true })
      if (v) list.push(v)
    }
    const total = Number(d.page && d.page.count) || Number(d.page && d.page.ps) * pg || list.length
    const hasMore = list.length > 0 && pg * 12 < total
    return { page: pg, pagecount: hasMore ? pg + 1 : pg, limit: 12, total, list }
  }

  /** UP 主空间动态流（空间页「动态」页签）。 */
  function spaceDynamics(mid, page, offset) {
    const m = String(mid || '').replace(/[^\d]/g, '')
    const pg = Math.max(1, parseInt(page || '1', 10) || 1)
    if (!m) return { page: pg, pagecount: 0, limit: 20, total: 0, list: [] }
    const key = 'space_dyn|' + m
    const off = pg === 1 ? '' : String(offset || spaceDynamicOffsetCache.get(key + '|' + pg) || '')
    if (pg > 1 && !off) return { page: pg, pagecount: pg, limit: 20, total: 0, list: [] }
    const j = requestApi('/x/polymer/web-dynamic/v1/feed/space', {
      host_mid: m,
      offset: off,
      timezone_offset: -480,
      features: 'itemOpusStyle',
      platform: 'web',
    }, { wbi: true, timeout: 5000, referer: 'https://space.bilibili.com/' + m })
    const d = j.data || {}
    const items = Array.isArray(d.items) ? d.items : []
    const list = items.map((it) => mapDynamicItem(it)).filter(Boolean)
    const next = d.has_more && d.offset ? String(d.offset) : ''
    if (next) spaceDynamicOffsetCache.set(key + '|' + (pg + 1), next)
    return { page: pg, pagecount: next ? pg + 1 : pg, limit: 20, total: 0, offset: next, list }
  }

  /** UP 主合集 / 系列列表（含每组的视频列表）。 */
  function spaceCollections(mid, page) {
    const m = String(mid || '').replace(/[^\d]/g, '')
    const pg = Math.max(1, parseInt(page || '1', 10) || 1)
    if (!m) return { page: pg, pagecount: 0, limit: 10, total: 0, list: [] }
    const j = requestApi('/x/polymer/web-space/home/seasons_series', {
      mid: m,
      page_num: pg,
      page_size: 10,
    }, { wbi: true, timeout: 5000, referer: 'https://space.bilibili.com/' + m })
    const d = j.data || {}
    const il = d.items_lists || {}
    const rawGroups = []
      .concat(Array.isArray(il.seasons_list) ? il.seasons_list.map((g) => ({ g, kind: '合集' })) : [])
      .concat(Array.isArray(il.series_list) ? il.series_list.map((g) => ({ g, kind: '系列' })) : [])
    const list = []
    for (const { g, kind } of rawGroups) {
      const meta = (g && g.meta) || {}
      const archives = Array.isArray(g && g.archives) ? g.archives : []
      const items = archives.map((it) => mapUgcItem(Object.assign({}, it, {
        owner: { mid: m, name: '' },
      }))).filter(Boolean)
      const id = String((meta.season_id || meta.series_id || (g && g.id) || '') || '')
      const name = cleanText(meta.name || meta.title || '') || kind
      if (!id && !items.length) continue
      list.push({
        id,
        kind,
        name,
        cover: normalizePic(meta.cover || (items[0] && items[0].vod_pic) || ''),
        total: Number(meta.total) || items.length,
        desc: cleanText(meta.description || ''),
        list: items,
      })
    }
    const pgInfo = il.page || {}
    const total = Number(pgInfo.total) || list.length
    const hasMore = list.length > 0 && pg * 10 < total
    return { page: pg, pagecount: hasMore ? pg + 1 : pg, limit: 10, total, list }
  }

  function myLoginMid() {
    const ck = String(D.readCookie() || '')
    const m = /(?:^|;\s*)DedeUserID=(\d+)/.exec(ck)
    return m ? m[1] : ''
  }

  /** 当前登录账号的关注列表（关注管理页）。 */
  function followingList(page) {
    if (!hasLoginCookie()) throw new BiliError(-101, mapBiliCode(-101, '账号未登录'))
    const pg = Math.max(1, parseInt(page || '1', 10) || 1)
    const mid = myLoginMid()
    if (!mid) throw new BiliError(-101, '无法获取当前账号 UID，请重新登录')
    const j = requestApi('/x/relation/followings', {
      vmid: mid,
      pn: pg,
      ps: 20,
      order_type: 'attention',
    }, { timeout: 4500, referer: 'https://space.bilibili.com/' + mid })
    const d = j.data || {}
    const items = Array.isArray(d.list) ? d.list : []
    const list = items.map((it) => ({
      mid: String(it.mid || ''),
      uname: cleanText(it.uname || ''),
      face: normalizePic(it.face || ''),
      sign: cleanText(it.sign || ''),
      official: cleanText((it.official_verify && it.official_verify.title) || ''),
      fans: Number(it.fans) || 0,
    })).filter((x) => x.mid)
    const total = Number(d.total) || list.length
    const hasMore = list.length > 0 && pg * 20 < total
    return { page: pg, pagecount: hasMore ? pg + 1 : pg, limit: 20, total, list }
  }

  /** 搜索联想词（B 站搜索页）。 */
  function searchSuggest(term) {
    const wd = String(term || '').trim()
    if (!wd) return { ok: true, list: [] }
    const url = 'https://s.search.bilibili.com/main/suggest?term=' + encodeURIComponent(wd) + '&main_ver=v1'
    const r = D.request(url, { timeout: 3000, referer: 'https://search.bilibili.com/', method: 'GET' })
    if (!r || !r.json) return { ok: true, list: [] }
    const tags = (r.json.result && r.json.result.tag) || []
    const list = []
    for (const t of tags) {
      const v = String((t && (t.value || t.term)) || '')
        .replace(/<[^>]+>/g, '').trim()
      if (v && !list.includes(v)) list.push(v)
      if (list.length >= 10) break
    }
    return { ok: true, list }
  }

  function home() {
    return {
      class: HOME_CLASSES.map((c) => Object.assign({}, c)),
      filters: JSON.parse(JSON.stringify(HOME_FILTERS)),
      list: [],
    }
  }

  function category(tid, page, filters) {
    const pg = Math.max(1, parseInt(page || '1', 10) || 1)
    const f = filters && typeof filters === 'object' ? filters : {}
    const key = String(tid || '')
    /** 排行榜 -352 风控时降级热门榜，避免首屏直接空白报错；榜单旧数据不如热门兜底可靠 */
    function rankRiskFallback(e) {
      const code = Number((e && (e.biliCode != null ? e.biliCode : e.code)) || 0)
      if (code !== -352) return null
      try {
        const hot = category('popular', 1, {})
        const list = (hot && hot.list) || []
        if (!list.length) return null
        return {
          page: 1,
          pagecount: 1,
          limit: list.length,
          total: list.length,
          list,
          msg: 'B 站排行榜风控校验失败（-352），已为你显示热门榜',
        }
      } catch (_) {
        return null
      }
    }
    if (key === 'recommend') {
      const freshSeed = Number(f._fresh) ? Math.max(1, Math.floor(Number(f._fresh) % 100000)) : 0
      const params = {
        web_location: 1430650,
        y_num: 4,
        x_num: 3,
        fresh_type: pg === 1 && !freshSeed ? 0 : 4,
        feed_version: 'V8',
        homepage_ver: 1,
        ps: 20,
        fresh_idx_1h: pg + freshSeed,
        fetch_row: pg,
        fresh_idx: pg + freshSeed,
        brush: pg,
      }
      const j = requestApi('/x/web-interface/wbi/index/top/feed/rcmd', params, { wbi: true, timeout: 4500 })
      const items = (j.data && j.data.item) || []
      const list = []
      for (const it of items) {
        if (!it || it.goto !== 'av') continue
        const v = mapUgcItem(it)
        if (v) list.push(v)
      }
      return { page: pg, pagecount: list.length ? pg + 1 : pg, limit: 20, total: 0, list }
    }
    if (key === 'popular') {
      const j = requestApi('/x/web-interface/popular', { pn: pg, ps: 20 }, { timeout: 4500 })
      const items = (j.data && j.data.list) || []
      const list = items.map((it) => mapUgcItem(it)).filter(Boolean)
      return { page: pg, pagecount: list.length ? pg + 1 : pg, limit: 20, total: 0, list }
    }
    if (key === 'weekly') {
      if (pg > 1) return { page: pg, pagecount: 1, limit: 20, total: 0, list: [] }
      const lj = requestApi('/x/web-interface/popular/series/list', {}, { timeout: 4500 })
      const weeks = (lj.data && lj.data.list) || []
      const number = Number(f.number || (weeks[0] && weeks[0].number) || 0)
      if (!number) return { page: 1, pagecount: 1, limit: 20, total: 0, list: [] }
      const j = requestApi('/x/web-interface/popular/series/one', { number }, { wbi: true, timeout: 4500 })
      const d = j.data || {}
      const items = Array.isArray(d.list) ? d.list : []
      const list = items.map((it) => mapUgcItem(it)).filter(Boolean)
      const subject = cleanText((d.config && d.config.subject) || '')
      return { page: 1, pagecount: 1, limit: 20, total: list.length, list, msg: subject ? '本周主题：' + subject : '' }
    }
    if (key === 'precious') {
      if (pg > 1) return { page: pg, pagecount: 1, limit: 20, total: 0, list: [] }
      const j = requestApi('/x/web-interface/popular/precious', { page_size: 100, page: 1 }, { timeout: 5000 })
      const d = j.data || {}
      const items = Array.isArray(d.list) ? d.list : []
      const list = items.map((it) => mapUgcItem(it)).filter(Boolean)
      return { page: 1, pagecount: 1, limit: 100, total: list.length, list, msg: cleanText(d.explain || '') }
    }
    if (key === 'ranking') {
      if (pg > 1) return { page: pg, pagecount: 1, limit: 20, total: 0, list: [] }
      try {
        const j = requestApi('/x/web-interface/ranking/v2', { rid: '0', type: 'all' }, { wbi: true, timeout: 4500 })
        const items = (j.data && j.data.list) || []
        const list = items.map((it) => mapUgcItem(it)).filter(Boolean)
        return { page: 1, pagecount: 1, limit: 100, total: list.length, list }
      } catch (e) {
        const fb = rankRiskFallback(e)
        if (fb) return fb
        throw e
      }
    }
    if (key === 'rank') {
      const rid = String(f.rid || '0')
      if (pg > 1) return { page: pg, pagecount: 1, limit: 20, total: 0, list: [] }
      try {
        const j = requestApi('/x/web-interface/ranking/v2', { rid, type: 'all' }, { wbi: true, timeout: 4500 })
        const items = (j.data && j.data.list) || []
        const list = items.map((it) => mapUgcItem(it)).filter(Boolean)
        return { page: 1, pagecount: 1, limit: 20, total: list.length, list }
      } catch (e) {
        const fb = rankRiskFallback(e)
        if (fb) return fb
        throw e
      }
    }
    if (key === 'bangumi' || key === 'cinema') {
      const def = key === 'bangumi' ? '1' : '2'
      const st = parseInt(String(f.season_type || def), 10) || Number(def)
      const params = {
        st: 1,
        order: 3,
        season_version: -1,
        spoken_language_type: -1,
        area: -1,
        is_finish: -1,
        copyright: -1,
        season_status: -1,
        season_month: -1,
        year: -1,
        style_id: -1,
        sort: 0,
        season_type: st,
        pagesize: 20,
        type: 1,
        page: pg,
      }
      const j = requestApi('/pgc/season/index/result', params, { timeout: 4500 })
      const d = j.data || {}
      const items = d.list || []
      const list = items.map((it) => mapPgcItem(it, { index: true })).filter(Boolean)
      const hasNext = !!d.has_next
      return { page: pg, pagecount: hasNext ? pg + 1 : pg, limit: 20, total: 0, list }
    }
    if (key === 'live') return liveCategory(pg)
    if (key === 'dynamic') return dynamicCategory(pg)
    if (key === 'history') return historyCategory(pg)
    if (key === 'later') return laterCategory(pg)
    if (key === 'favorite') return favoriteCategory(pg, f)
    if (key === 'follow') return followCategory(pg, f)
    throw new Error('B 站引擎不支持的分类：' + key)
  }

  // ---------------------------------------------------------------- 搜索

  function search(wd, page, opts) {
    const keyword = String(wd || '').trim()
    const pg = Math.max(1, parseInt(page || '1', 10) || 1)
    if (!keyword) return { page: pg, pagecount: 0, limit: 20, total: 0, list: [] }
    const o = opts && typeof opts === 'object' ? opts : {}
    const searchType = String(o.search_type || 'all')
    const order = String(o.order || 'totalrank')
    const duration = String(o.duration || '0')
    const searchParams = (st) => {
      const params = {
        search_type: st,
        keyword,
        page: pg,
        page_size: 20,
        platform: 'pc',
        web_location: 1430654,
      }
      if (st === 'video') {
        if (order && order !== 'totalrank') params.order = order
        if (duration && duration !== '0') params.duration = duration
      }
      return params
    }
    if (searchType !== 'all') {
      const j = requestApi('/x/web-interface/wbi/search/type', searchParams(searchType), {
        wbi: true,
        timeout: 3500,
        referer: 'https://search.bilibili.com/',
      })
      const d = j.data || {}
      // live 搜索的 result 不是数组，而是 { live_room: [...], live_user: [...] }
      const rawResult = d.result
      const items = Array.isArray(rawResult)
        ? rawResult
        : (searchType === 'live' && rawResult && typeof rawResult === 'object')
          ? (rawResult.live_room || [])
          : []
      let list = []
      if (searchType === 'live') list = items.map((it) => mapLiveItem(it)).filter(Boolean)
      else if (searchType === 'media_bangumi' || searchType === 'media_ft') {
        list = items.map((it) => mapPgcItem(it, {})).filter(Boolean)
      } else {
        list = items.map((it) => mapUgcItem(it, { search: true })).filter(Boolean)
      }
      const numPages = Number(d.numPages) || 0
      return {
        page: pg,
        pagecount: numPages || (list.length ? pg + 1 : pg),
        limit: 20,
        total: Number(d.numResults) || list.length,
        list,
      }
    }
    const started = Date.now()
    const list = []
    const seen = new Set()
    let firstErr = null
    const push = (v) => {
      if (!v || !v.vod_id || seen.has(v.vod_id)) return
      seen.add(v.vod_id)
      list.push(v)
    }
    let numPages = 0
    let total = 0
    try {
      const j = requestApi('/x/web-interface/wbi/search/type', searchParams('video'), {
        wbi: true,
        timeout: 3500,
        referer: 'https://search.bilibili.com/',
      })
      const d = j.data || {}
      numPages = Number(d.numPages) || 0
      total = Number(d.numResults) || 0
      for (const it of (d.result || [])) push(mapUgcItem(it, { search: true }))
    } catch (e) {
      firstErr = e
      // video 搜索失败不直接放弃：番剧/影视搜索可能仍可用；全失败才抛（保留首个错误）
      if (Date.now() - started > 5000) throw e
    }
    // 第 1 页补番剧 / 影视（与 B 站搜索的「番剧/影视」分类对齐）；超过预算就跳过
    if (pg === 1) {
      const extra = ['media_bangumi', 'media_ft']
      for (const st of extra) {
        if (Date.now() - started > 4200) break
        try {
          const j = requestApi('/x/web-interface/wbi/search/type', {
            search_type: st,
            keyword,
            page: 1,
            page_size: 20,
            platform: 'pc',
            web_location: 1430654,
          }, { wbi: true, timeout: 2800, referer: 'https://search.bilibili.com/' })
          const items = (j.data && j.data.result) || []
          let n = 0
          for (const it of items) {
            if (n >= 5) break
            const v = mapPgcItem(it, {})
            if (v) { push(v); n++ }
          }
        } catch (e) {
          if (!firstErr) firstErr = e
        }
      }
    }
    if (!list.length && firstErr) throw firstErr
    return {
      page: pg,
      pagecount: numPages || (list.length ? pg + 1 : pg),
      limit: 20,
      total: total || list.length,
      list,
    }
  }

  // ---------------------------------------------------------------- 详情

  function resolveUgcParams(id) {
    const s = String(id || '').trim()
    if (/^BV[0-9A-Za-z]+$/.test(s)) return { bvid: s }
    const av = /^av(\d+)$/i.exec(s)
    if (av) return { aid: av[1] }
    if (/^\d+$/.test(s)) return { aid: s }
    return { bvid: s }
  }

  function getAid(id) {
    const s = String(id || '').trim()
    const av = /^av(\d+)$/i.exec(s)
    if (av) return av[1]
    if (/^\d+$/.test(s)) return s
    if (aidCache.has(s)) return aidCache.get(s)
    const p = resolveUgcParams(s)
    const j = requestApi('/x/web-interface/view', p, { timeout: 4000 })
    const d = j.data || {}
    if (d.bvid && d.aid) aidCache.set(String(d.bvid), String(d.aid))
    return d.aid ? String(d.aid) : ''
  }

  function ugcDetail(id) {
    const p = resolveUgcParams(id)
    const j = requestApi('/x/web-interface/view', p, { timeout: 4500 })
    const d = j.data || {}
    if (!d.bvid || !d.aid) throw new BiliError(-404, 'B 站视频不存在或已失效')
    aidCache.set(String(d.bvid), String(d.aid))
    const owner = d.owner || {}
    const stat = d.stat || {}
    const pages = Array.isArray(d.pages) && d.pages.length
      ? d.pages
      : [{ cid: d.cid, page: 1, part: d.title, duration: d.duration }]
    const rows = []
    for (let i = 0; i < pages.length; i++) {
      const p0 = pages[i] || {}
      const cid = p0.cid
      if (!cid) continue
      const partRaw = String(p0.part || '').trim()
      // 个别视频（如 BV136mEBRExE）单 P 的 part 是 UUID，直接显示很怪，回落到视频标题
      const partLooksId = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(partRaw)
      const partName = partLooksId ? String(d.title || partRaw || '正片') : (partRaw || String(d.title || '正片'))
      const label = sanitizeLabel(pages.length > 1
        ? ('P' + (p0.page || (i + 1)) + ' ' + partName)
        : partName)
      rows.push((label || ('P' + (i + 1))) + '$bili:ugc:' + d.bvid + ':' + cid + ':' + d.aid)
    }
    const infoLines = []
    if (d.desc) infoLines.push(cleanMultiline(d.desc))
    const vod = normalizeVod({
      vod_id: d.bvid,
      vod_name: d.title || d.bvid,
      vod_pic: d.pic || '',
      vod_remarks: formatCount(stat.view) + '播放 · ' + formatCount(stat.danmaku) + '弹幕',
      vod_year: d.pubdate ? String(new Date(Number(d.pubdate) * 1000).getFullYear()) : '',
      vod_pubdate: d.pubdate ? formatDate(d.pubdate) : '',
      vod_area: d.tname || d.tname_v2 || 'B站',
      vod_actor: owner.name || '',
      vod_director: owner.name || '',
      vod_content: infoLines.join('\n'),
      vod_tag: d.tname || d.tname_v2 || '',
      vod_class: d.tname || d.tname_v2 || '',
    })
    vod.vod_play_from = 'B站视频'
    vod.vod_play_url = rows.join('#')
    // 合集（ugc_season）：作为额外线路挂在分P后面，DetailView 的线路签可直接切换
    const season = d.ugc_season
    if (season && Array.isArray(season.sections)) {
      const epRows = []
      for (const sec of season.sections) {
        for (const ep of (sec && sec.episodes) || []) {
          const arc = (ep && ep.arc) || {}
          const bvid = String((ep && ep.bvid) || arc.bvid || '')
          const cid = ep && (ep.cid || (ep.page && ep.page.cid))
          const aid = (ep && ep.aid) || arc.aid
          if (!bvid || !cid || !aid) continue
          const title = sanitizeLabel(String((ep && ep.title) || arc.title || '').trim()) || ('合集 ' + (epRows.length + 1))
          epRows.push(title + '$bili:ugc:' + bvid + ':' + cid + ':' + aid)
        }
      }
      if (epRows.length > 1) {
        vod.vod_play_from += '$$$' + (sanitizeLabel('合集：' + (season.title || '合集')) || '合集')
        vod.vod_play_url += '$$$' + epRows.join('#')
      }
    }
    if (owner.mid) vod.bili_mid = String(owner.mid)
    const face = normalizePic(owner.face || '')
    if (face) vod.bili_face = face
    vod.bili_like = Number(stat.like) || 0
    vod.bili_coin = Number(stat.coin) || 0
    vod.bili_fav = Number(stat.favorite) || 0
    vod.bili_share = Number(stat.share) || 0
    return { list: [vod] }
  }

  /** 官方 PGC 单集片头片尾：season episodes[].skip.op/ed（秒）→ skips（毫秒）。 */
  function pgcEpisodeSkips(ep) {
    const s = ep && ep.skip
    if (!s || typeof s !== 'object') return []
    const out = []
    const op = s.op || null
    const ed = s.ed || null
    if (op) {
      const a = Number(op.start)
      const b = Number(op.end)
      if (Number.isFinite(a) && Number.isFinite(b) && a >= 0 && b > a) {
        out.push({ type: 'opening', start: Math.round(a * 1000), end: Math.round(b * 1000) })
      }
    }
    if (ed) {
      const a = Number(ed.start)
      const b = Number(ed.end)
      if (Number.isFinite(a) && Number.isFinite(b) && a > 0 && b > a) {
        out.push({ type: 'ending', start: Math.round(a * 1000), end: Math.round(b * 1000) })
      }
    }
    return out
  }
  function cachePgcSeasonSkips(x) {
    const eps = Array.isArray(x && x.episodes) ? x.episodes : []
    const now = Date.now()
    for (const ep of eps) {
      if (!ep || !ep.ep_id) continue
      pgcSkipCache.set(String(ep.ep_id), { at: now, list: pgcEpisodeSkips(ep) })
    }
  }
  function fetchPgcSkips(ep) {
    const key = String(ep || '').replace(/[^\d]/g, '')
    if (!key) return []
    const hit = pgcSkipCache.get(key)
    if (hit && Date.now() - hit.at < 10 * 60 * 1000) {
      return hit.list.map((s) => Object.assign({}, s))
    }
    try {
      const j = requestApi('/pgc/view/web/season', { ep_id: key }, { timeout: 2800 })
      cachePgcSeasonSkips(j.result || j.data || {})
    } catch (_) {
      /* 拿不到官方片头片尾不影响播放 */
    }
    const fresh = pgcSkipCache.get(key)
    return fresh ? fresh.list.map((s) => Object.assign({}, s)) : []
  }

  function pgcDetail(id) {
    const s = String(id || '').trim()
    const params = {}
    if (/^ep\d+$/i.test(s)) params.ep_id = s.slice(2)
    else if (/^ss\d+$/i.test(s)) params.season_id = s.slice(2)
    else if (/^\d+$/.test(s)) params.season_id = s
    else throw new BiliError(-404, '无法识别的 B 站番剧/影视 ID：' + s)
    const j = requestApi('/pgc/view/web/season', params, { timeout: 4500 })
    const x = j.result || j.data || {}
    if (!x.season_id) throw new BiliError(-404, 'B 站番剧/影视不存在或已失效')
    const episodes = Array.isArray(x.episodes) ? x.episodes : []
    cachePgcSeasonSkips(x)
    const firstAidEp = episodes.find((e) => e && e.aid)
    if (firstAidEp) pgcAidCache.set(String(x.season_id), String(firstAidEp.aid))
    const rows = []
    for (let i = 0; i < episodes.length; i++) {
      const ep = episodes[i] || {}
      if (!ep.ep_id) continue
      const num = ep.title || String(i + 1)
      const label = sanitizeLabel(num + (ep.long_title ? ' ' + ep.long_title : ''))
      rows.push((label || ('第' + (i + 1) + '话')) + '$bili:pgc:' + ep.ep_id + ':' + (ep.cid || 0) + ':' + (ep.bvid || ''))
    }
    const isBangumi = Number(x.type) === 1 || Number(x.type) === 4
    const areaNames = (Array.isArray(x.areas) ? x.areas : [])
      .map((a) => (typeof a === 'string' ? a : (a && (a.name || a.label)) || ''))
      .filter(Boolean)
    const styleNames = (Array.isArray(x.styles) ? x.styles : [])
      .map((a) => (typeof a === 'string' ? a : (a && (a.name || a.label)) || ''))
      .filter(Boolean)
    const infoLines = []
    if (x.evaluate) infoLines.push(cleanMultiline(x.evaluate))
    const meta = []
    if (areaNames.length) meta.push('地区：' + areaNames.join(' / '))
    if (styleNames.length) meta.push('类型：' + styleNames.join(' / '))
    if (x.rating && x.rating.score) meta.push('评分：' + x.rating.score)
    if (meta.length) infoLines.push(meta.join('　'))
    const actors = Array.isArray(x.actors)
      ? x.actors.map((a) => (typeof a === 'string' ? a : (a && (a.name || a.actor)) || '')).filter(Boolean)
      : []
    const vod = normalizeVod({
      vod_id: 'ss' + x.season_id,
      vod_name: x.title || ('ss' + x.season_id),
      vod_pic: x.cover || '',
      vod_remarks: (episodes.length ? episodes.length + '集' : '') + (isBangumi ? ' · 番剧' : ' · 影视'),
      vod_score: x.rating && x.rating.score ? String(x.rating.score) : '',
      vod_year: x.publish && x.publish.pub_time ? String(x.publish.pub_time).slice(0, 4) : '',
      vod_area: areaNames.join(' / '),
      vod_actor: actors.join(' / ') || (x.up_info && x.up_info.uname) || '',
      vod_content: infoLines.join('\n'),
    })
    vod.vod_play_from = isBangumi ? 'B站番剧' : 'B站影视'
    vod.vod_play_url = rows.join('#')
    const series = pgcSeriesInfo(x)
    if (series) vod.vod_series = series
    // 预告 / PV / 花絮（x.section）：作为额外线路挂在正片后面，DetailView 的线路签会自动出现
    const sections = Array.isArray(x.section) ? x.section : []
    const extraFrom = []
    const extraUrls = []
    for (const sec of sections) {
      const eps = Array.isArray(sec && sec.episodes) ? sec.episodes : []
      const secRows = []
      for (let i = 0; i < eps.length; i++) {
        const ep = eps[i] || {}
        const epId = ep.ep_id || ep.id
        if (!epId) continue
        const label = sanitizeLabel(String(ep.title || '').trim() + (ep.long_title ? ' ' + ep.long_title : '') || ('预告 ' + (i + 1)))
        secRows.push((label || ('预告 ' + (i + 1))) + '$bili:pgc:' + epId + ':' + (ep.cid || 0) + ':' + (ep.bvid || ''))
      }
      if (!secRows.length) continue
      extraFrom.push(sanitizeLabel(sec.title || '预告花絮') || '预告花絮')
      extraUrls.push(secRows.join('#'))
    }
    if (extraFrom.length) {
      vod.vod_play_from += '$$$' + extraFrom.join('$$$')
      vod.vod_play_url += '$$$' + extraUrls.join('$$$')
    }
    return { list: [vod] }
  }

  function detail(id) {
    const raw = String(id || '').trim()
    const live = /^live:(\d+)$/i.exec(raw)
    if (live) return liveDetail(live[1])
    const dyn = /^dyn:([0-9A-Za-z_-]+)$/.exec(raw)
    if (dyn) return dynamicTextDetail(dyn[1])
    if (/^(?:ss|ep)\d+$/i.test(raw)) return pgcDetail(raw)
    return ugcDetail(raw)
  }

  /** 相关推荐：UGC 走 archive/related；PGC（ss/ep）返回官方 season.seasons 同系列其他季。 */
  function related(id) {
    const raw = String(id || '').trim()
    if (/^(?:ss|ep)\d+$/i.test(raw)) {
      const params = {}
      if (/^ep/i.test(raw)) params.ep_id = raw.replace(/^ep/i, '')
      else params.season_id = raw.replace(/^ss/i, '')
      const j = requestApi('/pgc/view/web/season', params, { timeout: 4500 })
      const x = j.result || j.data || {}
      const cur = Number(x.season_id) || 0
      const seasons = Array.isArray(x.seasons) ? x.seasons : []
      const list = []
      for (const s of seasons) {
        if (!s || typeof s !== 'object') continue
        const sid = Number(s.season_id) || 0
        if (!sid || sid === cur) continue
        const v = normalizeVod({
          vod_id: 'ss' + sid,
          vod_name: cleanText(String(s.season_title || s.title || '').trim()) || ('ss' + sid),
          vod_pic: s.cover || '',
          vod_remarks: (s.new_ep && s.new_ep.index_show) || s.badge || '',
          vod_score: s.rating && s.rating.score ? String(s.rating.score) : '',
        })
        list.push(v)
        if (list.length >= 12) break
      }
      return { list }
    }
    if (!/^(?:BV[0-9A-Za-z]+|av\d+|\d+)$/i.test(raw)) return { list: [] }
    const p = resolveUgcParams(raw)
    const j = requestApi('/x/web-interface/archive/related', p, { timeout: 4500 })
    const items = Array.isArray(j.data) ? j.data : []
    // B 站该接口单页约返回 40 条且没有分页参数；TV 横向轨道保留完整候选，避免到 12 个后右键像“翻不过去”。
    return { list: items.slice(0, BILI_RELATED_LIMIT).map((it) => mapUgcItem(it)).filter(Boolean) }
  }

  // ---------------------------------------------------------------- 评论

  function mapReplyLite(r) {
    if (!r) return null
    const content = r.content || {}
    const pics = Array.isArray(content.pictures)
      ? content.pictures.map((p) => normalizePic((p && (p.img_src || p.url)) || '')).filter(Boolean).slice(0, 9)
      : []
    return {
      rpid: String(r.rpid || ''),
      root: String(r.root || ''),
      parent: String(r.parent || ''),
      uname: (r.member && r.member.uname) || '',
      avatar: normalizePic((r.member && r.member.avatar) || ''),
      message: content.message || '',
      pictures: pics,
      like: Number(r.like) || 0,
      liked: !!(r.action && Number(r.action.like) === 1),
      isTop: !!(r.is_top || r.isTop),
      ctime: Number(r.ctime) || 0,
      timeText: formatTime(r.ctime),
      mid: String(r.mid || ''),
    }
  }

  function mapReply(r, upMid) {
    const lite = mapReplyLite(r)
    if (!lite) return null
    return Object.assign(lite, {
      rcount: Number(r.rcount) || 0,
      isUp: !!(upMid && String(r.mid) === String(upMid)),
      replies: Array.isArray(r.replies) ? r.replies.slice(0, 3).map(mapReplyLite).filter(Boolean) : [],
    })
  }

  // 主路径用 WBI /x/v2/reply/wbi/main（游客也能拿满 20 条 + 游标翻页）；下面保留旧版 /x/v2/reply 兜底
  /** 评论对象：UGC 用视频 aid；PGC 用第一集 aid（与 PiliPlus 的 oid=episode aid 对齐） */
  function resolveCommentOid(raw) {
    const s = String(raw || '').trim()
    if (/^ss\d+$/i.test(s)) {
      const sid = s.slice(2)
      if (pgcAidCache.has(sid)) return pgcAidCache.get(sid)
      try {
        const j = requestApi('/pgc/view/web/season', { season_id: sid }, { timeout: 4500 })
        const x = j.result || j.data || {}
        const eps = Array.isArray(x.episodes) ? x.episodes : []
        const ep = eps.find((e) => e && e.aid)
        if (ep) {
          pgcAidCache.set(sid, String(ep.aid))
          return String(ep.aid)
        }
      } catch (_) { /* 回落 season_id */ }
      return sid
    }
    if (/^ep\d+$/i.test(s)) throw new Error('请从番剧详情页打开评论（当前 ID 为单集）')
    return getAid(s)
  }

  function commentsMain(id, opts) {
    const o = opts || {}
    const cfg = D.readConfig()
    const page = Math.max(1, parseInt(o.page || '1', 10) || 1)
    const sort = o.sort === 0 || o.sort === '0' ? 0 : (o.sort === 1 || o.sort === '1' ? 1 : cfg.commentsSort)
    const mode = sort === 0 ? 2 : 3
    const raw = String(id || '').trim()
    if (/^dyn:/i.test(raw) || /^live:/i.test(raw)) {
      return { ok: true, page: 1, sort, total: 0, replies: [], disabled: true, end: true }
    }
    const isPgc = /^ss\d+$/i.test(raw)
    let oid = resolveCommentOid(raw)
    if (!oid) throw new Error('无法解析评论对象 ID')
    const cursorKey = oid + '|' + mode
    const cache = commentCursorCache.get(cursorKey) || {}
    let offset = ''
    if (page > 1) {
      if (cache[page] === undefined) {
        return { ok: true, page, sort, total: Number(cache.all_count) || 0, replies: [], disabled: false, end: true }
      }
      offset = cache[page]
    }
    let d = null
    try {
      const j = requestApi('/x/v2/reply/wbi/main', {
        oid,
        type: 1,
        pagination_str: JSON.stringify({ offset }),
        mode,
        plat: 1,
        web_location: 1315875,
      }, {
        wbi: true,
        timeout: 4500,
        referer: isPgc ? 'https://www.bilibili.com/bangumi/' : 'https://www.bilibili.com/',
      })
      d = j.data || {}
    } catch (e) {
      // 主接口风控/不可用时退回旧版分页（条数少但至少有内容）
      if (e && (Number(e.biliCode) === -352 || Number(e.biliCode) === -403 || Number(e.biliCode) === -412)) {
        return commentsLegacy(id, { page, sort })
      }
      throw e
    }
    const cursor = d.cursor || {}
    const nextOffset = cursor.pagination_reply && cursor.pagination_reply.next_offset
    const isEnd = !!cursor.is_end || !nextOffset
    const allCount = Number(cursor.all_count) || 0
    const nextCache = { all_count: allCount }
    if (!isEnd && page < 50) nextCache[page + 1] = nextOffset
    commentCursorCache.set(cursorKey, nextCache)
    const upMid = d.upper && d.upper.mid
    const out = []
    const seen = new Set()
    const push = (r, isTop) => {
      const v = mapReply(r, upMid)
      if (!v || !v.rpid || seen.has(v.rpid)) return
      if (isTop) v.isTop = true
      seen.add(v.rpid)
      out.push(v)
    }
    if (page === 1 && Array.isArray(d.top_replies)) for (const r of d.top_replies) push(r, true)
    if (Array.isArray(d.replies)) for (const r of d.replies) push(r, false)
    return {
      ok: true,
      page,
      sort,
      total: Math.max(allCount, out.length),
      replies: out,
      disabled: false,
      end: isEnd,
    }
  }

  function commentsLegacy(id, opts) {
    const o = opts || {}
    const cfg = D.readConfig()
    const page = Math.max(1, parseInt(o.page || '1', 10) || 1)
    const sort = o.sort === 0 || o.sort === '0' ? 0 : (o.sort === 1 || o.sort === '1' ? 1 : cfg.commentsSort)
    const raw = String(id || '').trim()
    let oid = resolveCommentOid(raw)
    if (!oid) throw new Error('无法解析评论对象 ID')
    let j
    try {
      j = requestApi('/x/v2/reply', { type: 1, oid, sort, pn: page, ps: 20 }, { timeout: 4500 })
    } catch (e) {
      if (Number(e && e.biliCode) === 12002) {
        return { ok: true, page, sort, total: 0, replies: [], disabled: true, end: true }
      }
      throw e
    }
    const d = j.data || {}
    const upMid = d.upper && d.upper.mid
    const out = []
    const seen = new Set()
    const push = (r, isTop) => {
      const v = mapReply(r, upMid)
      if (!v || !v.rpid || seen.has(v.rpid)) return
      if (isTop) v.isTop = true
      seen.add(v.rpid)
      out.push(v)
    }
    if (Array.isArray(d.top_replies)) for (const r of d.top_replies) push(r, true)
    if (Array.isArray(d.replies)) for (const r of d.replies) push(r, false)
    const total = Number((d.page && (d.page.count || d.page.acount)) || out.length) || out.length
    return { ok: true, page, sort, total, replies: out, disabled: false, end: !out.length || page >= 50 }
  }

  function comments(id, opts) {
    return commentsMain(id, opts)
  }

  /** 二级回复（楼中楼）：展开某条主评论下的回复，支持 pn 翻页。 */
  function replies(id, opts) {
    const o = opts || {}
    const root = String(o.root || '').trim()
    if (!root) throw new Error('缺少主评论 rpid')
    const page = Math.max(1, parseInt(o.page || '1', 10) || 1)
    const oid = resolveCommentOid(id)
    if (!oid) throw new Error('无法解析评论对象 ID')
    const j = requestApi('/x/v2/reply/reply', {
      type: 1,
      oid,
      root,
      pn: page,
      ps: 20,
    }, { timeout: 4500 })
    const d = j.data || {}
    const list = (Array.isArray(d.replies) ? d.replies : []).map(mapReplyLite).filter(Boolean)
    const pg = d.page || {}
    const total = Number(pg.count || pg.acount || 0) || list.length
    const size = Number(pg.size || 20) || 20
    return {
      ok: true,
      page,
      total,
      replies: list,
      end: list.length < size || page * size >= total,
    }
  }

  // ---------------------------------------------------------------- 播放

  function parsePlayId(raw) {
    let s = String(raw == null ? '' : raw).trim()
    const cut = s.lastIndexOf('$')
    if (cut >= 0) s = s.slice(cut + 1)
    const parts = s.split(':')
    if (parts[0] === 'bili' && parts[1] === 'live' && parts.length >= 3) {
      return { kind: 'live', room: parts[2] }
    }
    if (parts[0] === 'bili' && parts[1] === 'ugc' && parts.length >= 5) {
      return { kind: 'ugc', bvid: parts[2], cid: parts[3], aid: parts[4] }
    }
    if (parts[0] === 'bili' && parts[1] === 'pgc' && parts.length >= 5) {
      return { kind: 'pgc', ep: parts[2], cid: parts[3], bvid: parts[4] || '' }
    }
    // 兼容直接传 BV / av 的历史记录
    if (/^BV[0-9A-Za-z]+$/.test(s) || /^av\d+$/i.test(s) || /^\d+$/.test(s)) {
      return { kind: 'ugc', bvid: '', cid: '', aid: '', rawId: s }
    }
    throw new Error('无法识别的 B 站播放参数：' + raw)
  }

  function cacheKey(kind, p, qn) {
    // 裸 BV/av 进来时 bvid 还没解析，用 rawId 做键，避免所有裸 BV 撞同一个缓存项
    return kind + '|' + (p.bvid || p.rawId || '') + '|' + (p.cid || '') + '|' + (p.ep || '') + '|' + qn
  }

  function rememberPlay(key, entry) {
    if (playCache.size >= PLAY_CACHE_MAX) {
      const now = Date.now()
      for (const [k, v] of playCache) if (now - v.at > PLAY_CACHE_TTL) playCache.delete(k)
      if (playCache.size >= PLAY_CACHE_MAX) {
        const first = playCache.keys().next().value
        if (first !== undefined) playCache.delete(first)
      }
    }
    playCache.set(key, entry)
  }

  function fetchDash(kind, p, qn) {
    const key = cacheKey(kind, p, qn)
    const hit = playCache.get(key)
    if (hit && Date.now() - hit.at < PLAY_CACHE_TTL) return hit
    let dash = null
    let duration = 0
    let durl = null
    if (kind === 'pgc') {
      const params = {
        ep_id: p.ep,
        qn,
        fnval: 4048,
        fnver: 0,
        fourk: 1,
        from_client: 'BROWSER',
        drm_tech_type: 2,
      }
      if (Number(p.cid) > 0) params.cid = p.cid
      if (p.bvid) params.bvid = p.bvid
      const j = requestApi('/pgc/player/web/v2/playurl', params, { wbi: true, timeout: 4500 })
      const res = j.result || j.data || {}
      if (Number(res.code) && Number(res.code) !== 0) {
        throw new BiliError(Number(res.code), mapBiliCode(res.code, res.message))
      }
      const vi = res.video_info || res
      dash = vi.dash || res.dash || null
      duration = Number((dash && dash.duration) || vi.timelength / 1000 || 0)
      const durls = vi.durls || res.durls
      if (!dash && Array.isArray(durls) && durls.length) durl = durls[0]
    } else {
      let bvid = p.bvid
      let aid = p.aid
      if (!bvid && !aid && p.rawId) {
        const rp = resolveUgcParams(p.rawId)
        bvid = rp.bvid || ''
        aid = rp.aid || ''
      }
      if (!p.cid && (bvid || aid)) {
        // 历史记录里只存了 BV 时先补 cid
        const dj = requestApi('/x/web-interface/view', bvid ? { bvid } : { aid }, { timeout: 4000 })
        const dd = dj.data || {}
        p.cid = String(dd.cid || '')
        if (dd.bvid) p.bvid = String(dd.bvid)
        if (dd.aid) p.aid = String(dd.aid)
        if (p.bvid && p.aid) aidCache.set(String(dd.bvid), String(dd.aid))
      }
      const params = {
        bvid: p.bvid || undefined,
        avid: p.aid || undefined,
        cid: p.cid,
        qn,
        fnval: 4048,
        fnver: 0,
        fourk: 1,
      }
      const j = requestApi('/x/player/wbi/playurl', params, { wbi: true, timeout: 4500 })
      const d = j.data || {}
      dash = d.dash || null
      duration = Number((dash && dash.duration) || (d.timelength && d.timelength / 1000) || 0)
      if (!dash && Array.isArray(d.durl) && d.durl.length) durl = d.durl[0]
      p.quality = Number(d.quality) || 0
    }
    const entry = { at: Date.now(), kind, p: Object.assign({}, p), qn, dash, duration, durl, quality: p.quality || 0 }
    if (dash) rememberPlay(key, entry)
    return entry
  }

  function findDash(kind, p, qn) {
    const exact = playCache.get(cacheKey(kind, p, qn))
    if (exact && Date.now() - exact.at < PLAY_CACHE_TTL) return exact
    // 同视频其它档位的缓存（play 时请求 80，用户切 32 不该再打一次上游）
    let best = null
    for (const v of playCache.values()) {
      if (Date.now() - v.at >= PLAY_CACHE_TTL) continue
      if (v.kind !== kind) continue
      if ((v.p.bvid || v.p.rawId || '') !== (p.bvid || p.rawId || '') || (v.p.cid || '') !== (p.cid || '') || (v.p.ep || '') !== (p.ep || '')) continue
      if (!v.dash) continue
      if (!best || v.qn >= best.qn) best = v
    }
    if (best) return best
    return fetchDash(kind, p, qn)
  }

  function mpdPath(kind, p, qn) {
    const q = new URLSearchParams()
    q.set('type', 'mpd')
    q.set('kind', kind)
    q.set('qn', String(qn))
    q.set('t', String(Date.now()))
    if (kind === 'pgc') {
      if (p.ep) q.set('ep', String(p.ep))
      if (p.cid && Number(p.cid) > 0) q.set('cid', String(p.cid))
      if (p.bvid) q.set('bvid', String(p.bvid))
    } else {
      if (p.bvid) q.set('bvid', String(p.bvid))
      if (p.cid) q.set('cid', String(p.cid))
      if (p.aid) q.set('aid', String(p.aid))
    }
    return '/api/bili/mpd?' + q.toString()
  }

  function danmakuPath(p, duration) {
    const q = new URLSearchParams()
    if (p.cid) q.set('cid', String(p.cid))
    if (p.bvid) q.set('bvid', String(p.bvid))
    if (p.aid) q.set('aid', String(p.aid))
    if (Number(duration) > 0) q.set('duration', String(Math.round(Number(duration))))
    return '/api/bili/danmaku?' + q.toString()
  }

  function play(rawId) {
    const p = parsePlayId(rawId)
    if (p.kind === 'live') return livePlay(p.room)
    const cfg = D.readConfig()
    const preferQn = cfg.quality === 'auto' ? 80 : (parseInt(cfg.quality, 10) || 80)
    // 播放页画质选择器需要完整清晰度阶梯，但默认档仍尊重账号配置（preferQn）。
    const entry = fetchDash(p.kind, p, 127)
    // 裸 BV/av 进入时 fetchDash 会把 bvid/cid/aid 补到 entry.p 上；后续 MPD/弹幕地址必须用补好的参数
    const ep = entry.p || p
    const playInfo = fetchPlayerInfo(p.kind, ep)
    const subs = playInfo.subs
    const pbpEnergy = fetchPbpEnergy(ep)
    // 官方片头片尾：PGC 走 season episodes[].skip（更全），再补 player view_points type=3
    let skips = (playInfo.skips || []).map((s) => Object.assign({}, s))
    if ((ep.kind || p.kind) === 'pgc' && ep.ep) {
      for (const s of fetchPgcSkips(ep.ep)) {
        if (!skips.some((x) => x.type === s.type && x.start === s.start && x.end === s.end)) {
          skips.push(s)
        }
      }
    }
    const skipField = skips.length ? { skips } : {}
    // PGC 多季关系：只给源官方返回的季列表；失败静默跳过，不影响播放
    const seriesField = (ep.kind || p.kind) === 'pgc' && ep.ep && pgcSeries(ep.ep)
      ? { series: pgcSeries(ep.ep) }
      : {}
    if (entry.dash) {
      const vids = []
      const seen = new Set()
      const qnCodecs = new Map()
      for (const v of (entry.dash.video || [])) {
        const id = Number(v && v.id) || 0
        if (!id) continue
        const tag = dashVideoCodecTag(v)
        if (tag && (v.baseUrl || v.base_url)) {
          if (!qnCodecs.has(id)) qnCodecs.set(id, new Set())
          qnCodecs.get(id).add(tag)
        }
        if (!seen.has(id)) {
          seen.add(id)
          vids.push(id)
        }
      }
      if (!vids.length) {
        for (const v of (entry.dash.video || [])) {
          const id = Number(v && v.id) || 0
          if (id && !seen.has(id)) { seen.add(id); vids.push(id) }
        }
      }
      vids.sort((a, b) => b - a)
      const qualities = vids.map((id) => ({
        name: QUALITY_NAMES[id] || (String(id) + 'P'),
        url: mpdPath(p.kind, ep, id),
        codecs: Array.from(qnCodecs.get(id) || []),
      }))
      const eligible = vids.filter((id) => id <= preferQn)
      const chosenQn = eligible.length ? eligible[0] : (vids[0] || preferQn)
      const chosen = qualities[vids.indexOf(chosenQn)]
      const chosenUrl = chosen ? chosen.url : mpdPath(p.kind, ep, chosenQn)
      /*
       * 源方向（2026-12-28）：playurl 的 dash.video[] 本来就带 width/height，
       * 之前只用于拼 MPD、没透传。移动端播放页据此判断竖屏源，避免竖屏
       * 投稿被默认自动横屏；没有尺寸时调用方按默认横屏兜底。
       */
      const sized = (entry.dash.video || []).filter((v) =>
        v && (v.baseUrl || v.base_url) && Number(v.width) > 0 && Number(v.height) > 0)
      const dim = sized.find((v) => Number(v.id) === chosenQn) || sized[0] || null
      const dimFields = dim ? { width: Number(dim.width), height: Number(dim.height) } : {}
      return Object.assign({
        parse: 0,
        url: chosenUrl,
        format: 'application/dash+xml',
        header: {},
        codec: String(cfg.codec || 'auto'),
        qualities,
        danmaku: danmakuPath(ep, entry.duration),
        ...dimFields,
        ...(p.kind === 'ugc' ? { bvid: ep.bvid || '', cid: ep.cid || '', aid: ep.aid || '' } : {}),
      }, subs.length ? { subs } : {}, playInfo.highlights.length ? { highlights: playInfo.highlights } : {}, pbpEnergy ? { energy: pbpEnergy } : {}, skipField, seriesField)
    }
    if (entry.durl && (entry.durl.url || entry.durl.backup_url)) {
      const target = entry.durl.url || (Array.isArray(entry.durl.backup_url) ? entry.durl.backup_url[0] : '')
      const url = '/api/proxy/stream?url=' + encodeURIComponent(target)
        + '&referer=' + encodeURIComponent(REFERER)
        + '&ua=' + encodeURIComponent(host.UA)
      return Object.assign({
        parse: 0,
        url,
        header: {},
        codec: String(cfg.codec || 'auto'),
        qualities: [{ name: '默认画质', url }],
        danmaku: danmakuPath(ep, entry.duration),
        ...(p.kind === 'ugc' ? { bvid: ep.bvid || '', cid: ep.cid || '', aid: ep.aid || '' } : {}),
      }, subs.length ? { subs } : {}, playInfo.highlights.length ? { highlights: playInfo.highlights } : {}, pbpEnergy ? { energy: pbpEnergy } : {}, skipField, seriesField)
    }
    throw new Error('B 站 playurl 没有返回可播放流（可能是大会员/地区/风控限制）')
  }

  // ---------------------------------------------------------------- 播放增强（字幕 / 高能看点 / 直播）

  /**
   * 一次 /x/player/wbi/v2 同时取字幕与官方「高能看点」（view_points type=1）。
   * 高能看点只用于 B 站播放页进度条，避免再为进度条单独打一次接口。
   */
  function fetchPlayerInfo(kind, p) {
    if (!p || !p.cid) return { subs: [], highlights: [], skips: [] }
    const key = [kind, p.bvid || '', p.cid || '', p.ep || '', p.aid || ''].join('|')
    const hit = playerInfoCache.get(key)
    if (hit && Date.now() - hit.at < 5 * 60 * 1000) {
      return {
        subs: hit.subs.slice(),
        highlights: hit.highlights.map((x) => Object.assign({}, x)),
        skips: (hit.skips || []).map((x) => Object.assign({}, x)),
      }
    }
    const params = { cid: p.cid }
    if (p.bvid) params.bvid = p.bvid
    if (p.aid) params.aid = p.aid
    if (kind === 'pgc' && p.ep) params.ep_id = p.ep
    let list = []
    let highlights = []
    let skips = []
    try {
      const j = requestApi('/x/player/wbi/v2', params, { wbi: true, timeout: 2800 })
      const data = j.data || {}
      const subs = (data.subtitle && data.subtitle.subtitles) || []
      for (const s of subs) {
        let u = String((s && s.subtitle_url) || '').trim()
        if (!u) continue
        if (u.startsWith('//')) u = 'https:' + u
        if (!/^https?:\/\//i.test(u)) continue
        list.push({
          url: '/api/bili/subtitle?url=' + encodeURIComponent(u),
          name: s.lan_doc || s.lan || '字幕',
          lang: s.lan || '',
          format: 'vtt',
        })
      }
      const vp = Array.isArray(data.view_points) ? data.view_points : []
      const seenHl = new Set()
      for (const x of vp) {
        if (!x || Number(x.type) !== 1) continue
        const from = Number(x.from)
        const to = Number(x.to)
        if (!Number.isFinite(from) || !Number.isFinite(to) || to <= from) continue
        const a = Math.max(0, from)
        const b = Math.max(0, to)
        if (b <= a) continue
        const sig = a + '-' + b + '-' + String(x.content || '')
        if (seenHl.has(sig)) continue
        seenHl.add(sig)
        highlights.push({ from: a, to: b, content: String(x.content || '') })
      }
      highlights.sort((a, b) => a.from - b.from)
      highlights = highlights.slice(0, 60)
      // view_points type=3：官方片头片尾（from/to 秒）；字幕/高能同一接口顺带拿
      const rawP3 = []
      for (const x of vp) {
        if (!x || Number(x.type) !== 3) continue
        const from = Number(x.from)
        const to = Number(x.to)
        if (!Number.isFinite(from) || !Number.isFinite(to) || to <= from) continue
        const a = Math.max(0, from)
        const b = Math.max(0, to)
        if (b <= a) continue
        rawP3.push({ from: a, to: b, content: String(x.content || '') })
      }
      rawP3.sort((a, b) => a.from - b.from)
      const seenSkip = new Set()
      for (let i = 0; i < rawP3.length; i++) {
        const x = rawP3[i]
        const text = x.content
        let type = ''
        if (/片尾|结尾|尾曲|ending|outro|\bed\b/i.test(text)) type = 'ending'
        else if (/片头|开头|片头曲|opening|intro|\bop\b/i.test(text)) type = 'opening'
        else type = i === 0 || rawP3.length === 1 ? 'opening' : 'ending'
        if (type === 'ending' && x.from <= 0) continue
        const sig = type + ':' + x.from + ':' + x.to
        if (seenSkip.has(sig)) continue
        seenSkip.add(sig)
        skips.push({ type, start: Math.round(x.from * 1000), end: Math.round(x.to * 1000) })
      }
      skips = skips.slice(0, 4)
    } catch (_) {
      list = []
      highlights = []
      skips = []
    }
    playerInfoCache.set(key, {
      at: Date.now(),
      subs: list.slice(),
      highlights: highlights.map((x) => Object.assign({}, x)),
      skips: skips.map((x) => Object.assign({}, x)),
    })
    if (playerInfoCache.size > 48) playerInfoCache.delete(playerInfoCache.keys().next().value)
    return { subs: list.slice(), highlights, skips }
  }

  function fetchSubtitles(kind, p) {
    return fetchPlayerInfo(kind, p).subs
  }

  /**
   * 官方高能进度条曲线：bvc.bilivideo.com/pbp/data?aid&cid&bvid&r=loader。
   * 返回 events.default（每 step_sec 秒一个弹幕趋势采样点）。最多保留 600 点
   * （按块取 max，保住峰值），前端再按片长降到 150 桶；失败静默返回 null，
   * 不阻塞播放。
   */
  function fetchPbpEnergy(p) {
    if (!p || !p.cid) return null
    const key = [p.bvid || '', p.cid || '', p.aid || '', p.ep || ''].join('|')
    const hit = pbpCache.get(key)
    if (hit && Date.now() - hit.at < 5 * 60 * 1000) {
      return hit.value ? { stepSec: hit.value.stepSec, values: hit.value.values.slice() } : null
    }
    let value = null
    try {
      const params = { cid: p.cid }
      if (p.aid) params.aid = p.aid
      if (p.bvid) params.bvid = p.bvid
      params.r = 'loader'
      const url = PBP_BASE + '/pbp/data?' + queryString(params, false)
      const r = D.request(url, { timeout: 2000, referer: REFERER, method: 'GET' })
      if (r && r.json) {
        const j = r.json
        const mod = Array.isArray(j.modules)
          ? j.modules.find((m) => m && m.name === 'pbp')
          : null
        const d = (mod && mod.params && mod.params.data) || j
        const events = (d && d.events) || (j && j.events) || {}
        const raw = events.default
        const stepSec = Number(d && d.step_sec) || Number(j && j.step_sec) || 1
        if (Array.isArray(raw) && raw.length) {
          let values = raw.map((v) => {
            const n = Number(v)
            return Number.isFinite(n) && n > 0 ? n : 0
          })
          let step = Math.max(1, Number(stepSec) || 1)
          if (values.length > 600) {
            const chunk = Math.ceil(values.length / 600)
            const out = []
            for (let i = 0; i < values.length; i += chunk) {
              let mx = 0
              for (let k = i; k < Math.min(values.length, i + chunk); k++) {
                if (values[k] > mx) mx = values[k]
              }
              out.push(mx)
            }
            values = out
            step *= chunk
          }
          value = { stepSec: step, values }
        }
      }
    } catch (_) {
      value = null
    }
    pbpCache.set(key, { at: Date.now(), value: value ? { stepSec: value.stepSec, values: value.values.slice() } : null })
    if (pbpCache.size > 48) pbpCache.delete(pbpCache.keys().next().value)
    return value ? { stepSec: value.stepSec, values: value.values.slice() } : null
  }

  function hostAllowed(raw, suffixes) {
    try {
      const u = new URL(raw)
      if (u.protocol !== 'https:' && u.protocol !== 'http:') return false
      const h = u.hostname.toLowerCase()
      return suffixes.some((s) => h === s || h.endsWith('.' + s))
    } catch (_) {
      return false
    }
  }

  function buildLivePlayUrl(c, hostUrl) {
    if (!c) return ''
    const base = String(c.base_url || '')
    if (/^https?:\/\//i.test(base)) return base
    const infos = Array.isArray(c.url_info) ? c.url_info : []
    const info = infos[0] || {}
    const h = String(info.host || hostUrl || '').replace(/\/$/, '')
    if (!h) return ''
    let s = h + (base.startsWith('/') ? base : '/' + base)
    if (info.extra) {
      if (s.includes('?')) {
        if (!/[?&]$/.test(s)) s += '&'
      } else {
        s += '?'
      }
      s += info.extra
    }
    return s
  }

  function livePlay(roomid) {
    const room = String(roomid || '').trim()
    if (!/^\d+$/.test(room)) throw new Error('缺少有效的直播间号')
    const j = requestLive('/xlive/web-room/v2/index/getRoomPlayInfo', {
      room_id: room,
      protocol: '0,1',
      format: '0,1,2',
      codec: '0,1',
      qn: 10000,
      platform: 'web',
      ptype: 8,
      dolby: 5,
      panorama: 1,
    }, { timeout: 5000, referer: LIVE_REFERER + '/' + room })
    const d = j.data || {}
    if (Number(d.live_status) !== 1) throw new Error('该直播间未开播或直播已结束')
    const streams = (d.playurl_info && d.playurl_info.playurl && d.playurl_info.playurl.stream) || []
    const order = [
      ['http_hls', 'ts', 'avc'],
      ['http_hls', 'fmp4', 'avc'],
      ['http_hls', 'ts', 'hevc'],
      ['http_stream', 'flv', 'avc'],
    ]
    let picked = null
    let pickedUrl = ''
    for (const [proto, fmt, codec] of order) {
      const st = streams.find((s) => s && s.protocol_name === proto)
      const fm = st && (st.format || []).find((f) => f && f.format_name === fmt)
      const cd = fm && ((fm.codec || []).find((c) => c && c.codec_name === codec) || (fm.codec || [])[0])
      const u = cd && buildLivePlayUrl(cd)
      if (u) { picked = { proto, fmt, codec: cd.codec_name || codec }; pickedUrl = u; break }
    }
    if (!pickedUrl) throw new Error('B 站直播接口没有返回可播放流（可能需要登录或直播受限）')
    const isHls = picked.proto === 'http_hls' || /\.m3u8(\?|$)/i.test(pickedUrl)
    const url = isHls
      ? '/api/bili/live?url=' + encodeURIComponent(pickedUrl)
      : '/api/proxy/stream?url=' + encodeURIComponent(pickedUrl)
        + '&referer=' + encodeURIComponent(LIVE_REFERER + '/' + room)
        + '&ua=' + encodeURIComponent(host.UA)
    return {
      parse: 0,
      url,
      format: isHls ? 'application/x-mpegURL' : 'video/x-flv',
      header: {},
      qualities: [{ name: isHls ? '直播（HLS）' : '直播（FLV）', url }],
    }
  }

  function wrapLiveUri(uri, playlistUrl) {
    let abs = ''
    try {
      abs = new URL(uri, playlistUrl).toString()
    } catch (_) {
      return uri
    }
    let path = ''
    try { path = new URL(abs).pathname.toLowerCase() } catch (_) { /* ignore */ }
    if (path.endsWith('.m3u8')) return '/api/bili/live?url=' + encodeURIComponent(abs)
    return '/api/proxy/stream?url=' + encodeURIComponent(abs)
      + '&referer=' + encodeURIComponent(LIVE_REFERER + '/')
      + '&ua=' + encodeURIComponent(host.UA)
  }

  function livePlaylist(query) {
    const q = parseQueryLike(query)
    let raw = String(q.url || '').trim()
    try { raw = decodeURIComponent(raw) } catch (_) { /* already decoded */ }
    if (!hostAllowed(raw, ['bilivideo.com', 'bilivideo.cn', 'bilibili.com', 'hdslb.com', 'akamaized.net'])) {
      throw new Error('直播播放地址不在允许的 B 站 CDN 域名内')
    }
    const r = D.request(raw, {
      timeout: 12000,
      referer: LIVE_REFERER + '/',
      method: 'GET',
    })
    const text = String(r.text || '')
    if (!text || text.indexOf('#EXTM3U') < 0) throw new Error('直播 HLS 清单获取失败（HTTP ' + r.status + '）')
    const out = text.split(/\r?\n/).map((line) => {
      const t = String(line || '').trim()
      if (!t) return ''
      if (t.startsWith('#')) {
        return t.replace(/URI="([^"]+)"/g, (m, uri) => 'URI="' + wrapLiveUri(uri, raw) + '"')
      }
      return wrapLiveUri(t, raw)
    })
    return out.join('\n')
  }

  function vttTime(sec) {
    const ms = Math.max(0, Math.round((Number(sec) || 0) * 1000))
    const h = Math.floor(ms / 3600000)
    const m = Math.floor((ms % 3600000) / 60000)
    const s = Math.floor((ms % 60000) / 1000)
    const r = ms % 1000
    return String(h).padStart(2, '0') + ':' + String(m).padStart(2, '0') + ':' + String(s).padStart(2, '0') + '.' + String(r).padStart(3, '0')
  }

  function subtitleVtt(query) {
    const q = parseQueryLike(query)
    let raw = String(q.url || '').trim()
    try { raw = decodeURIComponent(raw) } catch (_) { /* already decoded */ }
    if (raw.startsWith('//')) raw = 'https:' + raw
    if (!hostAllowed(raw, ['hdslb.com', 'bilibili.com', 'bilivideo.com'])) {
      throw new Error('字幕地址不在允许的 B 站域名内')
    }
    const hit = subtitleCache.get(raw)
    if (hit && Date.now() - hit.at < SUBTITLE_CACHE_TTL) return hit.vtt
    const r = D.request(raw, { timeout: 4500, referer: REFERER, method: 'GET' })
    let j = r.json
    if (!j && r.text) {
      try { j = JSON.parse(String(r.text)) } catch (_) { j = null }
    }
    const body = j && Array.isArray(j.body) ? j.body : []
    const lines = ['WEBVTT', '']
    let n = 0
    for (const cue of body) {
      const from = Number(cue && cue.from)
      const to = Number(cue && cue.to)
      if (!Number.isFinite(from) || !Number.isFinite(to) || to <= from) continue
      let text = decodeEntities(String((cue && cue.content) || '').replace(/<[^>]*>/g, ' '))
        .replace(/\s+/g, ' ')
        .trim()
      if (!text) continue
      n++
      lines.push(String(n))
      lines.push(vttTime(from) + ' --> ' + vttTime(to))
      lines.push(text)
      lines.push('')
    }
    const vtt = lines.join('\n')
    subtitleCache.set(raw, { at: Date.now(), vtt })
    if (subtitleCache.size > SUBTITLE_CACHE_MAX) subtitleCache.delete(subtitleCache.keys().next().value)
    return vtt
  }

  function parseQueryLike(q) {
    if (!q) return {}
    // URLSearchParams 的自身可枚举键为空（Object.keys 得到 []），必须走 entries()
    if (typeof q.entries === 'function') {
      const out = {}
      for (const [k, v] of q.entries()) out[k] = v
      return out
    }
    if (typeof q === 'string') {
      const out = {}
      const s = q.startsWith('?') ? q.slice(1) : q
      for (const kv of s.split('&')) {
        if (!kv) continue
        const i = kv.indexOf('=')
        const k = i < 0 ? kv : kv.slice(0, i)
        const v = i < 0 ? '' : kv.slice(i + 1)
        try { out[decodeURIComponent(k)] = decodeURIComponent(v.replace(/\+/g, ' ')) } catch (_) { out[k] = v }
      }
      return out
    }
    const out = {}
    for (const k of Object.keys(q)) out[k] = q[k]
    return out
  }

  function buildMpd(query) {
    const q = parseQueryLike(query)
    const kind = q.kind === 'pgc' ? 'pgc' : 'ugc'
    const p = kind === 'pgc'
      ? { ep: String(q.ep || ''), cid: String(q.cid || ''), bvid: String(q.bvid || '') }
      : { bvid: String(q.bvid || ''), cid: String(q.cid || ''), aid: String(q.aid || '') }
    const qn = parseInt(String(q.qn || '0'), 10) || 0
    const entry = findDash(kind, p, qn)
    if (!entry.dash) throw new Error('B 站 MPD：没有可用的 DASH 数据')
    const cfg = D.readConfig()
    const codec = String(q.codec || cfg.codec || 'auto')
    // 每个画质 URL 只输出该档位本身（而非 ≤qn 的整条阶梯）：WebView/dash.js 做 ABR
    // 自动切档时解码器重建在电视/模拟器上容易出现短暂绿屏/卡顿；手动选档已由 B 菜单提供。
    if (qn > 0 && Array.isArray(entry.dash.video)) {
      const exact = entry.dash.video.filter((v) => v && Number(v.id) === qn && (v.baseUrl || v.base_url))
      if (exact.length) {
        const single = Object.assign({}, entry.dash, { video: entry.dash.video.filter((v) => v && Number(v.id) === qn) })
        return buildMpdXml(single, entry.duration, qn, codec)
      }
    }
    return buildMpdXml(entry.dash, entry.duration, qn, codec)
  }

  /**
   * 新版弹幕：/x/v2/dm/web/seg.so 按 6 分钟分段返回 protobuf。
   * 分段索引从 1 开始；已知片长时按片长收敛，未知片长最多探 12 段（避免长片漫无边界）。
   */
  function fetchDanmakuSegments(cid, aid, duration) {
    const segCount = duration > 0
      ? Math.min(60, Math.max(1, Math.ceil(duration / 360)))
      : 12
    const out = []
    for (let seg = 1; seg <= segCount; seg++) {
      const params = { type: 1, oid: cid, segment_index: seg }
      if (aid) params.pid = aid
      const r = D.request(API + '/x/v2/dm/web/seg.so?' + queryString(params, false), {
        timeout: 4500,
        referer: REFERER,
      })
      if (!r || r.status < 200 || r.status >= 400) {
        if (seg === 1) throw new Error('B 站弹幕分段接口 HTTP ' + ((r && r.status) || 0))
        break
      }
      const buf = r.buffer
      if (!buf || !buf.length) {
        if (seg === 1) return []
        break
      }
      let elems = []
      try {
        elems = danmakuProto.decodeSegReply(buf)
      } catch (e) {
        if (seg === 1) throw e
        break
      }
      if (!elems.length) {
        if (seg === 1) return []
        break
      }
      for (const el of elems) out.push(el)
      if (duration > 0 && seg >= segCount) break
    }
    return out
  }

  function mergeDanmakuElems(list) {
    const seen = new Set()
    const out = []
    for (const e of list) {
      if (!e || !e.content) continue
      const id = String(e.idStr || e.id || '')
      const key = id || (e.progress + '|' + e.mode + '|' + e.content)
      if (seen.has(key)) continue
      seen.add(key)
      out.push(e)
    }
    return out
  }

  /**
   * 返回 { xml, format, count }：protobuf seg.so 优先，失败/空包回退旧 XML 接口。
   */
  function danmakuResult(query) {
    const q = parseQueryLike(query)
    const cid = String(q.cid || '').replace(/[^\d]/g, '')
    if (!cid) throw new Error('弹幕参数缺少 cid')
    const aid = String(q.aid || '').replace(/[^\d]/g, '')
    const duration = Number(q.duration) || 0
    const cacheKey = cid + '|' + aid + '|' + (duration > 0 ? Math.round(duration) : '')
    const hit = danmakuCache.get(cacheKey)
    if (hit && Date.now() - hit.at < DANMAKU_CACHE_TTL) {
      return { xml: hit.xml, format: hit.format, count: hit.count }
    }
    let xml = ''
    let format = 'xml'
    let count = 0
    try {
      const elems = mergeDanmakuElems(fetchDanmakuSegments(cid, aid, duration))
      if (elems.length) {
        xml = danmakuProto.toDanmakuXml(elems)
        format = 'protobuf'
        count = elems.length
      }
    } catch (_) { /* fallback to XML below */ }
    if (!xml) {
      try {
        const r = D.request(API + '/x/v1/dm/list.so?oid=' + cid, {
          timeout: 4500,
          referer: REFERER,
        })
        const text = String(r.text || '').trim()
        if (text && text.indexOf('<i') >= 0 && text.indexOf('</i>') >= 0) {
          xml = text
          format = 'xml'
          const m = text.match(/<d\b/g)
          count = m ? m.length : 0
        }
      } catch (_) { /* empty below */ }
    }
    if (!xml) {
      xml = danmakuProto.EMPTY_DANMAKU_XML
      format = 'xml'
      count = 0
    }
    if (danmakuCache.size >= DANMAKU_CACHE_MAX) {
      danmakuCache.delete(danmakuCache.keys().next().value)
    }
    danmakuCache.set(cacheKey, { at: Date.now(), xml, format, count })
    return { xml, format, count }
  }

  function danmaku(query) {
    return danmakuResult(query).xml
  }

  // ---------------------------------------------------------------- B 站官方 AI 总结（站点专属，不接通用 AI 面板）

  function resolveAiTarget(input) {
    const b = input || {}
    const raw = String(b.id || b.raw || '').trim()
    let bvid = String(b.bvid || '').trim()
    let aid = String(b.aid || '').trim()
    let cid = String(b.cid || '').trim()
    let ep = String(b.ep || '').trim()
    let upMid = String(b.up_mid || b.upMid || '').trim()

    let m = /^bili:ugc:(BV[^:]+):(\d+):(\d+)/i.exec(raw)
    if (m) {
      bvid = bvid || m[1]
      cid = cid || m[2]
      aid = aid || m[3]
    }
    m = /^bili:pgc:(?:ep)?(\d+):(\d+):([^:]*)/i.exec(raw)
    if (m) {
      ep = ep || m[1]
      cid = cid || m[2]
      bvid = bvid || m[3]
    }
    if (raw && !bvid && !aid && !ep) {
      const bv = /(BV[0-9A-Za-z]+)/i.exec(raw)
      if (bv) bvid = bv[1]
      else {
        const av = /^av(\d+)$/i.exec(raw) || /^(\d+)$/.exec(raw)
        if (av) aid = av[1]
      }
    }
    if (/^ss\d+$/i.test(raw) && !ep) {
      try {
        const j = requestApi('/pgc/view/web/season', { season_id: raw.slice(2) }, { timeout: 4500 })
        const x = j.result || j.data || {}
        const eps = Array.isArray(x.episodes) ? x.episodes : []
        const first = eps.find((e) => e && (e.aid || e.cid))
        if (first) {
          ep = String(first.id || first.ep_id || '')
          aid = aid || String(first.aid || '')
          cid = cid || String(first.cid || '')
          bvid = bvid || String(first.bvid || '')
        }
        if (!upMid) upMid = String((x.up_info && x.up_info.mid) || x.up_mid || '')
      } catch (_) { /* fallback below */ }
    }
    if (ep && (!cid || !bvid || !aid || !upMid)) {
      try {
        const j = requestApi('/pgc/view/web/season', { ep_id: ep }, { timeout: 4500 })
        const x = j.result || j.data || {}
        const eps = Array.isArray(x.episodes) ? x.episodes : []
        const hit = eps.find((e) => e && (String(e.id || e.ep_id || '') === String(ep) || String(e.ep_id || '') === String(ep))) || eps[0]
        if (hit) {
          aid = aid || String(hit.aid || '')
          cid = cid || String(hit.cid || '')
          bvid = bvid || String(hit.bvid || '')
        }
        if (!upMid) upMid = String((x.up_info && x.up_info.mid) || x.up_mid || '')
      } catch (_) { /* fallback below */ }
    }
    if ((bvid || aid) && (!cid || !upMid)) {
      try {
        const j = requestApi('/x/web-interface/view', bvid ? { bvid } : { aid }, { timeout: 4500 })
        const d = j.data || {}
        if (!cid && d.cid) cid = String(d.cid)
        if (!bvid && d.bvid) bvid = String(d.bvid)
        if (!aid && d.aid) aid = String(d.aid)
        if (!upMid && d.owner && d.owner.mid) upMid = String(d.owner.mid)
      } catch (e) {
        if (!cid) throw e
      }
    }
    if (!cid) throw new Error('无法解析视频 CID，暂不能获取 B 站官方 AI 总结')
    if (!bvid && !aid) throw new Error('无法解析视频 BV/aid，暂不能获取 B 站官方 AI 总结')
    return { bvid, aid, cid, ep, upMid }
  }

  function normalizeAiSummary(data) {
    const d = data && typeof data === 'object' ? data : {}
    const mr = d.model_result && typeof d.model_result === 'object' ? d.model_result : {}
    const summary = cleanText(String(mr.summary || '').trim())
    const rawOutline = Array.isArray(mr.outline) ? mr.outline : []
    const outline = []
    for (let i = 0; i < rawOutline.length; i++) {
      const o = rawOutline[i]
      if (!o || typeof o !== 'object') continue
      const points = []
      const rawPoints = Array.isArray(o.part_outline) ? o.part_outline : []
      for (const p of rawPoints) {
        if (!p || typeof p !== 'object') continue
        const content = cleanText(String(p.content || '').trim())
        if (!content) continue
        points.push({ timestamp: Math.max(0, Number(p.timestamp) || 0), content })
      }
      const title = cleanText(String(o.title || '').trim()) || ('第 ' + (outline.length + 1) + ' 段')
      if (!title && !points.length) continue
      outline.push({ title, timestamp: Math.max(0, Number(o.timestamp) || 0), points })
    }
    let subtitleCount = 0
    const subs = Array.isArray(mr.subtitle) ? mr.subtitle : []
    for (const s of subs) {
      if (s && Array.isArray(s.part_subtitle)) subtitleCount += s.part_subtitle.length
    }
    const rawCode = Number(d.code)
    const code = Number.isFinite(rawCode) ? rawCode : (summary || outline.length ? 0 : -1)
    const hasSummary = code === 0 && !!(summary || outline.length)
    let msg = ''
    if (!hasSummary) {
      if (code === 1) msg = 'B 站尚未生成 AI 总结（未识别到语音，或仍在生成队列中）'
      else msg = 'B 站暂不支持这个视频的 AI 总结（可能是敏感内容或未开放）'
    }
    return {
      ok: true,
      hasSummary,
      code,
      msg,
      summary,
      outline,
      resultType: Number(mr.result_type) || 0,
      subtitleCount,
      stid: String(d.stid || ''),
      likeNum: Number(d.like_num) || 0,
      dislikeNum: Number(d.dislike_num) || 0,
    }
  }

  function aiSummary(input) {
    if (!hasLoginCookie()) {
      throw new BiliError(-101, '请先登录 B 站账号后再使用 B 站官方 AI 总结')
    }
    const target = resolveAiTarget(input)
    const key = [target.bvid, target.aid, target.cid, target.ep].join('|')
    const hit = aiSummaryCache.get(key)
    if (hit && Date.now() - hit.at < (hit.value.hasSummary ? AI_SUMMARY_CACHE_TTL : 60 * 1000)) {
      return Object.assign({}, hit.value, { target })
    }
    const params = { cid: target.cid }
    if (target.bvid) params.bvid = target.bvid
    else if (target.aid) params.aid = target.aid
    if (target.upMid) params.up_mid = target.upMid
    const j = requestApi('/x/web-interface/view/conclusion/get', params, {
      wbi: true,
      timeout: 6000,
      referer: target.bvid ? (REFERER + '/video/' + target.bvid) : REFERER,
    })
    const value = normalizeAiSummary(j.data || {})
    if (aiSummaryCache.size >= 24) aiSummaryCache.delete(aiSummaryCache.keys().next().value)
    aiSummaryCache.set(key, { at: Date.now(), value })
    return Object.assign({}, value, { target })
  }

  // ---------------------------------------------------------------- 直播弹幕认证信息（WSS 由 bili-live-danmaku.js 连接）

  function liveDanmuInfo(roomid) {
    const room = String(roomid || '').trim()
    if (!/^\d+$/.test(room)) throw new Error('缺少有效的直播间号')
    const hit = liveDanmuInfoCache.get(room)
    if (hit && Date.now() - hit.at < 5 * 60 * 1000) {
      return Object.assign({}, hit.value, { hosts: hit.value.hosts.map((h) => Object.assign({}, h)) })
    }
    let cookie = ''
    try {
      if (hasLoginCookie()) {
        ensureBuvidCookie()
        cookie = String(D.readCookie() || '')
      } else {
        if (!guestBuvidCookie) {
          const rnd = nodeCrypto.randomBytes(16).toString('hex').toUpperCase()
          guestBuvidCookie = 'buvid3=' + rnd + 'infoc; b_nut=' + Math.floor(Date.now() / 1000)
        }
        cookie = guestBuvidCookie
      }
    } catch (_) { /* 游客也允许试一次 */ }
    let realRoom = room
    let uid = ''
    try { uid = myMid() || '' } catch (_) { uid = '' }
    try {
      const info = requestLive('/room/v1/Room/get_info', { room_id: room }, {
        timeout: 4000,
        referer: LIVE_REFERER + '/' + room,
        cookie,
      })
      const d = info.data || {}
      if (d.room_id) realRoom = String(d.room_id)
      if (!uid && d.uid) uid = String(d.uid)
    } catch (_) { /* 短号兜底用传入房间号 */ }
    const j = requestLive('/xlive/web-room/v1/index/getDanmuInfo', { id: realRoom, type: 0 }, {
      wbi: true,
      timeout: 5000,
      referer: LIVE_REFERER + '/' + realRoom,
      cookie,
    })
    const d = j.data || {}
    const token = String(d.token || '')
    if (!token) throw new Error('B 站直播弹幕认证没有返回 token')
    const hosts = (Array.isArray(d.host_list) ? d.host_list : [])
      .filter((h) => h && h.host)
      .map((h) => ({
        host: String(h.host),
        port: Number(h.wss_port) || 443,
        wsPort: Number(h.ws_port) || 2244,
      }))
    if (!hosts.length) hosts.push({ host: 'broadcastlv.chat.bilibili.com', port: 443, wsPort: 2244 })
    const value = { ok: true, roomid: realRoom, uid: uid || '0', token, hosts }
    if (liveDanmuInfoCache.size >= 16) liveDanmuInfoCache.delete(liveDanmuInfoCache.keys().next().value)
    liveDanmuInfoCache.set(room, { at: Date.now(), value })
    return Object.assign({}, value, { hosts: hosts.map((h) => Object.assign({}, h)) })
  }

  // ---------------------------------------------------------------- 消息中心（回复 / @ / 点赞 / 私信）

  function msgUser(raw) {
    const u = raw && typeof raw === 'object' ? raw : {}
    return {
      mid: String(u.mid || u.uid || ''),
      uname: cleanText(String(u.nickname || u.uname || u.name || '').trim()),
      avatar: normalizePic(String(u.avatar || u.face || u.pic_url || '')),
    }
  }

  function textFromMessageContent(raw) {
    const s = String(raw == null ? '' : raw).trim()
    if (!s) return ''
    try {
      const j = JSON.parse(s)
      if (j && typeof j === 'object') {
        const parts = []
        const push = (v) => {
          const t = cleanText(String(v == null ? '' : v).trim())
          if (t && !parts.includes(t)) parts.push(t)
        }
        if (j.title && j.content && j.title !== j.content) push(j.title)
        push(j.content)
        push(j.text)
        push(j.desc)
        if (!parts.length && Array.isArray(j.pictures)) parts.push('[图片]')
        return parts.join(' · ')
      }
    } catch (_) { /* 不是 JSON 就当纯文本 */ }
    return cleanText(s)
  }

  function normalizeMsgItem(kind, raw) {
    const r = raw && typeof raw === 'object' ? raw : {}
    const item = r.item && typeof r.item === 'object' ? r.item : {}
    if (kind === 'like') {
      const users = (Array.isArray(r.users) ? r.users : []).map(msgUser).filter((u) => u.uname || u.mid)
      return {
        id: String(r.id || ''),
        kind,
        user: users[0] || { mid: '', uname: '', avatar: '' },
        users,
        counts: Number(r.counts) || users.length,
        title: cleanText(String(item.business || '赞').trim()),
        content: textFromMessageContent(item.title || item.desc || '') || '赞了你的内容',
        context: '',
        business: String(item.business || ''),
        businessId: Number(item.business_id) || 0,
        subjectId: String(item.subject_id || ''),
        rootId: String(item.root_id || ''),
        sourceId: String(item.source_id || ''),
        targetId: String(item.target_id || ''),
        uri: String(item.uri || ''),
        nativeUri: String(item.native_uri || ''),
        image: normalizePic(String(item.image || '')),
        time: Number(r.like_time) || 0,
      }
    }
    return {
      id: String(r.id || ''),
      kind,
      user: msgUser(r.user),
      title: cleanText(String(item.business || item.type || '').trim()),
      content: textFromMessageContent(item.source_content || item.message || item.title || ''),
      context: cleanText(String(item.title || '').trim()),
      targetContent: textFromMessageContent(item.target_reply_content || item.root_reply_content || ''),
      business: String(item.business || ''),
      businessId: Number(item.business_id) || 0,
      subjectId: String(item.subject_id || ''),
      rootId: String(item.root_id || ''),
      sourceId: String(item.source_id || ''),
      targetId: String(item.target_id || ''),
      uri: String(item.uri || ''),
      nativeUri: String(item.native_uri || ''),
      image: normalizePic(String(item.image || '')),
      time: Number(r.reply_time || r.at_time) || 0,
    }
  }

  function normalizeChatSession(raw) {
    const r = raw && typeof raw === 'object' ? raw : {}
    const info = r.account_info && typeof r.account_info === 'object' ? r.account_info : {}
    const lm = r.last_msg && typeof r.last_msg === 'object' ? r.last_msg : {}
    return {
      talkerId: String(r.talker_id || ''),
      sessionType: Number(r.session_type) || 1,
      name: cleanText(String(info.name || r.group_name || ('用户 ' + String(r.talker_id || ''))).trim()),
      avatar: normalizePic(String(info.pic_url || r.group_cover || '')),
      content: textFromMessageContent(lm.content || ''),
      msgType: Number(lm.msg_type) || 0,
      time: Number(lm.timestamp) || Math.floor((Number(r.session_ts) || 0) / 1000) || 0,
      unread: Number(r.unread_count) || 0,
      followed: Number(r.is_follow) === 1,
    }
  }

  function normalizeChatMessage(raw, myId) {
    const r = raw && typeof raw === 'object' ? raw : {}
    const msgType = Number(r.msg_type) || 0
    let content = textFromMessageContent(r.content || '')
    if (!content) {
      if (msgType === 2 || msgType === 6 || msgType === 13) content = '[图片]'
      else if (msgType === 5) content = '[消息已撤回]'
      else if (msgType === 11) content = '[视频卡片]'
      else content = '[消息]'
    }
    const senderUid = String(r.sender_uid || '')
    return {
      id: String(r.msg_key || r.msg_seqno || ''),
      senderUid,
      mine: !!myId && senderUid === String(myId),
      content,
      time: Number(r.timestamp) || 0,
      msgType,
    }
  }

  function messageUnread() {
    const j = requestApi('/x/msgfeed/unread', { build: 0, mobi_app: 'web' }, { timeout: 4000 })
    const d = j.data || {}
    let chat = 0
    try {
      const s = requestVc('/session_svr/v1/session_svr/single_unread', {
        unread_type: 0,
        show_unfollow_list: 1,
        show_dustbin: 1,
        build: 0,
        mobi_app: 'web',
      }, { timeout: 4000 })
      const sd = s.data || {}
      chat = (Number(sd.follow_unread) || 0) + (Number(sd.unfollow_unread) || 0)
    } catch (_) { /* 私信未读数失败不挡主通知 */ }
    return {
      ok: true,
      loggedIn: true,
      reply: Number(d.reply) || 0,
      at: Number(d.at) || 0,
      like: Number(d.recv_like != null ? d.recv_like : d.like) || 0,
      sysMsg: Number(d.sys_msg) || 0,
      chat,
    }
  }

  function messageList(payload) {
    const b = payload || {}
    const kind = String(b.kind || 'reply').toLowerCase()
    const cursorId = b.cursor_id != null ? String(b.cursor_id) : (b.id != null ? String(b.id) : '')
    const cursorTime = b.cursor_time != null ? String(b.cursor_time) : (b.time != null ? String(b.time) : '')
    if (kind === 'reply' || kind === 'at' || kind === 'like') {
      const timeParam = kind === 'at' ? 'at_time' : kind === 'like' ? 'like_time' : 'reply_time'
      const params = { platform: 'web', mobi_app: 'web', build: 0, web_location: '333.40164' }
      if (cursorId) params.id = cursorId
      if (cursorTime) params[timeParam] = cursorTime
      const j = requestApi('/x/msgfeed/' + kind, params, { timeout: 4500 })
      const d = j.data || {}
      let rawItems = []
      let cursorRaw = d.cursor && typeof d.cursor === 'object' ? d.cursor : {}
      if (kind === 'like') {
        const latest = d.latest && Array.isArray(d.latest.items) ? d.latest.items : []
        const total = d.total && Array.isArray(d.total.items) ? d.total.items : []
        rawItems = latest.concat(total)
        cursorRaw = (d.total && d.total.cursor) || cursorRaw
      } else {
        rawItems = Array.isArray(d.items) ? d.items : []
      }
      const seen = new Set()
      const items = []
      for (const raw of rawItems) {
        const v = normalizeMsgItem(kind, raw)
        if (!v.id || seen.has(v.id)) continue
        seen.add(v.id)
        items.push(v)
      }
      const cursor = {
        id: cursorRaw.id != null ? String(cursorRaw.id) : '',
        time: Number(cursorRaw.time) || 0,
        end: !!cursorRaw.is_end,
      }
      return { ok: true, loggedIn: true, kind, items, cursor, hasMore: !cursor.end }
    }
    if (kind === 'chat') {
      const j = requestVc('/session_svr/v1/session_svr/get_sessions', {
        session_type: 4,
        group_fold: 0,
        unfollow_fold: 0,
        sort_rule: 2,
        size: 30,
        build: 0,
        mobi_app: 'web',
      }, { timeout: 5000 })
      const d = j.data || {}
      const rawList = Array.isArray(d.session_list) ? d.session_list : []
      const rawSys = d.system_msg && typeof d.system_msg === 'object' ? Object.values(d.system_msg) : []
      const items = []
      const seen = new Set()
      for (const raw of rawList.concat(rawSys)) {
        const v = normalizeChatSession(raw)
        const key = v.talkerId + '|' + v.sessionType
        if (!v.talkerId || seen.has(key)) continue
        seen.add(key)
        items.push(v)
      }
      return {
        ok: true,
        loggedIn: true,
        kind,
        items,
        cursor: { id: '', time: 0, end: Number(d.has_more) !== 1 },
        hasMore: Number(d.has_more) === 1,
      }
    }
    throw new Error('不支持的消息类型：' + kind)
  }

  function messageChatDetail(payload) {
    const b = payload || {}
    const talkerId = String(b.talker_id || b.talkerId || '').trim()
    if (!/^\d+$/.test(talkerId)) throw new Error('缺少会话 talker_id')
    const sessionType = Number(b.session_type) || 1
    const j = requestVc('/svr_sync/v1/svr_sync/fetch_session_msgs', {
      talker_id: talkerId,
      session_type: sessionType,
      size: 50,
      build: 0,
      mobi_app: 'web',
    }, { timeout: 5000 })
    const d = j.data || {}
    const rawList = Array.isArray(d.messages) ? d.messages : []
    const myId = myMid()
    const items = rawList.map((m) => normalizeChatMessage(m, myId)).filter((m) => m.id || m.content)
    items.sort((a, b2) => (a.time || 0) - (b2.time || 0))
    return { ok: true, loggedIn: true, talkerId, sessionType, items }
  }

  function messages(payload) {
    const b = payload || {}
    const op = String(b.op || 'unread').toLowerCase()
    if (!hasLoginCookie()) {
      return { ok: false, loggedIn: false, msg: '请先登录 B 站账号后再查看消息中心' }
    }
    if (op === 'unread') return messageUnread()
    if (op === 'list') return messageList(b)
    if (op === 'chat_detail') return messageChatDetail(b)
    throw new Error('不支持的消息操作：' + op)
  }

  // ---------------------------------------------------------------- 互动（写操作）

  function requireWriteLogin() {
    if (!hasLoginCookie()) throw new BiliError(-101, mapBiliCode(-101, '账号未登录'))
  }

  function likeVideo(id, like) {
    requireWriteLogin()
    const aid = getAid(id)
    if (!aid) throw new Error('无法解析视频 aid')
    const flag = Number(like) === 2 || Number(like) === 0 ? 2 : 1
    requestPost('/x/web-interface/archive/like', { aid, like: flag }, {
      referer: 'https://www.bilibili.com/video/' + String(id || ''),
    })
    return { ok: true, liked: flag === 1 }
  }

  function coinVideo(id, multiply, selectLike) {
    requireWriteLogin()
    const raw = String(id || '').trim()
    const aid = getAid(raw)
    if (!aid) throw new Error('无法解析视频 aid')
    const bvid = /^BV[0-9A-Za-z]+$/.test(raw) ? raw : ''
    const m = Math.max(1, Math.min(2, Number(multiply) || 1))
    const params = {
      aid,
      multiply: m,
      select_like: selectLike ? 1 : 0,
      cross_domain: 'true',
    }
    if (bvid) params.bvid = bvid
    requestPost('/x/web-interface/coin/add', params, { referer: 'https://www.bilibili.com/video/' + (bvid || raw) })
    return { ok: true, coins: m }
  }

  function favoriteVideo(id, action, mediaId) {
    requireWriteLogin()
    const aid = getAid(id)
    if (!aid) throw new Error('无法解析视频 aid')
    const del = String(action || 'add') === 'del' || String(action || '') === 'remove'
    let fid = String(mediaId || '').trim()
    if (del) {
      // 不指定收藏夹时移除所有收藏夹里的该视频（只传第一个会残留）
      if (!fid) {
        try {
          const ff = favFolders()
          fid = (ff.list || []).map((f) => f.id).filter(Boolean).join(',')
        } catch (_) { /* 忽略，交由接口报错 */ }
      }
      if (!fid) throw new Error('当前没有可取消的收藏夹')
    } else if (!fid) {
      const ff = favFolders()
      const first = ff.list && ff.list[0]
      if (!first) throw new Error('收藏夹列表为空，请先在 B 站网页端创建收藏夹')
      fid = first.id
    }
    const params = { rid: aid, type: 2 }
    if (del) {
      params.add_media_ids = ''
      params.del_media_ids = fid
    } else {
      params.add_media_ids = fid
      params.del_media_ids = ''
    }
    try {
      requestPost('/x/v3/fav/resource/deal', params, {
        referer: 'https://www.bilibili.com/video/' + String(id || ''),
      })
    } catch (e) {
      // 11201 已经收藏过了 / 11202 已经取消收藏了：幂等处理，不算失败
      const code = Number(e && e.biliCode)
      if (!((!del && code === 11201) || (del && code === 11202))) throw e
    }
    return { ok: true, favorited: !del, media_id: fid }
  }

  /** 一键三连（web）：同时点赞 + 投币 + 收藏到默认收藏夹。 */
  function tripleVideo(id) {
    requireWriteLogin()
    const raw = String(id || '').trim()
    let bvid = /^BV[0-9A-Za-z]+$/.test(raw) ? raw : ''
    let aid = ''
    const br = /^bili:ugc:(BV[^:]+):(\d+):(\d+)$/.exec(raw)
    if (br) {
      bvid = bvid || br[1]
      aid = aid || br[3]
    }
    if (!bvid && !aid) aid = getAid(raw)
    if (!aid && bvid) aid = getAid(bvid)
    if (!bvid && !aid) throw new Error('无法解析视频 aid/bvid')
    const params = {}
    if (bvid) params.bvid = bvid
    if (aid) params.aid = aid
    requestPost('/x/web-interface/archive/like/triple', params, {
      referer: 'https://www.bilibili.com/video/' + (bvid || raw),
    })
    return { ok: true, triple: true }
  }

  function followUser(mid, act) {
    requireWriteLogin()
    const fid = String(mid || '').replace(/[^\d]/g, '')
    if (!fid) throw new Error('缺少 UP 主 UID')
    const flag = Number(act) === 2 || Number(act) === 0 ? 2 : 1
    requestPost('/x/relation/modify', { fid, act: flag, re_src: 11 }, {
      referer: 'https://space.bilibili.com/' + fid,
    })
    return { ok: true, followed: flag === 1 }
  }

  function commentAdd(id, message, opts) {
    requireWriteLogin()
    const msg = String(message == null ? '' : message).trim()
    if (!msg) throw new Error('评论内容不能为空')
    if (msg.length > 1000) throw new Error('评论内容过长（最多 1000 字）')
    const raw = String(id || '').trim()
    if (!raw || /^dyn:|^live:/i.test(raw)) throw new Error('当前内容不支持评论')
    const oid = resolveCommentOid(raw)
    if (!oid) throw new Error('无法解析评论对象 ID')
    const o = opts && typeof opts === 'object' ? opts : {}
    const root = String(o.root || '').replace(/[^\d]/g, '')
    let parent = String(o.parent || '').replace(/[^\d]/g, '')
    if (parent && !root) throw new Error('回复评论缺少主评论 rpid')
    if (root && !parent) parent = root
    const params = {
      type: 1,
      oid,
      message: msg,
      plat: 1,
    }
    if (root) {
      params.root = root
      params.parent = parent
    }
    const j = requestPost('/x/v2/reply/add', params, {
      referer: /^ss\d+$/i.test(raw) ? 'https://www.bilibili.com/bangumi/' : 'https://www.bilibili.com/',
    })
    const d = j.data || {}
    const rpid = d.rpid || d.rpid_str || ''
    return { ok: true, rpid: String(rpid || ''), root, parent }
  }

  function commentLike(id, rpid, action) {
    requireWriteLogin()
    const rawRpid = String(rpid == null ? '' : rpid).trim()
    if (!/^\d+$/.test(rawRpid)) throw new Error('缺少评论 rpid')
    const raw = String(id || '').trim()
    if (!raw || /^dyn:|^live:/i.test(raw)) throw new Error('当前内容不支持评论点赞')
    const oid = resolveCommentOid(raw)
    if (!oid) throw new Error('无法解析评论对象 ID')
    const flag = Number(action) === 0 || Number(action) === 2 ? 0 : 1
    requestPost('/x/v2/reply/action', {
      type: 1,
      oid,
      rpid: rawRpid,
      action: flag,
    }, {
      referer: /^ss\d+$/i.test(raw) ? 'https://www.bilibili.com/bangumi/' : 'https://www.bilibili.com/',
    })
    return { ok: true, liked: flag === 1, rpid: rawRpid }
  }

  function commentDelete(id, rpid) {
    requireWriteLogin()
    const rawRpid = String(rpid == null ? '' : rpid).trim()
    if (!/^\d+$/.test(rawRpid)) throw new Error('缺少评论 rpid')
    const raw = String(id || '').trim()
    if (!raw || /^dyn:|^live:/i.test(raw)) throw new Error('当前内容不支持删除评论')
    const oid = resolveCommentOid(raw)
    if (!oid) throw new Error('无法解析评论对象 ID')
    requestPost('/x/v2/reply/del', {
      type: 1,
      oid,
      rpid: rawRpid,
    }, {
      referer: /^ss\d+$/i.test(raw) ? 'https://www.bilibili.com/bangumi/' : 'https://www.bilibili.com/',
    })
    return { ok: true, rpid: rawRpid }
  }

  function danmakuSend(payload) {
    const p = payload && typeof payload === 'object' ? payload : {}
    requireWriteLogin()
    const msg = String(p.msg == null ? '' : p.msg).trim()
    if (!msg) throw new Error('弹幕内容不能为空')
    if (msg.length > 100) throw new Error('弹幕内容过长（最多 100 字）')
    const raw = String(p.id || p.bvid || '').trim()
    let bvid = /^BV[0-9A-Za-z]+$/.test(raw) ? raw : String(p.bvid || '').trim()
    let cid = String(p.cid || '').replace(/[^\d]/g, '')
    let aid = String(p.aid || '').replace(/[^\d]/g, '')
    const br = /^bili:ugc:(BV[^:]+):(\d+):(\d+)$/.exec(raw)
    if (br) {
      bvid = br[1]
      cid = cid || br[2]
      aid = aid || br[3]
    }
    if (!cid || !bvid || !aid) {
      try {
        const vp = bvid ? { bvid } : (aid ? { aid } : null)
        if (vp) {
          const vj = requestApi('/x/web-interface/view', vp, { timeout: 4000 })
          const vd = vj.data || {}
          if (!bvid && vd.bvid) bvid = String(vd.bvid)
          if (!aid && vd.aid) aid = String(vd.aid)
          if (!cid && vd.cid) cid = String(vd.cid)
          if (vd.bvid && vd.aid) aidCache.set(String(vd.bvid), String(vd.aid))
        }
      } catch (_) { /* 下方统一校验 */ }
    }
    if (!cid || !bvid) throw new Error('缺少弹幕所需参数（cid/bvid）')
    const progress = Math.max(0, Math.round(Number(p.progress) || 0))
    const mode = Math.min(9, Math.max(1, Number(p.mode) || 1))
    const fontsize = Math.min(64, Math.max(12, Number(p.fontsize) || 25))
    const color = Math.max(0, Math.min(16777215, Number(p.color) || 16777215))
    const rnd = String(Date.now()).slice(-8) + String(Math.floor(Math.random() * 1e8)).padStart(8, '0')
    const j = requestPost('/x/v2/dm/post', {
      type: 1,
      oid: cid,
      msg,
      bvid,
      aid,
      progress,
      mode,
      fontsize,
      color,
      plat: 1,
      rnd,
    }, { referer: 'https://www.bilibili.com/video/' + bvid })
    const d = j.data || {}
    return { ok: true, dmid: String(d.dmid || '') }
  }

  function danmakuRecall(payload) {
    const p = payload && typeof payload === 'object' ? payload : {}
    requireWriteLogin()
    const dmid = String(p.dmid || '').replace(/[^\d]/g, '')
    const cid = String(p.cid || '').replace(/[^\d]/g, '')
    if (!dmid || !cid) throw new Error('撤回弹幕需要 dmid 与 cid')
    requestPost('/x/dm/recall', { dmid, cid }, {
      referer: 'https://www.bilibili.com/video/' + String(p.bvid || ''),
    })
    return { ok: true, dmid }
  }

  function commentReport(id, rpid, reason, content) {
    requireWriteLogin()
    const rawRpid = String(rpid == null ? '' : rpid).trim()
    if (!/^\d+$/.test(rawRpid)) throw new Error('缺少评论 rpid')
    const raw = String(id || '').trim()
    if (!raw || /^dyn:|^live:/i.test(raw)) throw new Error('当前内容不支持举报评论')
    const oid = resolveCommentOid(raw)
    if (!oid) throw new Error('无法解析评论对象 ID')
    const r = Math.max(0, Math.min(11, parseInt(reason == null ? 0 : reason, 10) || 0))
    const params = { type: 1, oid, rpid: rawRpid, reason: r }
    if (r === 0) params.content = String(content || '').trim()
    requestPost('/x/v2/reply/report', params, {
      referer: /^ss\d+$/i.test(raw) ? 'https://www.bilibili.com/bangumi/' : 'https://www.bilibili.com/',
    })
    return { ok: true, rpid: rawRpid, reason: r }
  }

  function danmakuReport(payload) {
    const p = payload && typeof payload === 'object' ? payload : {}
    requireWriteLogin()
    const cid = String(p.cid || '').replace(/[^\d]/g, '')
    const dmid = String(p.dmid || '').replace(/[^\d]/g, '')
    if (!cid || !dmid) throw new Error('举报弹幕需要 cid 与 dmid')
    const r = Math.max(1, Math.min(12, parseInt(p.reason == null ? 1 : p.reason, 10) || 1))
    const params = { cid, dmid, reason: r }
    if (r === 11) params.content = String(p.content || '').trim()
    requestPost('/x/dm/report/add', params, {
      referer: 'https://www.bilibili.com/video/' + String(p.bvid || ''),
    })
    return { ok: true, dmid, reason: r }
  }

  /** 当前视频对登录账号的互动状态（详情页初始高亮用）。 */
  function interactState(id) {
    if (!hasLoginCookie()) return { ok: true, loggedIn: false, liked: false, coined: false, favorited: false }
    const raw = String(id || '').trim()
    if (!raw || /^(?:dyn:|live:|ss|ep)/i.test(raw)) {
      return { ok: true, loggedIn: true, liked: false, coined: false, favorited: false }
    }
    const aid = getAid(raw)
    if (!aid) return { ok: true, loggedIn: true, liked: false, coined: false, favorited: false }
    const probe = (path) => {
      try {
        const j = requestApi(path, { aid }, { timeout: 3000 })
        return j.data
      } catch (_) {
        return null
      }
    }
    const likeD = probe('/x/web-interface/archive/has/like')
    const coinD = probe('/x/web-interface/archive/has/coin')
    const favD = probe('/x/v2/fav/video/favoured')
    const asBool = (d) => d === true || Number(d) === 1 || !!(d && (d.liked || d.coined || d.favourited || d.favoured || d.fav))
    return {
      ok: true,
      loggedIn: true,
      liked: asBool(likeD),
      coined: asBool(coinD),
      favorited: asBool(favD),
    }
  }

  /** 举报视频（B 站稿件投诉；buid 需 header 与 Cookie 同名同值）。 */
  function videoReport(id, tid, desc) {
    requireWriteLogin()
    const raw = String(id || '').trim()
    if (!raw || /^(?:dyn:|live:|ss|ep)/i.test(raw)) throw new Error('当前内容不支持举报视频')
    const aid = String(getAid(raw) || '').replace(/[^\d]/g, '')
    if (!aid) throw new Error('无法解析视频 aid')
    const reasonTid = Math.max(1, parseInt(tid || '1', 10) || 1)
    const text = String(desc || '').trim() || '举报该视频内容'
    const ck = String(D.readCookie() || '')
    const jm = /(?:^|;\s*)bili_jct=([^;]+)/.exec(ck)
    const jct = jm ? decodeURIComponent(jm[1]) : ''
    if (!jct) throw new BiliError(-101, '当前登录 Cookie 缺少 bili_jct（csrf），请重新扫码登录')
    const buid = 'M' + nodeCrypto.randomBytes(10).toString('hex')
    const form = new URLSearchParams()
    form.set('csrf', jct)
    form.set('aid', aid)
    form.set('tid', String(reasonTid))
    form.set('desc', text.slice(0, 200))
    const r = D.request(API + '/x/web-interface/appeal/v2/submit', {
      method: 'POST',
      body: form.toString(),
      headers: {
        'Content-Type': 'application/x-www-form-urlencoded',
        buid,
      },
      timeout: 6000,
      referer: 'https://www.bilibili.com/video/' + (String(raw).startsWith('BV') ? raw : 'av' + aid),
      cookie: ck + (/;\s*Buid=/.test(ck) ? '' : '; Buid=' + buid),
    })
    if (!r || !r.json) throw new BiliError(-1, '举报接口返回异常')
    const j = r.json
    if (Number(j.code) !== 0) throw new BiliError(Number(j.code) || -1, mapBiliCode(j.code, j.message || '举报提交失败'))
    return { ok: true, aid, tid: reasonTid }
  }

  /** 上报 B 站观看进度（播放页节流调用，用于跨端进度同步；未登录静默跳过）。 */
  function historyReport(payload) {
    const p = payload && typeof payload === 'object' ? payload : {}
    if (!hasLoginCookie()) return { ok: true, skipped: true }
    const aid = String(p.aid || '').replace(/[^\d]/g, '')
    const cid = String(p.cid || '').replace(/[^\d]/g, '')
    if (!aid || !cid) return { ok: true, skipped: true }
    const sec = Math.max(0, Math.round(Number(p.progress) || 0))
    try {
      requestPost('/x/v2/history/report', {
        aid,
        cid,
        progress: sec,
        platform: 'web',
      }, {
        timeout: 3000,
        referer: 'https://www.bilibili.com/video/' + String(p.bvid || ('av' + aid)),
      })
      return { ok: true, aid, cid, progress: sec }
    } catch (e) {
      return { ok: false, error: (e && e.message) || '进度上报失败' }
    }
  }

  /** 删除单条历史记录：kid 支持 archive_{aid}/live_{roomid}/pgc_{ssid} 等。 */
  function historyDelete(payload) {
    const p = payload && typeof payload === 'object' ? payload : {}
    requireWriteLogin()
    let kid = String(p.kid || '').trim()
    if (!kid) {
      const aid = String(p.aid || '').replace(/[^\d]/g, '')
      const bvid = String(p.bvid || p.id || '').trim()
      if (aid) kid = 'archive_' + aid
      else if (/^ss\d+$/i.test(bvid)) kid = 'pgc_' + bvid.slice(2)
      else if (/^BV[0-9A-Za-z]+$/i.test(bvid)) {
        const resolved = getAid(bvid)
        if (resolved) kid = 'archive_' + resolved
      }
    }
    if (!kid) throw new Error('缺少要删除的历史记录标识')
    requestPost('/x/web-interface/history/delete', { kid }, {
      referer: 'https://www.bilibili.com/account/history',
    })
    return { ok: true, kid }
  }

  function historyClear() {
    requireWriteLogin()
    requestPost('/x/web-interface/history/clear', {}, {
      timeout: 6000,
      referer: 'https://www.bilibili.com/account/history',
    })
    return { ok: true }
  }

  function laterAdd(payload) {
    const p = payload && typeof payload === 'object' ? payload : {}
    requireWriteLogin()
    let aid = String(p.aid || '').replace(/[^\d]/g, '')
    const rawId = String(p.bvid || p.id || '').trim()
    if (!aid) {
      if (/^av\d+$/i.test(rawId)) aid = rawId.slice(2)
      else if (/^\d+$/.test(rawId)) aid = rawId
      else if (/^BV[0-9A-Za-z]+$/i.test(rawId)) aid = getAid(rawId)
    }
    if (!aid) throw new Error('缺少要加入稍后再看的视频 aid')
    requestPost('/x/v2/history/toview/add', { aid }, {
      referer: 'https://www.bilibili.com/video/' + (rawId || ('av' + aid)),
    })
    return { ok: true, aid }
  }

  function laterDelete(payload) {
    const p = payload && typeof payload === 'object' ? payload : {}
    requireWriteLogin()
    let aid = String(p.aid || '').replace(/[^\d]/g, '')
    if (!aid) {
      const bvid = String(p.bvid || p.id || '').trim()
      if (/^av\d+$/i.test(bvid)) aid = bvid.slice(2)
      else if (/^\d+$/.test(bvid)) aid = bvid
      else if (/^BV[0-9A-Za-z]+$/i.test(bvid)) aid = getAid(bvid)
    }
    if (!aid) throw new Error('缺少要删除的稍后再看视频 aid')
    requestPost('/x/v2/history/toview/del', { aid }, {
      referer: 'https://www.bilibili.com/watchlater/',
    })
    return { ok: true, aid }
  }

  function laterClear() {
    requireWriteLogin()
    requestPost('/x/v2/history/toview/clear', {}, {
      timeout: 8000,
      referer: 'https://www.bilibili.com/watchlater/',
    })
    return { ok: true }
  }

  // ---------------------------------------------------------------- 账号与配置

  /**
   * nav 接口的 vip_label 现在是一段图形标签 JSON 字符串（label_theme / img_label_uri...），
   * 直接透出会把整段 JSON 显示在账号卡片里；这里只提取可读的会员名称。
   */
  function vipLabelText(raw) {
    if (!raw) return ''
    let obj = raw
    if (typeof raw === 'string') {
      const s = raw.trim()
      if (!s) return ''
      if (!s.startsWith('{')) return cleanText(s).slice(0, 20)
      try {
        obj = JSON.parse(s)
      } catch (_) {
        if (/"label_theme"\s*:\s*"([^"]+)"/.test(s)) {
          const m = /"label_theme"\s*:\s*"([^"]+)"/.exec(s)
          return /annual/i.test(m[1]) ? '年度大会员' : '大会员'
        }
        return ''
      }
    }
    if (obj && typeof obj === 'object') {
      const t = cleanText(String(obj.text || obj.name || '')).trim()
      // 旧字段有时把颜色码放进 text，过滤掉
      if (t && !/^#[0-9a-f]{3,8}$/i.test(t)) return t.slice(0, 20)
      const theme = String(obj.label_theme || '')
      if (/annual/i.test(theme)) return '年度大会员'
      if (/vip/i.test(theme)) return '大会员'
    }
    return ''
  }

  function accountStatus() {
    const cfg = D.readConfig()
    let cookie = D.readCookie()
    if (!cookie) return { ok: true, loggedIn: false, config: cfg }
    cookie = ensureBuvidCookie()
    const buvidReady = /(?:^|;\s*)buvid3=/.test(String(cookie || ''))
    const r = D.request(API + '/x/web-interface/nav', { timeout: 3500 })
    const j = r.json
    if (j && Number(j.code) === 0 && j.data && j.data.isLogin) {
      const d = j.data
      const vipStatus = d.vipStatus != null ? d.vipStatus : (d.vip_info && d.vip_info.vipStatus)
      const vip = Number(vipStatus) === 1 || Number(vipStatus) === 2
        ? (vipLabelText(d.vip_label) || '大会员') : ''
      const lvl = d.level_info && d.level_info.current_level
      return {
        ok: true,
        loggedIn: true,
        uname: String(d.uname || ''),
        mid: String(d.mid || ''),
        face: normalizePic(d.face || ''),
        level: Number(lvl) || 0,
        vip,
        buvidReady,
        config: cfg,
      }
    }
    const invalid = j && Number(j.code) === -101
    return {
      ok: true,
      loggedIn: false,
      cookieInvalid: true,
      msg: invalid ? '保存的 Cookie 已失效，请重新登录' : ('登录态校验失败：' + ((j && j.message) || '网络异常')),
      config: cfg,
    }
  }

  function qrGenerate() {
    const r = D.request(PASSPORT + '/x/passport-login/web/qrcode/generate', {
      timeout: 3500,
      rawCookie: true,
      referer: 'https://www.bilibili.com',
    })
    const j = r.json
    if (!j || Number(j.code) !== 0 || !j.data || !j.data.url || !j.data.qrcode_key) {
      throw new BiliError(j && j.code, '获取登录二维码失败：' + ((j && j.message) || ('HTTP ' + r.status)))
    }
    return {
      ok: true,
      url: String(j.data.url),
      qrcode_key: String(j.data.qrcode_key),
      tip: '请用哔哩哔哩手机客户端扫码登录',
    }
  }

  function qrPoll(key) {
    const qk = String(key || '').trim()
    if (!qk) throw new Error('缺少 qrcode_key')
    const r = D.request(PASSPORT + '/x/passport-login/web/qrcode/poll?qrcode_key=' + encodeURIComponent(qk), {
      timeout: 3500,
      rawCookie: true,
      referer: 'https://www.bilibili.com',
    })
    const j = r.json
    if (!j) throw new BiliError(-1, '扫码轮询失败：HTTP ' + r.status)
    if (Number(j.code) !== 0) return { ok: true, state: 'error', msg: j.message || ('状态 ' + j.code) }
    const d = j.data || {}
    const code = Number(d.code)
    if (code === 0) {
      const raw = D.setCookiesOf(r) || ''
      const ck = extractBiliCookies(raw)
      if (!ck) return { ok: true, state: 'error', msg: '登录成功但响应里没有 Cookie，请重试或手动填写 Cookie' }
      D.saveCookie(ck)
      try { ensureBuvidCookie() } catch (_) { /* 取不到指纹不影响登录 */ }
      return { ok: true, state: 'success', msg: '登录成功' }
    }
    if (code === 86101) return { ok: true, state: 'waiting', msg: d.message || '等待扫码' }
    if (code === 86090) return { ok: true, state: 'scanned', msg: d.message || '已扫码，请在手机上确认' }
    if (code === 86038) return { ok: true, state: 'expired', msg: d.message || '二维码已过期' }
    return { ok: true, state: 'waiting', msg: d.message || ('等待扫码（' + code + '）') }
  }

  function setCookie(raw) {
    const ck = host.normalizeCookie(raw)
    if (!ck || !/(?:^|;\s*)SESSDATA=/.test(ck)) {
      throw new Error('Cookie 里没有 SESSDATA，请从浏览器登录 bilibili.com 后复制完整 Cookie')
    }
    const r = D.request(API + '/x/web-interface/nav', { timeout: 3500, cookie: ck })
    const j = r.json
    if (!j || Number(j.code) !== 0 || !j.data || !j.data.isLogin) {
      throw new Error('Cookie 验证失败：' + ((j && j.message) || ('HTTP ' + r.status)))
    }
    D.saveCookie(ck)
    return accountStatus()
  }

  function logout() {
    D.clearCookie()
    return { ok: true, loggedIn: false, config: D.readConfig() }
  }

  function setConfig(patch) {
    const cfg = D.saveConfig(patch || {})
    return { ok: true, config: cfg }
  }

  return {
    home,
    category,
    search,
    detail,
    related,
    play,
    comments,
    replies,
    buildMpd,
    danmaku,
    danmakuResult,
    aiSummary,
    liveDanmuInfo,
    messages,
    livePlaylist,
    subtitleVtt,
    accountStatus,
    qrGenerate,
    qrPoll,
    setCookie,
    logout,
    setConfig,
    favFolders,
    spaceInfo,
    spaceVideos,
    spaceDynamics,
    spaceCollections,
    followingList,
    searchSuggest,
    interactState,
    videoReport,
    historyReport,
    likeVideo,
    coinVideo,
    favoriteVideo,
    tripleVideo,
    followUser,
    commentAdd,
    commentLike,
    commentDelete,
    commentReport,
    danmakuSend,
    danmakuRecall,
    danmakuReport,
    historyDelete,
    historyClear,
    laterAdd,
    laterDelete,
    laterClear,
    // 测试/诊断辅助
    _internals: {
      getWbiKey,
      signParams,
      mixinKey,
      buildMpdXml,
      extractBiliCookies,
      mapUgcItem,
      mapPgcItem,
      mapLiveItem,
      parsePlayId,
      parseQueryLike,
      wrapLiveUri,
      vttTime,
      cacheSize: () => playCache.size,
    },
  }
}

const defaultClient = createClient()

module.exports = {
  ACCOUNT_TID,
  MESSAGE_TID,
  HOME_CLASSES,
  HOME_FILTERS,
  RANK_ZONES,
  BiliError,
  createClient,
  cleanText,
  normalizePic,
  formatCount,
  formatDuration,
  mixinKey,
  signParams,
  extractBiliCookies,
  buildMpdXml,
  mapBiliCode,
  // 默认单例（引擎使用）
  home: () => defaultClient.home(),
  category: (tid, page, filters) => defaultClient.category(tid, page, filters),
  search: (wd, page, opts) => defaultClient.search(wd, page, opts),
  detail: (id) => defaultClient.detail(id),
  related: (id) => defaultClient.related(id),
  play: (id) => defaultClient.play(id),
  comments: (id, opts) => defaultClient.comments(id, opts),
  replies: (id, opts) => defaultClient.replies(id, opts),
  buildMpd: (q) => defaultClient.buildMpd(q),
  danmaku: (q) => defaultClient.danmaku(q),
  danmakuResult: (q) => defaultClient.danmakuResult(q),
  aiSummary: (input) => defaultClient.aiSummary(input),
  liveDanmuInfo: (roomid) => defaultClient.liveDanmuInfo(roomid),
  messages: (payload) => defaultClient.messages(payload),
  livePlaylist: (q) => defaultClient.livePlaylist(q),
  subtitleVtt: (q) => defaultClient.subtitleVtt(q),
  accountStatus: () => defaultClient.accountStatus(),
  qrGenerate: () => defaultClient.qrGenerate(),
  qrPoll: (key) => defaultClient.qrPoll(key),
  setCookie: (raw) => defaultClient.setCookie(raw),
  logout: () => defaultClient.logout(),
  setConfig: (patch) => defaultClient.setConfig(patch),
  favFolders: () => defaultClient.favFolders(),
  spaceInfo: (mid) => defaultClient.spaceInfo(mid),
  spaceVideos: (mid, page, order, keyword) => defaultClient.spaceVideos(mid, page, order, keyword),
  spaceDynamics: (mid, page, offset) => defaultClient.spaceDynamics(mid, page, offset),
  spaceCollections: (mid, page) => defaultClient.spaceCollections(mid, page),
  followingList: (page) => defaultClient.followingList(page),
  searchSuggest: (term) => defaultClient.searchSuggest(term),
  interactState: (id) => defaultClient.interactState(id),
  videoReport: (id, tid, desc) => defaultClient.videoReport(id, tid, desc),
  historyReport: (p) => defaultClient.historyReport(p),
  likeVideo: (id, like) => defaultClient.likeVideo(id, like),
  coinVideo: (id, mult, selectLike) => defaultClient.coinVideo(id, mult, selectLike),
  favoriteVideo: (id, action, mediaId) => defaultClient.favoriteVideo(id, action, mediaId),
  tripleVideo: (id) => defaultClient.tripleVideo(id),
  followUser: (mid, act) => defaultClient.followUser(mid, act),
  commentAdd: (id, message, opts) => defaultClient.commentAdd(id, message, opts),
  commentLike: (id, rpid, action) => defaultClient.commentLike(id, rpid, action),
  commentDelete: (id, rpid) => defaultClient.commentDelete(id, rpid),
  commentReport: (id, rpid, reason, content) => defaultClient.commentReport(id, rpid, reason, content),
  danmakuSend: (p) => defaultClient.danmakuSend(p),
  danmakuRecall: (p) => defaultClient.danmakuRecall(p),
  danmakuReport: (p) => defaultClient.danmakuReport(p),
  historyDelete: (p) => defaultClient.historyDelete(p),
  historyClear: () => defaultClient.historyClear(),
  laterAdd: (p) => defaultClient.laterAdd(p),
  laterDelete: (p) => defaultClient.laterDelete(p),
  laterClear: () => defaultClient.laterClear(),
  defaultClient,
}