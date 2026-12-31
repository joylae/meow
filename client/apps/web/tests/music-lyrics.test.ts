import { describe, expect, it } from 'vitest'
import { findActiveLineIndex, findActiveWordIndex, formatTime, parseLyrics } from '@/utils/lyrics'

describe('歌词解析 LRC/LRCX', () => {
  it('解析标准 LRC 多时间戳并按时间排序', () => {
    const p = parseLyrics(
      '[ti:晴天]\n[offset:500]\n[00:02.00]第二句\n[00:01.00][00:10.00]第一句\n[00:03.5]第三句\n',
    )
    expect(p.title).toBe('晴天')
    expect(p.offsetMs).toBe(500)
    expect(p.lines.map((l) => l.text)).toEqual(['第一句', '第二句', '第三句', '第一句'])
    expect(p.lines[0].timeMs).toBe(500)
    expect(p.lines[3].timeMs).toBe(9500)
  })

  it('解析逐字标签并保留 plain 文本', () => {
    const p = parseLyrics('[00:01.000]<00:01.000>你<00:01.500>好<00:02.000>呀')
    expect(p.lines).toHaveLength(1)
    expect(p.lines[0].text).toBe('你好呀')
    expect(p.lines[0].words?.map((w) => w.text)).toEqual(['你', '好', '呀'])
    expect(p.lines[0].words?.[1].timeMs).toBe(1500)
  })

  it('忽略无效行与空歌词', () => {
    expect(parseLyrics('').lines).toEqual([])
    expect(parseLyrics('不是时间戳的行\n[bad]tag\n').lines).toEqual([])
  })

  it('二分查找当前歌词行', () => {
    const lines = [
      { timeMs: 0, text: 'a' },
      { timeMs: 1000, text: 'b' },
      { timeMs: 1500, text: 'c' },
    ]
    expect(findActiveLineIndex(lines, 0)).toBe(0)
    expect(findActiveLineIndex(lines, 999)).toBe(0)
    expect(findActiveLineIndex(lines, 1000)).toBe(1)
    expect(findActiveLineIndex(lines, 5000)).toBe(2)
    expect(findActiveLineIndex([], 1000)).toBe(-1)
  })

  it('同一时间戳的双语歌词合并为翻译', () => {
    const p = parseLyrics('[00:01.00]Hello world\n[00:01.00]你好世界\n[00:02.00]Only line')
    expect(p.lines).toHaveLength(2)
    expect(p.lines[0].text).toBe('Hello world')
    expect(p.lines[0].translation).toBe('你好世界')
    expect(p.lines[1].translation).toBeUndefined()
  })

  it('逐字歌词按时间计算高亮词索引', () => {
    const words = [
      { timeMs: 1000, text: '你' },
      { timeMs: 1500, text: '好' },
      { timeMs: 2000, text: '呀' },
    ]
    expect(findActiveWordIndex(words, 900)).toBe(-1)
    expect(findActiveWordIndex(words, 1000)).toBe(0)
    expect(findActiveWordIndex(words, 1800)).toBe(1)
    expect(findActiveWordIndex(words, 9999)).toBe(2)
    expect(findActiveWordIndex(undefined, 1000)).toBe(-1)
  })

  it('格式化时间', () => {
    expect(formatTime(0)).toBe('0:00')
    expect(formatTime(61999)).toBe('1:01')
    expect(formatTime(-5)).toBe('0:00')
  })
})