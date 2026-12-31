/**
 * 应用内「帮助与指南」的唯一主题表。
 *
 * 文档正文只在站点 `site/docs/guide/` 维护；这里只存「标题 + 一句话 + 文档路径
 * + 检索关键词 + 分类」，避免同一份说明在 App 与文档站各写一遍（必然漂移）。
 * `HelpGuideDialog` 与 AI 的 `/指南` 命令共用这份表。
 */
import type { Shell } from '@/compat/shell'
import { isMacDesktopOs } from '@/compat/ua'

export const GUIDE_BASE = 'https://upchr.github.io/meow'

export type GuideGroupId = 'start' | 'play' | 'plugin' | 'maint'

export interface GuideGroup {
  id: GuideGroupId
  label: string
}

/** 弹框分类胶囊的顺序；「全部」由界面自行拼在末尾。 */
export const GUIDE_GROUPS: GuideGroup[] = [
  { id: 'start', label: '开始使用' },
  { id: 'plugin', label: '插件' },
  { id: 'play', label: '日常使用' },
  { id: 'maint', label: '更新与维护' },
]

/**
 * 各端「开始使用」放当前端安装指南 + 公共导源包；其它端的安装文档不混进来。
 * PC 桌面壳（tauri）用 `guideInstallTopicId()` 按 Windows / macOS 分流。
 */
export const GUIDE_SHELL_INSTALL_TOPIC: Record<Shell, string> = {
  tv: 'tv',
  tauri: 'pc',
  ios: 'ios',
  fpk: 'fnos',
  web: 'web-docker',
}

export function guideInstallTopicId(shell: Shell, mac = isMacDesktopOs()): string {
  if (shell === 'tauri') return mac ? 'macos' : 'pc'
  return GUIDE_SHELL_INSTALL_TOPIC[shell] || GUIDE_SHELL_INSTALL_TOPIC.web
}

export interface GuideTopic {
  /** 稳定 id：深链用 `?help=1&topic=playback` 这类参数聚焦 */
  id: string
  title: string
  /** 一句话说明：弹框里展示，也是 `/指南` 的短答 */
  desc: string
  /** 相对文档站的路径（以 / 开头） */
  path: string
  /** `/指南 关键词` 的匹配词（小写，中文直接写） */
  keywords: string[]
  /** 弹框顶部分类；与 GUIDE_GROUPS 一一对应 */
  group: GuideGroupId
}

/**
 * 顺序按「开始使用 → 插件 → 日常使用 → 更新与维护」分组，组内对齐站点文档目录。
 * 「全部」也会通过 `allGuideTopics()` 按这个分组顺序展示。
 */
export const GUIDE_TOPICS: GuideTopic[] = [
  {
    id: 'quick-start',
    title: '快速开始',
    desc: '第一次用：先确认后端已连接，再导入源包；三步内就能开始搜片。',
    path: '/guide/quick-start',
    keywords: ['快速', '开始', '新手', '第一次', '安装', '启动', '怎么用'],
    group: 'start',
  },
  {
    id: 'web-docker',
    title: '纯 Web / Docker',
    desc: '用浏览器访问或 Docker 部署后端，以及自建地址配置。',
    path: '/guide/web-docker',
    keywords: ['web', 'docker', '浏览器', '服务端', '自建', '端口'],
    group: 'start',
  },
  {
    id: 'fnos',
    title: '飞牛 fnOS fpk',
    desc: '飞牛 NAS 的 fpk 安装、升级与独立使用/配合 TV 的注意事项。',
    path: '/guide/fnos',
    keywords: ['飞牛', 'fnos', 'fpk', 'nas'],
    group: 'start',
  },
  {
    id: 'pc',
    title: 'PC 桌面端',
    desc: 'Windows 桌面端安装、本机插件、托盘与在线更新；卡住先看诊断中心。',
    path: '/guide/pc',
    keywords: ['pc', 'windows', 'win', '电脑', '桌面', '托盘', 'exe', 'zip'],
    group: 'start',
  },
  {
    id: 'macos',
    title: 'macOS 桌面端',
    desc: 'macOS（Apple 芯片 / Intel）安装、本机插件与首次打开；卡住先看诊断中心。',
    path: '/guide/macos',
    keywords: ['macos', 'mac', 'apple', '苹果', 'dmg', 'arm64', 'x64'],
    group: 'start',
  },
  {
    id: 'ios',
    title: 'iOS 安装与更新',
    desc: 'iPhone / iPad 安装、签名更新与常见问题。',
    path: '/guide/ios',
    keywords: ['ios', 'iphone', 'ipad', 'ipa', '苹果'],
    group: 'start',
  },
  {
    id: 'tv',
    title: 'TV / 机顶盒',
    desc: 'Android TV 安装、遥控器操作与手机扫码推送设置。',
    path: '/guide/tv',
    keywords: ['tv', '电视', '盒子', '遥控器', '扫码', 'apk'],
    group: 'start',
  },
  {
    id: 'source-pack',
    title: '导入源包 / 多仓',
    desc: 'jar / dex 源包的导入、替换源包、多仓索引与切换仓。',
    path: '/guide/source-pack',
    keywords: ['源包', 'jar', 'dex', '多仓', '仓', '导入', '替换', '配置地址'],
    group: 'start',
  },
  {
    id: 'plugins',
    title: '本机插件',
    desc: 'PC / TV 本机插件的安装、适配与在线更新。',
    path: '/guide/plugins',
    keywords: ['插件', 'plugin', '本机插件', '运行时'],
    group: 'plugin',
  },
  {
    id: 'playback',
    title: '播放与弹幕',
    desc: '播放器操作、选集换线、倍速字幕、弹幕设置与缓存。',
    path: '/guide/playback',
    keywords: ['播放', '转码', 'ffmpeg', 'mkv', 'dts', '黑屏', '卡', '换线', '线路', '字幕', '弹幕'],
    group: 'play',
  },
  {
    id: 'live',
    title: '点播与直播',
    desc: '首页找片、跨源搜索、详情页点播与 IPTV 直播。',
    path: '/guide/vod-live',
    keywords: ['直播', '点播', '搜索', '找片', '详情', '频道', '弹幕', '偏移', '台', 'iptv'],
    group: 'play',
  },
  {
    id: 'library',
    title: '片库与缓存',
    desc: '自己的文件（本地 / 服务器、WebDAV、SMB、Alist）、网盘片库与离线缓存。',
    path: '/guide/library',
    keywords: ['片库', 'webdav', 'smb', 'nas', '目录', '根路径', '共享', '挂载', '缓存', '下载', '离线', '网盘', 'alist'],
    group: 'play',
  },
  {
    id: 'music',
    title: '音乐与音响',
    desc: '音乐曲库、在线搜索与榜单、平台歌单同步、离线下载、歌词播放台，以及 DLNA / 小爱与语音点歌。',
    path: '/guide/music',
    keywords: ['音乐', '听歌', '歌单', '网易云', 'qq音乐', 'qq 音乐', '酷狗', '酷我', '洛雪', 'lx', '下载', '离线', '歌词', '音响', 'dlna', '小爱', '语音', '输出'],
    group: 'play',
  },
  {
    id: 'ktv',
    title: 'KTV（客厅 K 歌）',
    desc: '大屏开房、手机扫码或自动发现遥控、点歌队列、原伴唱切换、弹幕与麦克风评分。',
    path: '/guide/ktv',
    keywords: ['ktv', 'k歌', 'k 歌', '唱歌', '开房', '点歌', '遥控', '原唱', '伴奏', '弹幕', '评分', '麦克风', '房间'],
    group: 'play',
  },
  {
    id: 'ai',
    title: 'AI 助手',
    desc: '内置对话助手：帮你找片、查片源健康、解释播放失败，可本地判断或接模型。',
    path: '/guide/ai',
    keywords: ['ai', '助手', '模型', 'llm', '对话', '聊天', 'key'],
    group: 'play',
  },
  {
    id: 'faq',
    title: '常见问题（FAQ）',
    desc: '安装、源失效、播放、片库等高频问题的汇总。',
    path: '/guide/faq',
    keywords: ['faq', '常见', '问题', '为什么', '失败', '错误', '报错'],
    group: 'maint',
  },
  {
    id: 'network',
    title: '网络与加速',
    desc: '代理、DNS、GitHub 加速与播放网络排查。',
    path: '/guide/network',
    keywords: ['网络', '代理', 'dns', '加速', 'github', '连不上', '超时'],
    group: 'maint',
  },
  {
    id: 'storage',
    title: '缓存与存储',
    desc: '视频离线缓存、弹幕缓存、本机缓存，以及缓存配额、缓存位置与清理。',
    path: '/guide/storage',
    keywords: ['存储', '空间', '配额', '磁盘', '清理', '缓存位置', '缓存配额', '本机缓存', '弹幕缓存'],
    group: 'maint',
  },
  {
    id: 'upgrade',
    title: '在线更新与失败处理',
    desc: '应用/插件更新、检查更新失败与版本说明。',
    path: '/guide/upgrade',
    keywords: ['在线更新', '更新失败', '升级', '版本', '检查更新'],
    group: 'maint',
  },
  {
    id: 'update-backup',
    title: '更新 / 备份 / 撤回',
    desc: '检查更新、WebDAV 备份，以及导入前的配置快照怎么撤回。',
    path: '/guide/backup',
    keywords: ['更新', '升级', '备份', '恢复', '撤回', '快照', 'webdav'],
    group: 'maint',
  },
  {
    id: 'automation',
    title: '脚本与 AI 操作（MCP）',
    desc: 'PC / TV 内置 MCP 服务：查页面状态、执行脚本、截图与自动化排障。',
    path: '/guide/automation',
    keywords: ['mcp', '脚本', '自动化', '控制', '远程调试', 'json-rpc', 'ai 操作'],
    group: 'maint',
  },
]

export const GUIDE_SHELL_LABEL: Record<Shell, string> = {
  tv: 'TV / 投影仪',
  tauri: 'Windows',
  ios: 'iPhone / iPad',
  fpk: '飞牛 fnOS',
  web: 'Web',
}

export function guideShellLabel(shell: Shell, mac = isMacDesktopOs()): string {
  if (shell === 'tauri') return mac ? 'macOS' : 'Windows'
  return GUIDE_SHELL_LABEL[shell] || 'Web'
}

/**
 * 分类胶囊下的主题。
 * 「开始使用」按当前端展示对应端安装指南 + 公共「导入源包 / 多仓」，
 * 不混入其它端安装文档，也不重复放「快速开始」「FAQ」。
 * 「插件」只展示本机插件；其它分类继续用主题表过滤。
 */
export function guideTopicsForGroup(group: GuideGroupId, shell: Shell, mac = isMacDesktopOs()): GuideTopic[] {
  if (group === 'start') {
    const install = guideTopicById(guideInstallTopicId(shell, mac))
    const sourcePack = guideTopicById('source-pack')
    return [install, sourcePack].filter((t): t is GuideTopic => !!t)
  }
  return GUIDE_TOPICS.filter((t) => t.group === group)
}

/** 「全部」按胶囊分类顺序稳定展示，避免某条主题插错位置后列表顺序漂移。 */
export function allGuideTopics(): GuideTopic[] {
  return GUIDE_GROUPS.flatMap((g) => GUIDE_TOPICS.filter((t) => t.group === g.id))
}

/** 按关键词找主题：先精确命中关键词，再退回包含匹配，最后退回标题/描述包含。 */
export function findGuideTopic(query: string): GuideTopic | null {
  const q = query.trim().toLowerCase()
  if (!q) return null
  const exact = GUIDE_TOPICS.find((t) => t.keywords.includes(q))
  if (exact) return exact
  const byKey = GUIDE_TOPICS.find((t) => t.keywords.some((k) => q.includes(k) || k.includes(q)))
  if (byKey) return byKey
  return (
    GUIDE_TOPICS.find(
      (t) => t.title.toLowerCase().includes(q) || t.desc.toLowerCase().includes(q),
    ) ?? null
  )
}

export function guideTopicById(id: string): GuideTopic | null {
  return GUIDE_TOPICS.find((t) => t.id === id) ?? null
}

export function guideGroupLabel(id: GuideTopic['group']): string {
  return GUIDE_GROUPS.find((g) => g.id === id)?.label ?? ''
}