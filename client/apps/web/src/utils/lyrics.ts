export interface LyricWord {
  timeMs: number
  text: string
}

export interface LyricLine {
  timeMs: number
  text: string
  /** 双语歌词：同一时间戳的第二行通常为翻译 */
  translation?: string
  words?: LyricWord[]
}

export interface ParsedLyrics {
  lines: LyricLine[]
  offsetMs: number
  title?: string
  artist?: string
}

export function formatTime(ms: number): string {
  if (!Number.isFinite(ms) || ms < 0) ms = 0
  const total = Math.floor(ms / 1000)
  const m = Math.floor(total / 60)
  const s = total % 60
  return `${m}:${s < 10 ? '0' : ''}${s}`
}

function parseTimeTag(tag: string): number | null {
  const m = /^(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?$/.exec(tag.trim())
  if (!m) return null
  const min = Number(m[1])
  const sec = Number(m[2])
  let frac = 0
  if (m[3] !== undefined) {
    frac = Number(m[3]) / Math.pow(10, m[3].length)
  }
  return Math.round((min * 60 + sec + frac) * 1000)
}

function parseWords(text: string): { plain: string; words: LyricWord[] } | null {
  if (!text.includes('<')) return null
  const words: LyricWord[] = []
  const re = /<(\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?)>([^<]*)/g
  let m: RegExpExecArray | null
  let plain = ''
  while ((m = re.exec(text))) {
    const t = parseTimeTag(m[1])
    if (t === null) continue
    const piece = m[2] || ''
    if (piece) {
      words.push({ timeMs: t, text: piece })
      plain += piece
    }
  }
  if (!words.length) return null
  return { plain, words }
}

/**
 * 解析 LRC / LRCX：
 * - 一行可有多个时间戳（副歌重复）
 * - [offset:500] 为整体偏移：正值歌词提前（解析时间减 offset）
 * - 逐字歌词支持 <mm:ss.xx>字 标签，同时生成纯文本行用于搜索/回退
 * - 解析失败的行保留原文（无时间戳的行忽略或作为无时间行放末尾）
 */
export function parseLyrics(raw: string): ParsedLyrics {
  const out: ParsedLyrics = { lines: [], offsetMs: 0 }
  if (!raw) return out
  const rows = raw.replace(/\r\n?/g, '\n').split('\n')
  const entries: LyricLine[] = []
  for (const row of rows) {
    const line = row.trim()
    if (!line) continue
    const meta = /^\[(ti|ar|al|by|offset):([^\]]*)\]$/i.exec(line)
    if (meta) {
      const k = meta[1].toLowerCase()
      const v = meta[2].trim()
      if (k === 'offset') {
        const n = Number(v)
        if (Number.isFinite(n)) out.offsetMs = n
      } else if (k === 'ti') out.title = v
      else if (k === 'ar') out.artist = v
      continue
    }
    const tags: number[] = []
    let rest = line
    for (;;) {
      const m = /^\[([^\]]+)\]/.exec(rest)
      if (!m) break
      const ms = parseTimeTag(m[1])
      if (ms === null) break
      tags.push(ms)
      rest = rest.slice(m[0].length)
    }
    if (!tags.length) continue
    const parsedWords = parseWords(rest)
    const text = parsedWords ? parsedWords.plain : rest.trim()
    if (!text && !parsedWords) continue
    for (const t of tags) {
      const timeMs = Math.max(0, t - out.offsetMs)
      const item: LyricLine = { timeMs, text }
      if (parsedWords) {
        item.words = parsedWords.words.map((w) => ({
          timeMs: Math.max(0, w.timeMs - out.offsetMs),
          text: w.text,
        }))
      }
      entries.push(item)
    }
  }
  // 稳定排序：仅按时间，相同时间保留原始行序（便于双语原文在前、翻译在后）
  const ordered = entries
    .map((line, index) => ({ line, index }))
    .sort((a, b) => a.line.timeMs - b.line.timeMs || a.index - b.index)
    .map((x) => x.line)
  // 同一时间同文本去重；同一时间不同文本按双语歌词合并为 translation
  const dedup: LyricLine[] = []
  for (const e of ordered) {
    const prev = dedup[dedup.length - 1]
    if (prev && prev.timeMs === e.timeMs) {
      if (prev.text === e.text) continue
      if (!prev.translation) {
        prev.translation = e.text
        continue
      }
    }
    dedup.push(e)
  }
  out.lines = dedup
  return out
}

/** 逐字歌词当前高亮到第几个词（timeMs 之前最后一个词的索引）。 */
export function findActiveWordIndex(words: LyricWord[] | undefined, timeMs: number): number {
  if (!words || !words.length) return -1
  let ans = -1
  for (let i = 0; i < words.length; i++) {
    if (words[i].timeMs <= timeMs) ans = i
    else break
  }
  return ans
}

export function findActiveLineIndex(lines: LyricLine[], timeMs: number): number {
  if (!lines.length) return -1
  let lo = 0
  let hi = lines.length - 1
  let ans = -1
  while (lo <= hi) {
    const mid = (lo + hi) >> 1
    if (lines[mid].timeMs <= timeMs) {
      ans = mid
      lo = mid + 1
    } else {
      hi = mid - 1
    }
  }
  return ans
}