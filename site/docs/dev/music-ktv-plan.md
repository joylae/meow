# 音乐与 KTV 落地方案（音乐 → KTV 两阶段）

> 状态：**已实现并随音乐模块交付**（最后核对 2026-12-31）；分支 `feat/yinyue-m0cw`。
> 用户向玩法见 [音乐与音响](/guide/music) 与 [KTV（客厅 K 歌）](/guide/ktv)。
> 定位：这是音乐与 KTV 功能的**总设计方案与实施索引**；下文保留最初的分期方案与接口设计，实际的接口、数据文件与偏差以本节和代码为准。
>
> **当前落地范围（摘要）**：音乐页（曲库 / 在线 / 榜单 / 歌单 / KTV / 来源与设置）、复用影视片库的本地与 NAS / 网盘音乐目录、网易云 / QQ 音乐 / 酷狗 / 酷我内置解析与洛雪源并发（带健康统计与连续失败自动冷却）、QQ 音乐公开榜单、网易云与 QQ 音乐账号个人歌单同步（扫码 / Cookie）、公开链接与 TXT / M3U 歌单导入导出和重命名 / 排序、在线搜索历史与基于收藏 / 播放的推荐、曲库歌手 / 专辑聚合 / 排序 / 多选批量操作与体检清理、单曲 / 批量离线下载（暂停 / 继续 / 重试 / 取消 / 配额自动清理、同曲离线优先）、播放台歌词（逐字、翻译、点击跳转、全屏、重试、编辑）/ 队列 / 热评、睡眠定时 / 倍速 / 在线音质偏好、DLNA / UPnP 与小爱音箱输出（兼容转码 MP3 支持本地与在线）及小爱语音点歌、可选麦动 Muse 点歌机曲库、KTV 房间模式（大屏开房、手机扫码 / 局域网发现遥控、队列、原伴唱、弹幕、WebAudio 麦克风娱乐评分与混响）。
>
> **与最初方案的偏差 / 未做**：① KTV 麦克风评分与混响已用浏览器 WebAudio 做娱乐版（非专业声卡级）；② 在线无分轨曲目用声道去人声模拟伴唱；③ Demucs AI 人声分离、耳返 / 录音分享、PC / iOS 系统级后台与锁屏控制仍未做；④ TV 无共享后端时要连接同一后端开房（不依赖额外的 TV 原生局域网房间桥）；⑤ 公网多用户隔离 / 每用户歌单作用域仍未做，同一后端共享一份音乐状态。
>
> 相关文档：[端与尺寸适配](./device-adaptive.md)、[片库与离线缓存](./library-cache.md)、
> [本地目录片库与目录树](./library-local-browse.md)、[播放与转码](./playback.md)、
> [源运行时矩阵](./source-runtimes.md)、[配置系统](./config-system.md)、
> [数据与状态](./data-state.md)、[公网部署与访问控制](./public-deployment.md)、
> [fnOS 网关身份接入](./fnos-gateway-auth.md)、[TV 接入](./tv-integration.md)、
> [iOS 运行时](./ios-runtime.md)。

---

## 0. 结论先行

| 决策项 | 结论 |
|---|---|
| 是否分两步 | **是。先音乐 M1–M4，再 KTV K1–K4。** 音乐先产出共享底座：`MusicTrack`、曲库扫描、歌词、队列、播放器、在线源适配；KTV 只增加「房间 / 大屏 / 手机遥控 / 原伴唱」场景层。 |
| 新增插件/原生运行时 | **核心链路不需要。** 复用现有 Web 前端 + JVM 宿主 + 现有 Node/drpy 运行时 + 现有片库/缓存 + 各端壳（Tauri / TV WebView + ExoPlayer / WKWebView / fnOS）。 |
| 需报备的载荷改动 | **支持洛雪（LX）源需要扩展 `drpy` Node 载荷**：`server/drpy` 增加 LX 兼容引擎，同步更新 `deploy/payloads/drpy.json` 与 `server/plugin-manifests/drpy.manifest.json` 版本。不新增独立运行时。 |
| KTV 的额外原生改动 | **仅 TV 本机独立房间**（无共享后端）需要在 TV 壳补一个受限的局域网 KTV 房间桥，让手机能扫码连电视；这不是新运行时。有共享后端（PC / Docker / fnOS）时不需要。 |
| 本次不做的能力 | KTV 麦克风采集、混响/耳返、评分；Demucs AI 人声分离；PC/iOS 系统级后台播放与锁屏控制。分别需要新增原生音频能力或 Python/模型运行时，后续单独报备。 |
| 上游参考原则 | **参考设计，不复制受限代码。** 上游许可证不一（Apache-2.0 / MIT / GPL-3.0 / AGPL-3.0 / 无授权文件均有）；详见 §3 对照表与合规说明。 |

---

## 1. 范围、目标与用户旅程

### 1.1 目标

**阶段一：音乐**
- 在 Web / PC / TV / iOS / fnOS 统一提供「音乐」入口、音乐库、搜索、播放、歌词、队列、歌单、收藏、历史、下载/缓存。
- 曲库来源复用现有片库能力：本机/授权目录、SMB/WebDAV、网盘等；扫描和播放不破坏现有视频片库。
- 支持导入洛雪（LX）自定义源，实现在线搜歌、取播放地址、取歌词/封面；无 Node 运行时/无网络时本地音乐照常可用并明确提示。
- 支持多端共享同一份曲库与歌单；**个人音乐播放控制默认每端独立，不做隐式跨端同步**。

**阶段二：KTV**
- 把 KTV 做成音乐底座上的「房间模式」：TV/大屏播放端 + 手机扫码遥控 + 管理端；支持队列、置顶、切歌、重唱、暂停、进度、音量、原唱/伴唱。
- 曲库复用音乐扫描并扩展 KTV 元数据（MV、歌手、分类、语种、分轨/双音轨、歌词）；支持多房间与权限控制。
- 支持多种部署拓扑：共享后端房间（推荐）、TV 本机房间、单机演示。
- KTV 操作跨端可见、可恢复、有降级；手机不是必需遥控器，TV 遥控器仍可完成基本操作。

### 1.2 典型用户旅程

**音乐**
1. 设置 → 音乐来源 → 选择本地/NAS/网盘目录（四端目录树）→ 保存并扫描。
2. 音乐页搜歌或浏览歌手/专辑 → 点歌 → 全局迷你播放条出现 → 进入 Now Playing 看歌词/队列。
3. 设置/音乐页导入 LX 源 → 在线搜索 → 点歌解析播放 → 离线下载到缓存。
4. 收藏/加入歌单；下次打开各端看到同一份曲库与歌单；本机播放停在暂停态，不自动抢播。

**KTV**
1. TV 进入 KTV → 创建房间 → 大屏显示当前歌曲/队列/二维码；也可在设置里指定共享后端作为房间宿主。
2. 手机扫码 → 打开 `/ktv/remote` → 配对进入房间 → 搜歌/点歌/顶歌/切歌/原伴唱/暂停。
3. TV 播放端实际播放并回报进度；手机操作在 TV 大屏出现提示（如「已点《xx》」「已切换伴奏」）。
4. 手机断线重连恢复；TV 断开后房间短暂保留等待重连；结束后关闭房间/二维码失效。

### 1.3 非目标（明确不做或后续单独做）

- 不在本次做 KTV 麦克风拾音、混响、耳返、声卡、评分、录音分享。
- 不在本次接入 Demucs/AI 人声分离；单混音轨道歌曲不强行提供「伴奏」。
- 不内置任何盗版源地址或破解接口；LX 源由用户自行导入、自行承担来源合规责任。
- 不新增数据库（SQLite/MySQL）或独立 KTV 服务进程；MVP 基于现有 JVM 宿主 + JSON/文件存储。
- 不做 PC/iOS 系统级媒体键、锁屏封面/后台常驻播放；浏览器/WebView 生命周期内可播，后续原生增强单独立项。
- 不把视频 `vod` 模型改造成音乐模型，避免破坏现有影视链路。

---

## 2. 总体架构与里程碑

### 2.1 分层结构

```
┌────────────────────────────────────────────────────────────┐
│ 共享 Web 前端 (client/apps/web)                            │
│  音乐页 / Now Playing / 迷你播放条 / 歌词 / 歌单 / 下载     │
│  KTV 大屏 / KTV 手机遥控页 / 房间队列 / 二维码             │
└───────────────┬──────────────────────────────┬─────────────┘
                │ /api/music/* /api/ktv/*      │ 同源静态/WS/SSE
┌───────────────▼──────────────────────────────▼─────────────┐
│ JVM 宿主 (server/host，五端共用同一份代码)                 │
│  MusicRoutes / KtvRoutes / MusicLibrary / KtvRoomService   │
│  数据目录 DataPaths：music-library.json / music-state.json │
│  music-cache/ / ktv-rooms.json / ktv-songbook.json         │
└───────┬───────────────────────┬───────────────────┬────────┘
        │                       │                   │
┌───────▼────────┐    ┌─────────▼─────────┐  ┌──────▼─────────┐
│ 现有片库/缓存   │    │ drpy Node 载荷     │  │ 媒体播放        │
│ Library/       │    │ lx-engine (LX shim │  │ Web <audio>/   │
│ CacheRoutes    │    │ + 平台搜索适配)    │  │ <video>；TV    │
│ Range/断点续传 │    │ server/drpy        │  │ ExoPlayer 桥   │
└────────────────┘    └───────────────────┘  └────────────────┘
```

- **音乐与 KTV 共用**：媒体模型/曲库扫描、歌词解析、队列状态机、在线源适配、缓存/下载。
- **KTV 额外增加**：房间服务、房间同步协议、二维码配对、TV 大屏布局、手机遥控页、原伴唱切换。
- **宿主唯一权威**：队列、歌本、房间设置由宿主维护；TV 播放端只回报实际播放状态（见 §8.2）。

### 2.2 里程碑与阶段门禁

| 里程碑 | 内容 | 完成门禁 |
|---|---|---|
| **M1** | 音乐数据模型、来源配置、扫描、宿主 API、存储 | 宿主接口冒烟通过；本地/NAS 曲库可扫可查；视频片库回归不坏 |
| **M2** | 音乐页、迷你播放条、Now Playing、歌词、队列、收藏/历史/歌单 | Web/PC/TV 可播放本地音乐、切歌、歌词同步、进度恢复 |
| **M3** | `drpy` LX 载荷适配 + 在线搜索/取链/歌词 + 下载缓存 | `.77` TV 本机装 Node 后可在线搜索播放；无 Node 有结构化降级；载荷校验通过 |
| **M4** | 多端打磨：TV 遥控焦点、移动竖屏、低内核兼容、设置项 | `.77` + 手机视口验收；TV 页面改动追加 `.88` 投影仪验收 |
| **K1** | 房间服务、二维码/房间码配对、TV KTV 大屏、手机 `/ktv/remote`、同步协议 | TV + 手机同房间点歌/切歌/暂停同步；断线恢复；TV 操作有可见提示 |
| **K2** | KTV 歌本：MV/音频扫描、歌手/分类/语种、歌词、歌单、清理 | 歌本可搜索可点歌；重复/孤儿清理可用；大库扫描不卡死 |
| **K3** | 原唱/伴唱：分轨文件优先、TV 双音轨 ExoPlayer、后端 ffmpeg 降级 | TV 双音轨可切换且不中断；不支持端明确提示、不假切换 |
| **K4** | 管理/权限/多房间/安全、低内核 `.88`、全量回归与文档回填 | 公网/局域网边界验证通过；`.77` 全链路；`.88` 验收；文档与实现一致 |

> 阶段之间不要求等 K1 才动 KTV 相关预留；但音乐阶段必须先跑通并验收，KTV 不反向阻塞音乐交付。

---

## 3. 上游参考与借鉴对照（定位问题用）

参考源码已克隆到主工作区 `research/upstream/`（**gitignore，仅调研用，不是运行时依赖**）。下表记录调研时 commit、许可证、借鉴点与对应到 Meow 的落点；后续排查问题时可先回到对应上游文件核对行为。

> 合规提醒：GPL/AGPL/无授权文件仓库的代码**不得复制进 Meow**；即使 Apache-2.0/MIT 也只做思路借鉴，确有代码片段引入时必须保留版权/许可声明。上游行为会变，定位时以表内 commit 为准。

### 3.1 音乐上游

| 上游 | Commit / 许可证 | 借鉴点与关键路径 | 在 Meow 的落点 / 排查用途 |
|---|---|---|---|
| **LenoMusic**（[cheng8214/LenoMusic](https://github.com/cheng8214/LenoMusic)） | `d208d76` / Apache-2.0 | 完整音乐生命周期：多源搜索、Range 分片下载/断点续传/边下边播、歌词 `.lrc/.lrcx`、歌单导入匹配评分、本地库查重/音质升级/模板整理；源插件独立源包 + manifest/sha256 自更新。关键：`docs/音源插件化设计.md`、`lib/core/match_score.leno`、`lib/core/dl_engine.leno`、`lib/library/library.leno`、`lib/playback/player.leno` | 歌单匹配评分口径（§6.5）、下载/断点续传与缓存策略（§6.6）、本地库元数据/清理（§5.2）；排查匹配分数、下载重试、缓存文件布局时对照 |
| **lx-music-desktop**（[lyswhut/lx-music-desktop](https://github.com/lyswhut/lx-music-desktop)） | `84b4638` / Apache-2.0 | 统一音乐 facade：`src/renderer/core/music/{index,online,local,download}.ts`；自定义源协议/类型：`src/common/types/user_api.d.ts`、`src/main/modules/userApi`；桌面歌词窗、同步服务 | LX 兼容层协议参考（§7）；排查 `lx.on/lx.send/musicUrl/lyric/pic` 行为、自定义源启动失败时对照；不引入 Electron 代码 |
| **lx-music-mobile**（[lyswhut/lx-music-mobile](https://github.com/lyswhut/lx-music-mobile)） | `c7ea485` / Apache-2.0 | 移动端播放队列/歌词/本地音乐交互与 React Native 播放封装思路 | 手机端音乐 Now Playing / 队列交互参考；不复制其 RN 播放器（Meow 用 Web 音频 + 可用时原生增强） |
| **MusicFreeDesktop**（[maotoumao/MusicFreeDesktop](https://github.com/maotoumao/MusicFreeDesktop)） | `8d77826` / AGPL-3.0 | 插件化音乐源（搜索/播放/歌词/评论/榜单/歌单/音质）、pluginHost、runtimePool、HTTP executor、cookie/storage、本地音乐、下载管理、音效/主题包 | 插件能力声明/隔离思路与本地音乐管理参考（§6/§7）；**AGPL，禁止复制代码**；排查插件权限/运行时隔离设计时对照 |
| **YesPlayMusic**（[qier222/YesPlayMusic](https://github.com/qier222/YesPlayMusic)） | `c6bd9bc` / GPL-3.0 | 新版 Go/MyGo 架构；插件 `plugin.json` 权限/能力声明 + QuickJS 隔离；Now Playing 聚合歌词/队列/相似歌曲/评论；gapless/ReplayGain/EQ/睡眠定时/系统媒体集成 | 音乐/歌词/队列信息架构、插件权限声明参考（§6/§7/§13）；**GPL，禁止复制代码**；排查权限模型/Now Playing 布局时对照 |
| **navidrome**（[navidrome/navidrome](https://github.com/navidrome/navidrome)） | `3e8a534` / GPL-3.0 | 服务端大曲库扫描、元数据/歌词优先级、转码、多用户、Subsonic API | 服务端扫描/元数据回退/转码分层参考（§5.2/§6.3）；**GPL，禁止复制代码**；排查元数据优先级/扫描性能时对照 |
| **feishin**（[jeffvli/feishin](https://github.com/jeffvli/feishin)） | `a221aa8` / GPL-3.0 | Navidrome/Jellyfin 客户端；MPV/Web 双播放后端、scrobble、同步/非同步歌词、智能歌单 | 歌词同步展示、队列/播放器分层参考（§6.3/§6.4）；**GPL，禁止复制代码**；排查歌词滚动不同步时对照 |

### 3.2 KTV 上游

| 上游 | Commit / 许可证 | 借鉴点与关键路径 | 在 Meow 的落点 / 排查用途 |
|---|---|---|---|
| **junyao-ktv（骏耀 K 歌）**（[ma303973022/junyao-ktv](https://github.com/ma303973022/junyao-ktv)） | `1b0981f` / MIT | 局域网 K 歌一套服务端：TV 大屏 `/tv`、手机遥控 `/m`、管理后台 `/admin`；二维码扫码点歌、队列、切歌/遥控/音量、原唱/伴唱**双音轨按需提取**、HLS/硬件转码、本地+网盘混合曲库、孤儿清理、文件名智能解析 | KTV 拓扑与服务端职责（§8.3）、TV/手机/管理三端交互（§8.6/§8.7）、双音轨切换（§8.8）；排查扫码加入/队列/双音轨/转码问题时对照 README、`app/`、`cmd/` |
| **NAS-KTV**（[fengmuxi/NAS-KTV](https://github.com/fengmuxi/NAS-KTV)） | `94ba887` / MIT | 飞牛 NAS 家庭 KTV：Admin Web + Android TV（Tauri 2）+ 手机 H5 三端；房间码、设备授权、多房间隔离、SQLite/WebSocket/JWT；Demucs 人声分离；TV WebView 播放。关键：`ARCHITECTURE.md`、`packages/backend`、`packages/mobile-h5`、`packages/tv-app`、`packages/separator` | 多房间/设备授权/PIN（§8.4）、共享后端模式（§8.3）、手机 H5 点歌（§8.7）、WebSocket 同步（§8.2）；排查授权/房间隔离/多房间时对照；Demucs 仅作后续可选参考 |
| **home-ktv-system（HomeKTV）**（[ShaoLongFei/home-ktv-system](https://github.com/ShaoLongFei/home-ktv-system)） | `68a1d3d` / **无根 LICENSE 文件**（按保留所有权利处理，仅概念参考，不复制代码） | Android TV libVLC 播放 KTV MV；手机扫码控制（点歌/顶歌/切歌/原伴唱/音量/历史）；Admin 后台；NAS 曲库索引；双音轨 KTV 模型与候选任务。关键：`docs/KTV-ARCHITECTURE.md`、`clients/android-tv`、`apps/`、`packages/` | 房间/队列/顶歌/播放历史模型（§8.2）、双音轨字段设计（§5.1/§8.8）、NAS 曲库索引（§8.5）；排查顶歌/队列/双音轨元数据时对照 |
| **maidong-ktv（麦动 KTV）**（[ktv668899/maidong-ktv](https://github.com/ktv668899/maidong-ktv)） | `0d055e6` / 自定义非商用许可（仅概念参考，不复制代码） | Android TV 原生 KTV：遥控器焦点/横屏布局、榜单/歌手/分类/本地歌本、搜索分页、点歌/批量点歌/队列置顶、下载断点续传/重试、IJK 播放与原伴唱切换、窗口/全屏播放状态一致、本地/U 盘扫描 | TV 焦点与横屏布局参考（§8.6、§10.3）、下载管理/库同步参考（§6.6/§8.5）；排查 TV 遥控焦点、原伴唱切换、下载续传时对照 `app/` |
| **KTVyrps**（[yrps111/KTVyrps](https://github.com/yrps111/KTVyrps)） | `77a98f5` / **无根 LICENSE 文件**（仅概念参考，不复制代码） | 基于 LX Music 开放 API 的局域网 KTV：酷我/QQ 在线搜歌 + LX 取源、Demucs、LRC/LXLRC 逐字歌词、手机 H5 点歌、Android TV Compose、UDP 自动发现、重唱/切歌。关键：`Back/kktv_server.py`、`Andriod/` | “LX 源 + KTV”组合验证（§7/§8.8）、逐字歌词体验（§6.4）、手机 H5 遥控布局参考；注意它依赖外部 LX 桌面端开放 API，Meow 改为内建 `drpy` 适配，不照搬该依赖 |
| **ktv-select_music-system**（[ihengshuai/ktv-select_music-system](https://github.com/ihengshuai/ktv-select_music-system)） | `5f9367c` / MIT | 传统 KTV 管理端 + 用户端、上机/房间/曲库维护、TypeORM/MySQL 模型 | 管理后台信息架构参考（§8.9）；MVP 不引入其数据库/后端栈 |
| **leeyoshinari-karaoke**（[leeyoshinari/karaoke](https://github.com/leeyoshinari/karaoke)） | `29e1fc4` / GPL-3.0 | 轻量 Flask 家庭 KTV：队列、静态页面、简单播放控制 | 最小可用队列/页面交互参考；**GPL，禁止复制代码**；不以其作为架构主参考 |
| **pikaraoke**（[vicwomg/pikaraoke](https://github.com/vicwomg/pikaraoke)） | `6d67048` / **无根 LICENSE 文件**（仅概念参考） | 轻量点歌队列、手机控制、基于 YouTube | 仅参考极简点歌队列交互；与本地/NAS 曲库方向不一致，不作为主参考 |

### 3.3 按问题定位上游（排障索引）

| 症状/问题 | 先看的上游 | 先查 Meow 位置 |
|---|---|---|
| LX 源导入后搜索/取链失败 | `lx-music-desktop` 的 `user_api.d.ts` 与 `userApi`；`KTVyrps/Back/kktv_server.py` 的 LX 调用 | `server/drpy/lx-*.js`、宿主 `MusicRoutes` 的 `online/*`、宿主日志 `[lx]` |
| 歌单导入匹配分数不对、同分误选 | `LenoMusic` 的 `match_score.leno` 与文档 | `MusicPlaylistMatcher` 及其单测 |
| 下载中断/缓存清理异常 | `LenoMusic` 的 `dl_engine.leno`、`maidong-ktv` 下载管理 | `MusicDownload`/`CacheRoutes` 复用层、`music-cache/` |
| KTV 二维码加入/手机遥控异常 | `junyao-ktv`（`/m`）、`NAS-KTV` mobile-h5、`home-ktv-system` controller | `/ktv/remote` 页面、`KtvRoutes` 配对接口、TV LAN 房间桥 |
| 多房间/授权/房间码模型 | `NAS-KTV` 的 `ARCHITECTURE.md` 与 backend | `KtvRoomService`、房间票据/权限实现 |
| 顶歌/切歌/队列顺序/播放历史 | `home-ktv-system`、`maidong-ktv` | `KtvRoomService` 命令与队列状态机单测 |
| 原唱/伴唱切换不生效 | `junyao-ktv` 双音轨提取、`home-ktv-system` 双音轨模型、`maidong-ktv` 播放切换 | TV `TvBridge`/`EmbedPlayerHost` 音轨扩展、宿主 ffmpeg 分支、`KtvTrackMeta` |
| TV 焦点/横屏布局/低内核异常 | `maidong-ktv` 的 `app/`；仓库内 `device-adaptive.md` | `KtvPlayerView.vue`、`KtvRemoteView.vue`、TV `.77`/`.88` |
| 逐字歌词/双语歌词 | `KTVyrps` 歌词处理、`feishin`/`YesPlayMusic` 歌词组件 | `music/lyrics.ts`、`LyricView.vue` 及单测 |
| 曲库扫描命名/重复/孤儿清理 | `junyao-ktv` 曲库管理、`home-ktv-system` NAS 索引 | `MusicLibrary` / `KtvSongbook` 扫描器与清理工具 |

---

## 4. 现状、可复用能力与仓库红线

### 4.1 可复用的既有能力

| 能力 | 代码落点 | 本方案怎么用 |
|---|---|---|
| 单套 Web 前端 | `client/apps/web` | 音乐页、Now Playing、KTV 大屏、手机遥控页共用一套 Vue 工程 |
| 共享 JVM 宿主 | `server/host`（`routes/`、`core/`） | 新增 `MusicRoutes` / `KtvRoutes` / `MusicLibrary` / `KtvRoomService`；五端共用 |
| 显式路由表 | `ApiServer.java` 的 `call()` 路由入口 | 所有新端点必须先注册显式路由，不能落到 `/api/{site}/{action}` 站点分派 |
| 数据目录 | `DataPaths` | 音乐/KTV 全部状态文件走 `DataPaths`，禁止相对路径；不在静态块提前读配置 |
| 片库与目录选择 | `Library.java`、`LibraryRoutes.java`、`LibraryAddDialog.vue` | 复用目录授权/根列表/四端目录树；音乐来源独立配置，不污染 `library.json` |
| 缓存/Range | `CacheRoutes.java`、`library-cache.md` | 音频/MV 流式播放复用 Range/代理/断点续传规则；不整文件读入内存 |
| 源运行时 | `server/drpy`、`drpyRuntimeAddr()`、`deploy/payloads/drpy.json` | LX 源适配放这里，走现有宿主→drpy HTTP 通道 |
| 原生播放 | TV `EmbedPlayerHost` / `NativePlayerActivity` / `TvBridge` | KTV MV/双音轨走 ExoPlayer；音频先走 Web `<audio>` |
| 端/设备判据 | `compat/{shell,deviceProfile,inputModality,deviceForm}.ts` | 布局/焦点/遥控器判断全部复用，不新增宽度/UA 判断 |
| 诊断/日志 | `DiagnosticsView.vue`、`LogRoutes.java` | 增加音乐/洛雪/KTV 状态与日志前缀，不泄密 |

### 4.2 各端形态与硬约束

| 端 | 形态/宿主 | 本地来源 | 在线 LX 源 | 音乐播放 | KTV 角色 |
|---|---|---|---|---|---|
| Web / Docker | 浏览器 + 容器内 host | 容器挂载目录 | 后端 Node/drpy | 浏览器 `<audio>`（需用户手势） | 手机遥控 / Web 大屏 / 共享后端房间宿主 |
| Windows / macOS PC | Tauri + 本机 host/插件 | 系统目录选择器 + 本机盘 | 本机 Node/drpy | WebView `<audio>` | 可当宿主 / 大屏 / 手机遥控 |
| Android TV（ARM64 / x86，含投影仪） | WebView + 本机网关 + ExoPlayer 桥 | `meowTv.listDirs` / SAF / 已授权目录 | 需端内 Node 运行时模块；无 Node 时降级 | `<audio>`；MV/双音轨走原生 ExoPlayer | 主要大屏播放端；本机独立房间需 TV 壳 LAN 房间桥 |
| iOS | WKWebView + 端内 host/Node/Python | 既有导入/文档目录能力 | 端内现有 Node 运行时 | `<audio>`；后台/锁屏后续原生 | 手机遥控 / 非主 TV 播放端 |
| fnOS | Web（fnOS 网关）+ meowd 代理 + host | 用户授权目录（`TRIM_DATA_ACCESSIBLE_PATHS`） | 宿主 Node/drpy | 浏览器播放 | 最适合共享后端房间宿主 |

### 4.3 仓库红线

- 端判据只用四层属性 + `compat/`；不新增 `innerWidth < N`、UA、`platform === 'tv'` 临时判断。
- TV 弹层 `Teleport to="body"`，焦点用 `data-tv-scope` / `data-tv-first`，初始焦点在渲染落地后设置；TV 返回键按既有协议。
- 投影仪 `.88` 是 **Android 9 / Chromium 66**：新页面/样式/脚本必须考虑旧内核兼容，不使用无兜底 `AbortSignal.timeout`、`:has()` 等新能力；发布前必须实机验收。
- TV 大字号用 `--fs-*` token，不写 `text-[Npx]`。
- TV 本机网关只绑回环，不能让手机直连整个 `ApiServer`；KTV LAN 入口必须单独受限白名单。
- 公网/反代场景不信任客户端伪造转发头；二维码 URL、WebSocket/SSE、配对与登录鉴权遵守 `public-deployment.md` / `fnos-gateway-auth.md`。
- 改 `server/host` 后编译并跑最小验证；改 `server/drpy` 后跑 `deploy/scripts/verify.ps1 -Fast`、drpy 测试并升 `drpy.manifest.json` 版本；客户端按版本判断插件更新，改了内容不升版本用户收不到。
- 不写死端口：前端后端基址统一走 `resolveBase()`，fnOS 网关/反代 URL 走既有 `baseUrlFor()` 逻辑，不能拼 `127.0.0.1:9979`。

---

## 5. 统一数据模型与存储

### 5.1 核心实体

```ts
type MusicSourceKind = 'local' | 'smb' | 'webdav' | 'pan' | 'online'

interface MusicTrack {
  id: string                 // 稳定 hash：sourceId + 相对路径/URL；扫描顺序变化不改变
  title: string
  artists: string[]
  album?: string
  durationMs?: number
  coverUrl?: string
  sourceKind: MusicSourceKind
  sourceId: string
  path?: string              // 本地相对路径/内部标识；不把宿主机绝对路径直接发手机
  url?: string
  quality?: { codec?: string; bitrate?: number; sampleRate?: number; lossless?: boolean }
  lyricsId?: string
  ktv?: KtvTrackMeta         // 可选；扫描到 MV/双音轨时填充
  addedAt: number
  updatedAt: number
}

interface MediaRef {
  path?: string
  url?: string
  mime?: string
}

interface KtvTrackMeta {
  mediaKind: 'audio' | 'mv'
  vocalMode?: 'separate' | 'dual-track' | 'mixed' | 'unknown'
  original?: MediaRef          // 分轨文件：原唱
  accompaniment?: MediaRef     // 分轨文件：伴奏
  audioTracks?: { index: number; label: string; language?: string }[] // 单文件多音轨
  language?: string
  genre?: string
  singerAvatar?: string
  manual?: boolean             // 用户手动标注，重扫不能覆盖
}

interface MusicQueueState {
  scope: 'personal' | 'room'
  items: string[]              // trackId 或 room entryId
  currentIndex: number
  repeat: 'off' | 'one' | 'all'
  shuffle: boolean
}

interface LyricDoc {
  trackId: string
  source: 'local' | 'embedded' | 'online' | 'manual'
  raw?: string
  lines: { timeMs: number; text: string; words?: { timeMs: number; text: string }[] }[]
  translation?: { timeMs: number; text: string }[]
  offsetMs: number
  updatedAt: number
}
```

- **不塞进视频 `vod` 模型**：视频 `site/vod_id/ep` 语义不适合音乐；另建 `MusicTrack`，只复用 `Library` 的目录/远程驱动与安全路径解析。
- **ID 稳定**：重扫不使收藏/歌单/队列失效；路径改动时用「文件名 + 大小 + 时长」指纹兜底匹配，不自动合并歧义项。
- **对外脱敏**：前端/手机接口只给 `trackId` 与相对/代理地址，不返回宿主机绝对路径和网盘凭据。

### 5.2 状态文件与生命周期（均在 `DataPaths` 数据目录）

| 文件/目录 | 内容 | 生命周期/约束 |
|---|---|---|
| `music-library.json` | 音乐来源配置、扫描根、上次扫描游标/时间、索引版本 | 与视频 `library.json` 分开；来源目录仍复用授权根列表；原子写 |
| `music-state.json` | 收藏、歌单、历史、个人队列快照 | 带 `schemaVersion`；坏 JSON 备份 `.bad` 不阻塞启动；公共部署按用户身份加 scope key |
| `music-cache/lyrics/`、`covers/`、`downloads/` | 歌词/封面缓存、离线下载 | 独立配额与 LRU 清理，不和视频缓存互相挤占；缓存失效可重建 |
| `ktv-rooms.json` | 未结束房间快照 | 默认 TTL 清理；只存权威状态与大媒体引用，不存 blob |
| `ktv-songbook.json` | 歌本扩展元数据（歌手/分类/语种/原伴唱映射/手动标注） | 可由音乐库重建；`manual` 字段重扫保留 |

- **写策略**：单进程内串行/加锁，临时文件 + 原子 rename；启动时容错加载，损坏文件不阻塞。
- **备份/迁移**：导出时包含来源配置（不含凭据）、歌单/收藏、KTV 歌本手动标注；凭据继续由现有账号中心管理。
- **MVP 不新增数据库**：保持五端打包简单；曲库超大（如 >5 万首）时再评估索引分片/SQLite，不提前引入。
- **多用户/多端 scope**：无鉴权本地部署为全局共享；启用公网/账号体系后，收藏/歌单/历史按用户 ID 隔离，房间按创建者/管理员权限隔离。

---

## 6. 阶段一：音乐（M1–M4）

### 6.1 后端接口（`server/host`）

新增 `routes/MusicRoutes.java` 与 `core/Music*.java`；所有路由在 `ApiServer.java` 显式路由表注册，先于 `/api/{site}/{action}` 分派。

| 方法/路径 | 说明 |
|---|---|
| `GET /api/music/sources`、`POST /api/music/sources`、`DELETE /api/music/sources` | 列出/新增/更新/删除音乐来源；本地/远程类型复用现有片库驱动 |
| `POST /api/music/scan`、`GET /api/music/scan/status`、`POST /api/music/scan/cancel` | 启动/查询/取消扫描（异步、进度、增量） |
| `GET /api/music/tracks?q=&source=&artist=&album=&page=&pageSize=` | 分页查询；默认分页上限；返回轻量字段 |
| `GET /api/music/track?id=` | 单曲详情（音质、可用音源、歌词状态、KTV 元数据） |
| `GET /api/music/stream?id=` | 音频流式代理；支持 Range；在线源先解析再代理/重定向 |
| `GET /api/music/lyrics?id=`、`POST /api/music/lyrics` | 读取本地/缓存歌词，手动导入/改偏移 |
| `GET/POST/PATCH/DELETE /api/music/playlists...` | 歌单 CRUD、加歌/移歌/排序、导入文本/M3U 歌单 |
| `GET/POST/DELETE /api/music/favorites` | 收藏（幂等） |
| `GET/POST /api/music/history` | 最近播放/播放进度（可选：记 `positionMs` 恢复） |
| `POST /api/music/online/search`、`resolve`、`lyric` | 洛雪源在线搜索/解析播放/取歌词；宿主转发 `drpy` `lx:` 引擎 |
| `GET/POST/DELETE /api/music/downloads...` | 离线下载任务、进度、重试、删除；复用断点续传 |
| `GET /api/music/diagnostics` | 来源/扫描/运行时/LX 源状态摘要（脱敏） |

**返回地址规则**：统一返回可由 `resolveBase()` 解析的 `streamUrl` 或带过期信息的 `externalUrl`；不返回写死端口的绝对基址；代理 URL 遵循 fnOS 网关/反代对外地址规则。

### 6.2 曲库扫描管线

1. **来源配置**：复用 `LibraryAddDialog.vue` 四端目录树/远程来源配置，标记用途（音乐/视频/两者）；扫描根按端真实可访问范围来。
2. **发现文件**：支持 `mp3 / flac / m4a / wav / ogg / opus / aac` 及 `.lrc / .lrcx`；KTV 阶段扩展 `mp4 / mkv / mov / ts`。
3. **元数据**：优先文件标签（标题/歌手/专辑/时长/封面/音轨数）；无标签库或解析失败回退文件名规则（`歌手 - 歌名` 等）；时长/大小异常不阻塞扫描。
4. **索引更新**：按 `mtime + size + 路径` 增量；删除标记「缺失」而非立刻清空歌单引用；提供手动清理孤儿。
5. **安全**：沿用 `Library.resolveLocal()` 的 `toRealPath()` 根内校验；拒绝 `../`、符号链接逃逸；手机/KTV 接口不暴露绝对路径。
6. **性能**：扫描在后台线程/任务运行，批量写索引，响应分页；不把整库塞进内存/单响应。

### 6.3 前端结构与交互（`client/apps/web`）

新增/修改：
- 入口：主导航加「音乐」（桌面/TV 主导航；手机底部 Tab 或「我的」页显著入口），复用现有布局组件与 `compat/` 判据。
- `views/MusicView.vue`：搜索、来源筛选（全部/本地/在线）、Tab（歌曲/歌手/专辑/歌单/下载）、分页列表、空态/扫描进度/错误重试。
- `views/MusicNowPlaying.vue`（或全屏浮层）：封面、曲名/歌手、进度/播放模式、队列抽屉、歌词区、音质/来源信息、更多菜单。
- `components/music/MusicMiniBar.vue`：App 外壳全局挂载，跨页不中断；可收起/展开，不遮挡底部 Tab。
- `components/music/LyricView.vue`：滚动歌词、逐字高亮（可用时）、翻译、偏移调节、点击跳转。
- `stores/music.ts`：播放状态、队列、当前曲目、来源、请求状态；歌词解析/队列 reducer 独立纯函数便于测试。
- `composables/useMusicPlayer.ts`：单例 `HTMLAudioElement` 播放引擎（首版不依赖复杂 Web Audio）；统一事件（play/pause/ended/error/timeupdate）与错误码。
- `api/music.ts`：接口封装与类型；所有 URL 走 `resolveBase()`。

**端差异与交互**：
- TV：方向键焦点、海报卡片无 hover 依赖、歌词偏移/进度条可遥控操作；返回键先收弹层再退；播放时避免后台定时器风暴。低内核 `.88` 不做 `:has()`/新 JS API 无兜底调用。
- 手机：竖屏 Now Playing、触控目标够大；迷你条不挡底部导航；系统浏览器后台播放能力因端而异，不承诺锁屏常驻。
- PC/Web：桌面布局可双栏（列表 + Now Playing），但保持与 TV 一致的数据/队列逻辑。

**播放/格式降级**：
- 浏览器/WebView 原生支持范围内直接播放（mp3/flac/m4a/wav/ogg/opus 因 WebView 内核略有差异）。
- 不支持格式或网络流异常：返回明确错误码；后端有 ffmpeg 插件时可转码/转封装兜底（PC/Docker/fnOS 优先），TV 无 ffmpeg 时提示格式不支持，不假装成功。
- 自动播放策略：首次播放由用户触发；恢复会话默认暂停，不抢播。

### 6.4 歌词

- 优先级：手动导入/内嵌标签 → 本地同名 `.lrc`/`.lrcx` → 在线歌词（LX 适配）→ 仅原文展示。
- 支持：标准 LRC 时间戳、逐字扩展（LRCX/逐字标签按可用字段解析）、翻译第二行、整体偏移 ±ms；解析失败保留原文，不白屏。
- 时钟以播放器 `currentTime` 为准，拖进度重算当前行；不自己用定时器累加时间。
- 缓存按 `trackId + hash` 存 `music-cache/lyrics/`；在线歌词失败不覆盖已有本地歌词。
- 测试覆盖：空歌词、乱序时间戳、重复时间戳、负偏移、无时间标签、逐字部分缺失、翻译错位。

### 6.5 歌单导入与匹配评分

- 支持粘贴/导入：纯文本「歌名 - 歌手」、M3U/M3U8、Meow 歌单导出文件；后续再评估公开歌单网页导入（不存账号凭据）。
- 匹配评分（借鉴 LenoMusic，具体权重实现时校准并写单测）：歌名 60 / 歌手 30 / 专辑 10 + 时长/版本关键词（Live/伴奏/Remix 等）加减分；**≥85 自动匹配，70–84 待人工确认，<50 丢弃，同分不自动选第一条，无歌手最高 69**。
- 界面显示每首匹配理由与候选，允许改选/跳过；导入结果保存为歌单，不改原曲库。

### 6.6 下载与缓存

- 下载任务：队列化、并发上限、分片/Range、断点续传、重试上限、进度回报、删除/清缓存；文件落 `music-cache/downloads/`，元数据记录对应的 `sourceId/url/trackId`。
- 缓存上限/配额可配置；LRU 清理不删正在播放文件；空间不足提前报错并停止任务。
- 在线音频播放优先流式代理 + Range，不为了播放先下载整首；下载用于离线/弱网。
- 不在日志/错误中输出带签名的完整音频 URL 或 Cookie。

---

## 7. 洛雪（LX）源适配（M3，需改 `drpy` 载荷）

### 7.1 分层与协议

```
前端 POST /api/music/online/search | resolve | lyric
  ↓
JVM 宿主 MusicRoutes（鉴权、参数校验、缓存、超时、结果归一化）
  ↓ X-DRPY-Api: lx:<sourceId>，X-DRPY-Ext: ...
drpy Node 载荷（server/drpy）
  ├─ lx-engine.js / lx-host.js：调度与路由（api 前缀 `lx:`）
  ├─ LxSourceHost：在 Worker/vm 隔离上下文加载用户导入的 LX 自定义源 .js
  ├─ lx shim：currentScriptInfo / EVENT_NAMES / on / send / request / utils / env
  ├─ 平台搜索与元数据适配（公开接口，按平台逐个实现）
  └─ 统一输出：{ code, tracks, url, lyric, pic, error }
```

- **LX 脚本职责**：兼容常见自定义源写法——启动后 `lx.send(EVENT_NAMES.inited, { sources })` 声明各平台支持的 `musicUrl` / `lyric` / `pic` 动作；`lx.on(EVENT_NAMES.request, ...)` 按 `{ source, action, info }` 返回结果。脚本负责取链/歌词/封面，**平台搜索与榜单由适配层内置**，不要求用户另装 LX 桌面端开放 API（与 KTVyrps 的外挂方式不同）。
- **不照搬 LX 源码**：按协议兼容重写精简 shim；不引入 Electron / React Native 依赖。
- **失败降级**：某源不声明某动作或解析失败时回退内置可用源/提示换源；多源结果去重按平台+曲目 ID；错误结构化返回前端。

### 7.2 运行时矩阵

| 场景 | 行为 |
|---|---|
| PC / Docker / fnOS / iOS（现有 Node 运行时可用） | 正常在线搜索/取链/歌词 |
| TV 已安装 Node 运行时模块（`.77` 已就绪） | 正常在线搜索/取链/歌词 |
| TV 只有 QuickJS / x86 无 Node | **不走 QuickJS**；返回 `lx_runtime_unavailable`，设置页给出安装 Node 运行时模块指引；本地音乐照常 |
| 网络不可用 / 全部源失败 | 本地音乐、缓存下载、本地歌词照常；在线区空态+重试+换源提示 |

> **载荷改动报备**：新增 `server/drpy/lx-*.js` 并在 `server/drpy/server.js` 增加 `lx:` 分派；同步更新 `deploy/payloads/drpy.json` 的 `required` / `tvRequired`（涉及对比项则更新 `tvCompare`），按规则升级 `server/plugin-manifests/drpy.manifest.json` 版本；运行 `deploy/scripts/verify.ps1 -Fast` 与 drpy 测试。不新增独立插件或原生运行时。

### 7.3 安全、限额与可观测性

- 第三方脚本只在 Worker/vm 隔离上下文执行：单次调用超时（建议 8–10 秒，可配）、响应体大小上限、并发队列上限；禁止 `child_process`、任意文件系统/环境变量访问；仅暴露 `lx` 白名单 API 与受控 HTTP。
- **SSRF 防护**：源请求不得访问本机回环/内网元数据地址（如 `127.0.0.1`、`169.254.169.254` 等），除非明确列入本地允许场景；重定向逐跳校验；禁止把宿主凭据带入第三方 URL。
- 源脚本导入需要用户确认，展示源文件名/声明平台/动作；默认不启用未知源；错误与日志脱敏（隐藏 Cookie、Token、完整查询串）。
- 缓存：搜索短缓存（分钟级）；播放地址带过期时间，失效自动重新解析；不长期缓存直链。
- 日志前缀：`[music]`、`[lx]`，包含 trackId/sourceId/耗时/错误码，不含敏感内容；`/api/music/diagnostics` 汇总 Node/drpy 可用性、源状态、失败计数。

### 7.4 错误码约定（前后端统一）

| code | 含义 | 前端行为 |
|---|---|---|
| `lx_runtime_unavailable` | 无 Node/drpy 运行时 | 提示安装 Node 运行时，切换本地库 |
| `lx_source_missing` | 未导入/源未启用 | 引导导入源 |
| `lx_source_failed` | 源解析失败/超时 | 提示换源/重试，不卡队列 |
| `lx_invalid_resolve` | 返回地址非法/过期 | 重新解析一次，再失败回退/跳过 |
| `music_track_missing` | 本地文件丢失/在线下架 | 标记失效，跳过下一首并提示 |

---

## 8. 阶段二：KTV（K1–K4）

### 8.1 定位

KTV 是音乐底座上的「房间模式」：复用音乐曲库/歌词/队列/源适配；新增房间、播放端、控制端、原伴唱。个人音乐播放与 KTV 房间状态互相独立，加入房间不修改个人播放队列；房间歌单可另存为普通歌单。

### 8.2 房间模型与同步协议

```ts
interface KtvRoom {
  id: string
  name: string
  revision: number                    // 每次状态变化递增
  status: 'open' | 'playing' | 'paused' | 'closed'
  hostDeviceId?: string               // 当前 TV/PC 播放端
  queue: KtvQueueEntry[]              // pending 队列
  current?: KtvQueueEntry
  playback: {
    state: 'idle' | 'playing' | 'paused' | 'ended'
    positionMs: number
    durationMs?: number
    anchorAt: number                  // 锚点时间戳，手机端据此估算进度
    vocalMode: 'original' | 'accompaniment'
    volume?: number
  }
  maxQueue: number                    // 默认 50
  createdAt: number
  expiresAt: number
}

interface KtvQueueEntry {
  id: string
  trackId: string
  title: string
  artists: string[]
  singer?: string                     // 点歌人昵称
  priority: 'normal' | 'top'
  requestedBy: string                 // 会话短 ID，不暴露 open_id/token
  addedAt: number
  state: 'pending' | 'playing' | 'done' | 'failed'
}
```

**同步传输**：
- 先确认现有宿主 HTTP 服务能否直接提供 WebSocket。若不能或为了兼容旧内核/代理，**首选 SSE 快照/增量 + POST 命令**（`GET /api/ktv/rooms/{id}/events` + `POST /command`），所有端稳定；WS 作为可选升级（协议消息保持一致）。
- 连接后先拉快照；帧带 `revision`，客户端丢弃旧 revision；断线重连重新拉快照再订阅。
- 所有命令带 `cmdId`，宿主按 `cmdId` 幂等去重并串行执行；命令白名单：`enqueue / enqueue_many / remove / move / top / clear / play / pause / seek / skip / replay / vocal / volume`。
- **状态归属**：队列/歌本/房间设置由宿主唯一权威；播放进度/成功失败由 TV 播放端回报，宿主广播；手机端按 `anchorAt + positionMs` 本地插值显示，收到新锚点校正，不反向驱动时钟（除发送 seek 命令）。
- **断线恢复**：TV 断开后房间保留（默认 5 分钟），手机显示「等待电视重连」；超时暂停房间；关闭/过期后二维码失效；命令失败在手机端回显原因，不能假装成功。
- **TV 可见反馈**：手机点歌/顶歌/切歌/暂停/原伴唱等操作，TV 大屏立即显示轻量提示；TV 遥控操作也实时同步到手机，避免双端状态打架。

### 8.3 三种部署拓扑

| 模式 | 房间宿主 | 连接关系 | 适用 |
|---|---|---|---|
| **A. 共享后端（推荐）** | PC / Docker / fnOS 的 Meow host | TV、PC、手机都连同一个 `baseUrl`；二维码指向后端 `/ktv/remote?...` | 有 NAS/常开 PC/Docker；多房间、多用户、公网 |
| **B. TV 仅本机房间** | TV 端内 host + 受限 LAN 房间桥 | TV 本机播放；手机通过 TV 局域网 KTV 入口加入 | 无共享后端，只有 TV + 手机 |
| **C. 单机演示/开发** | 当前端 host | 同一浏览器/本机开控制端 | 开发、单屏演示、验收 |

**二维码/地址生成规则**：
- 不能硬拼 `window.location.origin` 或默认 `127.0.0.1:9979`。
- 模式 A：后端按配置的对外基址 / 现有 `baseUrlFor()` / `X-Forwarded-Host` 等规则生成可达 URL；fnOS 网关保留前缀与端口，公网反代用配置基址。
- 模式 B：使用 TV 局域网 IP + KTV 房间桥端口；拿不到可路由地址（无网络/模拟器）时显示明确降级文案，引导改用共享后端。

**模式 B：TV 壳受限 LAN 房间桥（需在 TV 壳新增代码，不是新运行时）**：
1. 仅房间开启时启动，绑定局域网地址 + 动态/固定端口（规划固定范围 + 展示实际值）；关闭房间立即拒绝新连接/停止监听。
2. 只暴露 `/ktv/remote` 静态页 + 房间配对/命令/事件白名单接口；**不代理**整个 host API；不复用 TV MCP 9977 端口与调试令牌；不暴露电视设置/文件/日志。
3. 二维码带一次性 `pairToken`（短 TTL），换取仅限该房间/角色的会话票据；限制控制端数量；TV 可踢出/关房/转让播放端。
4. 仅局域网使用，不提供公网暴露；需要公网时用模式 A 并走 Meow 鉴权。
5. 兼容：Android TV 壳源码在 `client/apps/tv/app/src/main/java/com/meow/tv/`；改动不触碰现有 MCP/DebugServer 安全边界；低内核不影响（手机侧是系统浏览器，TV 侧只做本地服务）。

### 8.4 配对、权限与安全

- TV 大屏显示二维码（前端生成 SVG，不引入原生二维码库）+ 6 位房间码（无法扫码时手输）。
- 二维码内容：`{baseUrl}/ktv/remote?room=<id>&pair=<一次性令牌>`；不把主账号 Token/Cookie/配对令牌写日志或 localStorage。
- 手机打开后 `pair` 换房间会话（scoped token，存 `sessionStorage`）；角色：
  - `player`：TV 播放端（同一时刻一个活跃）；
  - `controller`：手机遥控端，默认权限队列/播放控制，不能改曲库来源、删文件、关房；
  - `admin`：关房/移歌/管理队列/踢出设备/转让播放端。
- 鉴权边界：
  - 局域网模式：pairToken + 房间码加入，可选「电视确认」；
  - 公网部署：先过现有登录/设备令牌，再配对，二维码不能绕过鉴权；
  - 房间过期/关闭/重置后旧票据失效；房间数据脱敏（[`requestedBy` 用会话短 ID/昵称]）。

### 8.5 KTV 歌本与曲库

- 复用音乐扫描器扩展：视频 `mp4/mkv/mov/ts` 等 + 音频；提取标题/歌手/时长/封面/音轨数/字幕/歌词。
- 文件名解析：`歌手 - 歌名`、`歌名 - 歌手`、`歌手 - 歌名 - 语种/分类` 等常见格式；歧义留候选让用户校正并标 `manual`；不静默合并。
- 分轨配对：同目录同名 `(原唱/伴奏)`、`original/accompaniment` 等规则；不确定不配对。
- 歌本维度：歌手、分类、语种、合唱/对唱、常点/最近、收藏；支持搜索分页、批量点歌。
- 管理：孤儿/重复清理、歌手别名合并、封面/头像、手动标记原伴唱；大库扫描异步可取消、进度可见，不卡设置页。

### 8.6 TV KTV 大屏与播放路径

- **UI**：全屏沉浸（当前歌名/歌手、歌词或 MV、队列角标、下一首提示、二维码/房间信息、手机操作提示）；遥控器可暂停/切歌/重唱/原伴唱/看队列，手机不是唯一控制器。
- **播放分档**：
  1. **音频 KTV（K1 先做，全端通吃）**：Web `<audio>` + 大字歌词/动态背景；原伴唱优先分轨文件；低端 TV 与 `.88` 最稳。
  2. **MV 单音轨**：TV 优先现有原生播放桥（ExoPlayer），Web `<video>` 作兜底；需评估 `EmbedPlayerHost` 叠层与 KTV 大屏 UI 的层级关系，避免不可叠加的原生全屏 Activity 导致歌词/队列割裂。
  3. **MV 双音轨**：TV 扩展 `TvBridge`/播放桥支持查询/切换 ExoPlayer 音轨，切换不重建页面、不丢进度；PC/Docker/fnOS 有 ffmpeg 时后端按音轨转封装/流式，无 ffmpeg 明确提示不支持；iOS/Web 走分轨文件或提示不可切换。
  4. **单混音轨**：不做 AI 分离；原伴唱按钮置灰并说明「未提供伴奏音轨」。
- **低内核**：`.77` 验收后，TV 新增页面/样式在 `.88` 投影仪（Chromium 66）验收；大字用 `--fs-*`，避免重动画/大 DOM。
- **焦点**：KTV 大屏与队列弹层用 `data-tv-scope` / `data-tv-first`，`Teleport to="body"`，渲染落地后再设焦点；返回键先收弹层/队列再退出房间（退出需二次确认）。

### 8.7 手机遥控页 `/ktv/remote`

- 同一 Vue 工程路由，响应式 H5，复用主题；扫码自动加入房间，展示房间名/当前播放/进度（按锚点估算）/队列。
- 操作：搜索/分类找歌、单人/批量点歌、置顶、删除自己/管理删除、切歌、重唱、暂停/继续、拖动进度、原伴唱、音量、个人已点。
- 断网缓存最近快照并提示重连；命令失败回显原因（歌曲失效/无权限/队列满）；触控优先、竖屏不横向滚动；不依赖 App。
- 兼容手机浏览器返回手势/刷新：刷新后凭 sessionStorage 票据恢复；票据失效回到配对页。

### 8.8 管理、设置与诊断

- 设置页增加：音乐来源/缓存配额/扫描任务；洛雪源导入与管理/运行时状态；KTV 房间开关/默认模式/最大队列/房间桥端口（TV）/共享后端地址提示。
- 管理端（Web/大屏均可进）：房间列表、当前队列、踢出控制端、关闭房间、歌本清理、手动标记原伴唱。
- 诊断：`/api/music/diagnostics`（扫描/运行时/LX 源）与 `/api/ktv/rooms/{id}/status`；日志前缀 `[music]`/`[ktv]`/`[lx]`，不泄密。

---

## 9. 各端兼容矩阵与跨端交互

### 9.1 能力矩阵

| 能力 | Web / Docker | Windows / macOS PC | Android TV（ARM/x86，含 `.88`） | iOS | fnOS |
|---|---|---|---|---|---|
| 音乐入口与播放 | ✅ 浏览器 | ✅ Tauri WebView | ✅ WebView `<audio>` | ✅ WKWebView | ✅ 浏览器 |
| 本地/授权音乐库 | 容器挂载目录 | 本机目录选择器 | SAF/已授权目录/目录树 | 既有导入能力 | 授权目录 |
| SMB/WebDAV/网盘音乐 | ✅ 宿主来源 | ✅ | 取决于现有片库来源 | 取决于现有片库来源 | ✅ |
| 洛雪 LX 源 | ✅ 后端 drpy | ✅ 本机 Node/drpy | ✅ 已装 Node；否则结构化降级 | ✅ 端内 Node | ✅ |
| 歌词 LRC/LRCX | ✅ | ✅ | ✅ 大字/遥控适配 | ✅ | ✅ |
| 下载/离线缓存 | ✅ 服务器端 | ✅ 本机 data 目录 | ✅ 端内空间+配额 | 端内存储能力 | ✅ NAS 空间 |
| 个人音乐播放同步 | 不隐式同步（仅共享库/歌单/历史） | 同左 | 同左 | 同左 | 同左 |
| KTV 共享后端房间 | ✅ 手机/大屏 | ✅ 可当宿主/大屏 | ✅ 连后端 | ✅ 手机遥控 | ✅ 宿主 |
| KTV TV 仅本机房间 | — | — | ⚠️ 需 TV 壳 LAN 房间桥 | — | — |
| 手机扫码遥控 | ✅ | ✅ | ✅ 模式 A/B | ✅ Safari | ✅ |
| MV 播放 | Web `<video>` | WebView 视频 | ✅ ExoPlayer（复杂编码最稳） | Web `<video>` | Web `<video>` |
| 双音轨切换 | ⚠️ 有 ffmpeg 时后端转封装，否则仅分轨文件 | ⚠️ 同左 | ✅ 原生 ExoPlayer（K3） | ⚠️ 分轨文件/提示 | ⚠️ 有 ffmpeg 时后端转封装 |
| 后台/锁屏音频 | 浏览器受限 | 应用存活期间 | 保持前台播放 | 后续原生化 | 浏览器受限 |
| 公网/多用户隔离 | 取决于现有 auth 配置 | 本机单用户 | 设备令牌 | 端内单用户/未来 auth | 跟随 fnOS/公网规则 |

### 9.2 跨端交互原则

1. **个人音乐不隐式同步控制**：多端共享曲库/歌单/收藏/历史，但播放控制/音量默认各端独立；只有 KTV 房间显式同步。
2. **二维码给真实可达地址**：配置对外基址 > 请求 Host/可信转发头推导 > 提示用户改填后端地址；严禁把 `localhost`/`127.0.0.1:9979` 放进手机二维码（模式 B 用电视局域网 IP）。
3. **手机零安装**：扫码即用 H5，房间码可手输；TV 遥控可独立完成核心控制，不做「无手机不可用」。
4. **操作可见**：手机对 TV 的任何操作在 TV 上有提示/状态变化；TV 操作同步到手机，不让双端状态打架。
5. **失联可恢复**：TV↔宿主、手机↔宿主分别重连/超时；房间短期保留；在线媒体失效自动重解析或跳下一首并提示。
6. **低端设备优先稳定**：TV 不同时跑重动画 + 大 DOM + 原生视频；歌词用轻量 transform；列表分页；不一次性渲染整库。

### 9.3 失败与降级矩阵

| 失败场景 | 表现 | 行为 |
|---|---|---|
| TV 无 Node 运行时 | 在线音乐不可用 | 本地音乐正常；设置/在线区给安装指引；不反复报错 |
| LX 源全部失败 | 在线搜索无结果/取链失败 | 结构化错误 + 换源/重试；本地队列不中断 |
| 音频格式 WebView 不支持 | 播放失败 | 有 ffmpeg 后端转码兜底；否则明确提示格式不支持 |
| 本地文件被移动/删除 | 播放失败 | 标记失效、跳过下一首并提示；歌单引用保留不崩 |
| 存储空间不足 | 下载/缓存失败 | 停止任务并提示清理；不影响在线/本地播放 |
| 二维码地址不可达 | 手机打不开 | TV 显示当前地址与手动房间码，提示改用共享后端/检查网络 |
| 公网未登录/票据过期 | 配对/接口 401/403 | 指引登录或重新扫码；不绕过鉴权 |
| TV 与宿主断连 | 手机显示等待重连 | 房间保留 TTL；超时暂停；恢复后拉快照 |
| 手机断连 | TV 正常播放 | 重连后恢复；不打断当前歌曲 |
| 双音轨端不支持 | 切伴奏无效 | 按钮置灰/提示「当前端不支持」；不假装切换成功 |
| 反向代理不支持 WS | 实时同步失败 | 自动降级 SSE/轮询 + POST 命令 |
| ffmpeg 不存在 | 无法转封装/转码 | 分轨文件可用；双音轨/转码提示不可用 |

---

## 10. 安全、隐私与合规

- **鉴权**：新增接口纳入现有鉴权链；公共部署未登录不可访问 `/api/music/*`、`/api/ktv/*` 与 `/ktv/remote`（配对前先登录）；局域网房间用一次性 pairToken + scoped session；管理员操作单独校验角色。
- **不泄密**：日志/错误响应脱敏，不输出 cookie/token/完整签名 URL/宿主机绝对路径；二维码不放主账号凭据；诊断接口只返回状态摘要。
- **第三方 LX 脚本**：Worker/vm 隔离、超时/大小/并发限制、禁 fs/process、SSRF 限制、重定向逐跳校验；导入需用户确认；不内置盗版源；界面标明源名称与风险。
- **路径与 SSRF**：本地媒体播放走既有 `Library.resolveLocal()` 校验；在线代理/解析校验目标；不允许通过接口读任意本地文件。
- **房间边界**：模式 B 的 LAN 桥只开放 KTV 白名单路由；不复用 MCP/调试端口；房间关闭即停；不暴露 host 其它 API。
- **上游合规**：见 §3；GPL/AGPL/无授权仓库仅作概念参考不复制代码；实现时记录借鉴来源。
- **数据保留**：房间快照/缓存过期清理；用户可清空下载/缓存/历史；备份不包含凭据。

---

## 11. 性能、可观测性与诊断

- **性能目标（建议，实现时实测回填）**：曲库分页首屏 < 1s（千级）；音乐搜索本地过滤 < 300ms；TV 大屏切歌指令到画面变化 < 1s；房间同步命令广播 < 500ms（局域网）；扫描 1000 首不阻塞主接口。
- **网络**：所有外部请求有超时；LX 解析 8–10s 上限；下载分片重试；Range 流式；失败快速降级。
- **日志**：统一前缀 `[music]` / `[lx]` / `[ktv]`；包含 `trackId/sourceId/roomId/cmdId/耗时/错误码`，禁止敏感值。
- **诊断入口**：设置/诊断页展示 Node/drpy 可用性、LX 源启用与最近错误、扫描进度、缓存占用、房间活动状态；`/api/music/diagnostics` 与房间状态接口供排障。
- **TV 性能**：避免整页大图/动画；歌词滚动用 transform；长时间播放内存稳定；`.88` 低内核实机验证。

---

## 12. 自动化与实机验收计划

### 12.1 自动化

- 前端 Vitest：歌词解析、队列 reducer、歌单匹配评分、房间状态纯函数（入队/顶歌/切歌/幂等）、权限判断、移动端布局冒烟测试。
- 后端：`server/host` 编译 + 最小实例冒烟（`server/host/dev-serve.ps1`，不复用其他会话实例/端口/数据目录）；Range/路径穿越/坏 JSON/空库/并发房间命令用例。
- `server/drpy`：LX shim 单测（inited/request/动作路由/超时/SSRF 校验/错误输出）；跑既有 drpy 测试。
- 载荷/版本：`./deploy/scripts/verify.ps1 -Fast`；改 drpy 后跑版本检查；构建前核对 Web/后端/运行时载荷均最新。
- 前端构建：`npx vue-tsc --noEmit`、`npx vitest run`、`pnpm build`。

### 12.2 实机矩阵

- **`.77`（MuMu TV ARM64，Android 15）**：M1–M4 全链路；K1–K4 双端（TV + 手机浏览器）扫码/点歌/切歌/重唱/暂停/原伴唱/断线重连/多手机。
- **`.88`（极米投影仪，Android 9 / Chromium 66）**：所有新增 TV 页面/样式发布前必须实机验收，重点焦点/大字/歌词滚动/旧内核 JS/CSS。
- **Web 手机视口**：390px 竖屏 + 桌面浏览器；真机扫码访问 `/ktv/remote`。
- **PC**：本机 dev 宿主 + Web；不抢用户前台（参考经验 `meow-pc-verify-avoid-focus-steal`）。
- **iOS / fnOS**：按仓库既有构建/检查路径验证编译打包与类型无回归；无法真机时明确列「未实机验证」，不拿网页通过替代。

### 12.3 阶段完成定义

- 代码、文档、测试同步；接口/数据模型变更回写本文；
- `git status` 干净或明确列出残留与原因；不夹带其他会话脏文件；
- 视频片库/播放/源导入等既有链路跑基线测试无回归；
- 改载荷/插件时过 `verify.ps1` 与版本校验；
- 汇报分「已验证 / 未验证 / 已知限制」，附设备与场景。

---

## 13. 实现文件地图（预计）

| 模块 | 预计新增/修改 |
|---|---|
| 宿主路由/核心 | `server/host/src/shared/routes/MusicRoutes.java`、`KtvRoutes.java`、`core/Music*.java`、`core/Ktv*.java`；在 `ApiServer.java` 的 `call()` 显式路由表注册；如需要 WebSocket/SSE 工具放 `routes/` 内 |
| 宿主数据/扫描 | `core/MusicLibrary.java`、`core/MusicStore.java`、`core/KtvRoomService.java`、`core/KtvSongbook.java`；复用 `DataPaths`、`Library.java`、`CacheRoutes.java` |
| LX 载荷 | `server/drpy/lx-engine.js`、`lx-host.js`、`lx-shim.js`（或等价拆分）；`server/drpy/server.js` 的 `lx:` 分派；`server/drpy/tests/lx*.test.mjs`；`deploy/payloads/drpy.json`；`server/plugin-manifests/drpy.manifest.json` |
| Web 前端 | `client/apps/web/src/views/MusicView.vue`、`MusicNowPlaying.vue`、`KtvPlayerView.vue`、`KtvRemoteView.vue`；`components/music/*`、`components/ktv/*`；`stores/music.ts`、`stores/ktv.ts`；`composables/useMusicPlayer.ts`；`api/music.ts`、`api/ktv.ts`；路由与入口导航；`utils/lyrics.ts`、`utils/playlistMatch.ts` |
| TV 壳 | `client/apps/tv/app/src/main/java/com/meow/tv/`：KTV LAN 房间桥（模式 B）、`TvBridge`/播放桥音轨查询与切换扩展；不改 DebugServer/MCP 安全边界 |
| 测试/文档 | `client/apps/web/tests/*`、`server/drpy/tests/*`、宿主冒烟脚本；本文与索引、必要时 `site/docs/guide/` 用户向说明 |

---

## 14. 风险、决策与待确认项

| 项 | 说明 | 处理建议 |
|---|---|---|
| `drpy` 载荷改动确认 | §7 已报备：新增 LX 引擎、更新载荷清单、升 manifest 版本 | 确认后实施 M3；未确认前不动 `server/drpy` 与载荷清单 |
| 房间同步传输选型 | 现有宿主 HTTP 服务能否承载 WS 待确认 | 优先确认；若不能，直接采用 SSE + POST 命令（协议层保持可替换） |
| TV 模式 B 的范围 | 需 TV 壳新增受限 LAN 房间桥（代码改动，不是新运行时） | 建议纳入 K1/K4；若暂不做，则 TV 本机只能单机或依赖共享后端 |
| KTV MV 叠加层 | `EmbedPlayerHost` 是原生层盖在 WebView 上，KTV 歌词/队列叠加方式待设计评估 | K1 先音频 KTV；K3 做 MV 双音轨时同步评估原生叠加或原生侧绘制 |
| 双音轨跨端一致性 | PC/Web 依赖 ffmpeg 或分轨文件；TV 原生最稳 | 按 §8.6 分档与降级提示；不承诺全端都能切 |
| LX 源合规/安全 | 用户导入第三方脚本；公开接口稳定性不可控 | 不内置盗版源；沙箱/限额/SSRF/脱敏；界面提示风险 |
| 多用户隔离 | 现有本地部署是单用户模型；公网/auth 多用户能力需跟随现有账号体系 | MVP 先提供全局/单用户，公共部署按现有 auth 规则补 scope；房间控制必须鉴权 |
| Demucs / 麦克风评分 | 需要 Python+模型运行时/原生音频能力 | 本次明确不做，后续单独评审报备 |
| 曲库超大 | JSON 索引/内存压力 | 分页、增量扫描；实测超过阈值再评估 sqlite/分片索引 |
| 许可证风险 | 上游有 GPL/AGPL/无许可证项目 | 只做概念参考，不复制受限代码；关键借鉴在 §3 记录 |

### 14.1 实现前需要拍板

1. 确认 `drpy` 载荷改动与 manifest 版本升级（M3 前置）。
2. 是否本次实现 TV 仅本机房间桥（模式 B），还是先只支持共享后端模式 A。
3. 宿主是否已有 WS 能力；若无，确认采用 SSE + POST 方案。
4. 是否接受 K1 先交付音频 KTV + 分轨原伴唱，MV 双音轨放 K3。

---

## 15. 上游调研快照（2026-12-30）

调研工作副本位于 `research/upstream/`（gitignore），commit 为浅克隆时的 HEAD；如需复现/定位问题，可按表内仓库 + commit 拉取。上游代码仅作参考，**不随 Meow 打包/发布**。

| 仓库 | Commit | 许可证（以仓库根文件为准） |
|---|---|---|
| LenoMusic | `d208d76` | Apache-2.0 |
| lx-music-desktop | `84b4638` | Apache-2.0 |
| lx-music-mobile | `c7ea485` | Apache-2.0 |
| MusicFreeDesktop | `8d77826` | AGPL-3.0 |
| YesPlayMusic | `c6bd9bc` | GPL-3.0 |
| navidrome | `3e8a534` | GPL-3.0 |
| feishin | `a221aa8` | GPL-3.0 |
| junyao-ktv | `1b0981f` | MIT |
| NAS-KTV | `94ba887` | MIT |
| home-ktv-system | `68a1d3d` | 无根 LICENSE 文件（保留所有权利，仅概念参考） |
| maidong-ktv | `0d055e6` | 自定义非商用软件许可（仅概念参考，不复制代码） |
| KTVyrps | `77a98f5` | 无根 LICENSE 文件（仅概念参考） |
| ktv-select_music-system | `5f9367c` | MIT |
| leeyoshinari-karaoke | `29e1fc4` | GPL-3.0 |
| pikaraoke | `6d67048` | 无根 LICENSE 文件（仅概念参考） |

---

## 16. 生态、跨端交互与可观测性增强（2026-12-30）

在 M0–M3 已落地基础上，本轮补齐开源源生态、KTV 在线资源、手机遥控交互与日志诊断，不新增运行时/插件：

### 16.1 多平台在线搜索与洛雪源生态

- 新增 `MusicOnline`：聚合并行搜索网易云（20）、QQ 音乐（15）、酷狗（15）与 iTunes（10，可能 0）；榜单聚合 QQ 音乐 5 个公开榜单（热歌/新歌/飙升/流行指数/综艺），缓存 10 分钟。字段归一化到统一 `MusicTrack` 结构，保留 `extra`（网易云 `songId`、QQ `strMediaMid/mediaMid`、酷狗 `hash/320hash/sqhash/mvhash`）。
- 新增 `MusicLx`：把洛雪解析逻辑独立收口，按启用源顺序回退解析 `wy/tx/kg/kw/mg/xm/bili`；支持源声明的 `platforms` 过滤、显式 `lxSourceId`、`attempts` 失败轨迹与明确错误码（`lx_platform_unsupported` / `lx_source_failed`）。`lxCall` 复用 `drpy` 的 `lx:` 引擎与用户导入的 LX 源脚本，不内置任何第三方源。
- 洛雪源管理增强：`GET /api/music/lx/sources` 增加 `priority/lastTestAt/lastError/sourceUrl` 与运行时信息；`POST /api/music/lx/sources` 支持 `toggle/move/rename`；新增 `POST /api/music/lx/test`、`POST /api/music/lx/fetch`（仅公网 http/https，SSRF 校验本机/内网/重定向目标，2MB 上限）；前端支持从链接拉取、粘贴导入、上移/下移、校验、启停、删除与错误展示。
- 兼容性：`lx-engine.js` shim 对齐 LX Music Desktop 的 `lx.EVENT_NAMES` / `lx.on/off/send/request/utils.crypto/utils.buffer/currentScriptInfo`，仅依赖现有 drpy Node 运行时；载荷清单 `deploy/payloads/drpy-engines.json` 已明确排除 `lx-engine.js`，`drpy` manifest 已升 `0.2.10`。

### 16.2 KTV 在线曲库与视频资源

- KTV 搜歌 `/api/ktv/songs` 返回 `localItems/items/online/videos/counts`：本地曲库 + 在线音乐（三平台交错合并避免限额被单一平台占满）+ B 站公开检索 KTV 伴奏/MV。新增 `/api/ktv/charts` 热门榜单。
- B 站视频解析走已有 `bili:bili` 引擎（`server/drpy/bili-engine.js`），`biliPlay` 返回 `/api/bili/mpd?...` DASH 地址；TV `KtvStage` 动态加载 `dashjs` 播放，支持进度/暂停/自动切歌与失败提示。
- 房间命令 `enqueue` 支持 `payload.online`（`platform/remoteId/title/artists/album/coverUrl/previewUrl/mediaKind/sourceLabel/extra`）；`enqueue_many` 兼容 `tracks`/`trackIds`；新增 `move`（`entryId` + `delta/direction`）；在线曲目 `mediaKind=mv`（B 站）或 `audio`，`ktv.vocalMode=mixed`，原伴唱按钮禁用并显示「在线混音/无独立伴奏」。
- 上游结论：`KTVyrps` 使用公开搜索 + LX 解析的思路保留；`home-ktv-system` 的榜单来源（QQ/酷狗/网易云）与 `home-ktv-system`/`KTVyrps` 的搜索接口参数经实测校正（酷狗字段小写、QQ 需 `strMediaMid`）。`maidong-ktv` 的 Muse 专有曲库依赖硬编码 device_id/RSA、约 1GB sqlite 与自定义非商用许可，**未接入、未复制代码**，仅作为调研记录。

### 16.3 手机遥控页（`KtvRemotePage`）

- 当前播放区增加类型 chip（视频/在线）、可拖动进度、音量滑块、在线曲目禁用原伴唱并显示无独立伴奏。
- 队列支持上移/下移/置顶/删除；搜索分组展示本地曲库、在线点歌、KTV 视频 / MV（带封面与来源 badge），点击点歌入队；新增热门榜单 tab；连接失败自动重连提示并保留旧快照与房间码/昵称；相对路径兼容 fnOS 子路径；按钮/输入自适应窄屏不换行挤压。
- 移动端改成底部四胶囊导航（点歌 / 遥控 / 弹幕 / 队列），单一可视面板避免长页滚动；点歌台保留搜索、榜单横向胶囊和分组结果卡片，遥控页用深色主视觉卡片承载当前歌、进度/音量与 2×2 大控制按钮，弹幕页提供预览行与颜色/位置/大号选择；队列行显示序号占位图与操作按钮。原有 DOM id 与 `apply/poll/cmd/loadCharts/toast` 等接口保持不变，TV/PC 共用同一宿主路由。
- **应用内点歌台（TV/PC/Web 共用）**：`KtvStage` 顶栏新增「＋ 点歌」、候场页新增「本机点歌」、已点队列抽屉新增「＋ 点歌」，打开盖在舞台内的点歌面板：默认浏览本地曲库（`/api/ktv/songs?scope=local`），可切换 QQ 等榜单（`/api/ktv/charts`），也可搜索本地 + 在线音乐 + B 站 KTV 视频；点歌直接走房间 `enqueue` 命令与手机遥控页等价，可连续点歌。面板带 `data-tv-scope`，TV 方向键在面板内移动、焦点不逃到 App 顶栏；手机扫码点歌/遥控/弹幕同时保留，不再把点歌入口只放在移动端。
- **局域网 KTV 发现与应用内遥控（跨端，2026-12-30）**：TV 的 `KtvLanBridge` 在开房期间用 SSDP 广播 `urn:meow:device:Ktv:1`，提供 `/api/ktv/desc` 描述（只含房间名/房间码/局域网基地址，不广播控制令牌），并给桥接响应补 CORS；页面通过 `ktvBridgeRoom` 同步当前实际显示房间，避免网关里残留旧房间被错误广播。共享宿主新增 `GET /api/ktv/discover`（`KtvDiscoveryLan` 发 M-SEARCH 并合并去重）与 `GET /api/ktv/desc`；前端新增 `api/ktvRemote.ts` + `KtvRemotePanel.vue`，手机/平板在「音乐 → KTV → 连接附近 KTV（手机遥控）」里自动发现同 Wi-Fi 房间，也支持输入 6 位房间码、粘贴电视端链接或设备地址手动连接；连接后在应用内直接点歌、遥控进度/音量/原伴唱、发弹幕和管理队列，不再必须打开独立 `/ktv/remote` 网页。原独立页继续保留为兼容兜底。
- **音乐竖屏与手感（2026-12-30）**：`/music` 在窄屏改为紧凑吸顶头部（标题+退出一行、tab 横向滚动不换行），工具栏输入框独占一行、下拉与主操作按钮两列/整行排布，列表行隐藏序号与时长、触控按钮放大到 44px 左右，在线行「＋歌单」收成图标按钮；Now Playing 在竖屏改为底部抽屉（封面缩小、歌词区限高、主播放按钮独占一行）；Mini 播放条上移到移动端底部胶囊之上并增加页面底部留白，避免被悬浮 AI 按钮/底栏遮挡。
- **音乐库/歌单页视觉重构（2026-12-30）**：`歌单` tab 不再用「左侧歌单卡 + 右上空白卡 + 下方收藏/最近播放两张卡」的拼凑布局，改成统一主从式音乐库 `music-lib`：左栏为「我的音乐」（我的收藏、最近播放）与「我的歌单」（列表 + 内联新建），右侧为单一大面板展示当前选中集合的 Hero 头部（图标、名称、数量、播放全部/删除）与曲目列表；空歌单/空收藏/空历史各自是居中虚线空态卡片（带下一步按钮），不再出现「选择或创建一个歌单」死卡。曲库与在线工具栏统一放进 `music-toolbar-card` 面板；在线 tab 首次进入改为「搜遍全网音乐」引导卡（源覆盖标签、快捷搜索词、立即搜索/导入洛雪源），消除未导入洛雪源时的大片空白。
- **KTV 演唱舞台比例与已点交互（2026-12-30）**：舞台在宽屏下用 `aspect-ratio: 16 / 9`（`max-width: calc(78vh * 16 / 9)`，旧内核回退 68vh）按视口比例约束，不再固定 px/rem 高度；已点队列抽屉宽 `30%`（`min-width:300px; max-width:34%`，移动端 `88%`），点歌台宽 `64%`，避免 TV 根字号放大后 25rem 变半屏方块。抽屉内「正在唱」卡片补「重唱/切歌」按钮；空队列提供「继续点歌」；点歌台头部新增实时「已点 N」按钮（关闭点歌台并打开队列），每行点歌后变为「已点 ×N」。
- **KTV 视频优先（2026-12-30）**：新增共享宿主 `GET /api/ktv/videos`（默认关键词「KTV 伴奏」走 `MusicLx.biliSearch`）；点歌台新增固定 `KTV 视频` tab 并默认打开，搜索排序改为 B 站视频 → 本地分轨 → 在线音频 → 其余本地；`KtvStage`/`KtvRemotePanel`/`KtvRemotePage`/`KtvRoomService` 对 `platform === 'bili'` 强制 `mediaKind=mv`，`setMediaSource` 对 mp4/webm 地址兜底判 mv，解决旧数据/旧客户端把 B 站视频当唱片音频显示的问题。

### 16.4 日志/诊断与跨端

- 新增 `MusicLog` 统一写入 `LogBuffer`（tag `music`/`lx`/`ktv`），统计 `music.search`、`music.resolve`、`lx.call`、`music.biliSearch`、`ktv.search`、`ktv.room.create/pair`、`ktv.enqueue`、`music.download` 等计数，提供 `snapshot()`。
- `/api/music/diagnostics` 增加 `metrics`、`recentLogs`、`lxEnabled`、`lxAvailablePlatforms`；`/api/ktv/rooms/{id}/status` 增加 `metrics/recentLogs`；前端音乐设置页展示诊断摘要、最近日志与复制诊断；全局 `/api/logs` 可按 tag 检索。
- 跨端：宿主 API（PC/Docker/fnOS/TV 本地网关）共用同一套 music/ktv 路由；TV 无原生 LAN 桥且回环地址时不再生成手机不可达的二维码地址并提供降级文案；`KtvStage` 在线曲目与 DASH 播放逻辑对 TV WebView/PC/Web 共用。TV 遥控器方向键实测可聚焦 KTV 顶栏按钮、队列操作与重唱/切歌等控件。

### 16.5 已知限制

- 在线音乐解析成功依赖用户导入且启用的 LX 源支持对应平台；未导入时搜索仍可展示网易云/QQ/酷狗元数据，试听/解析会返回明确提示。
- B 站在线视频清晰度受公开接口限制（默认低清 480P 及以下），UP 主关闭外链或版权受限视频可能失败；失败会在 TV 画面提示。
- `maidong-ktv` 的 Muse 曲库未接入；如需专有曲库需单独评估许可与数据同步方案。
- `.88` Chromium 66 投影仪尚未对 KTV 视频/DASH 播放做最终回归，发布前需补测。

### 16.6 交互与大屏适配补充（2026-12-30）

- **洛雪源导入便利性**：设置页拆成「本地文件 / 链接导入 / 粘贴脚本」三种方式；本地文件在 TV 走壳的 `meowTv.pickFile()` 原生选择器，在 PC/Web 走 `<input type=file>`，读取后复用同一导入校验链路。TV 源列表增加启停/状态标签与上下移/校验/删除的遥控焦点目标。
- **设置页与诊断**：音乐目录与 LX 源卡片改为头部标题 + 计数胶囊；诊断改为 3 个状态格 + 指标行 + 最近日志，原始 JSON 默认折叠，避免长 JSON 撑爆卡片；在线搜索结果显示平台统计胶囊与无封面占位。
- **KTV 舞台**：新增「全屏 KTV」（与点播播放器同一套机制：容器级 `requestFullscreen()`，被拒时降级为 fixed 撑满视口的伪全屏，PC 伪全屏补窗口全屏并广播 `meow:pseudofs`；覆盖 App 顶栏，隐藏二维码，只保留舞台 + 队列；电视返回键先退全屏）；音频模式增加动态氛围光、旋转唱片、均衡器条（遵循 `prefers-reduced-motion`）；歌词统一叠加在媒体底部渐变遮罩上；新增 `-10 秒 / +10 秒` 遥控焦点按钮。TV 正常视图压缩媒体高度，使播放控制、进度条与队列尽量一屏可见。
- **TV 方向键**：Now Playing 与加入歌单弹框标记 `data-tv-scope` / `data-tv-first`，打开自动聚焦首项、方向键限制在弹框内、返回键只关弹框；全屏 KTV 以 `data-tv-scope` + `data-tv-keep-open` 聚焦舞台，实测方向键可达全屏退出、播放控制、切伴奏、±10 秒与队列操作。
- **KTV 弹幕**：手机遥控页新增发弹幕面板（最多 40 字、6 种颜色、滚动/顶部/底部、大号，带电视预览行）；宿主新增房间命令 `danmaku`，做空白/长度/颜色/样式校验与每令牌 1.2 秒冷却，消息按 `seq` 存入房间快照（最近 50 条），日志与诊断记录 `ktv.danmaku` 成功/失败计数。TV `KtvStage` 按 `seq` 增量消费，直接复用点播播放器的 `DanmakuRenderer`（Canvas 渲染、描边、轨道与密度策略；不再自建 DOM/WAAPI 弹幕）；弹幕层下移到顶栏下方、底栏上方，避免压住舞台浮层；大号弹幕通过临时抬高渲染器比例并在停留周期后恢复，确保大号是可感知行为；头部提供「弹幕 开/关」遥控焦点开关。
- **舞台视觉重构（2026-12-30）**：按专业 KTV 布局重做 `KtvStage`：顶部玻璃浮层（品牌/房间码/弹幕/已点/全屏/关闭），无歌时显示候场大二维码页与三步提示；有歌时显示全幅媒体舞台（唱片/均衡器或 MV）、歌曲信息 overlay、三行歌词窗口（上一句/当前句渐变进度/下一句，有歌词时上移唱片避开歌词）、底部进度与图标控制坞、右侧已点队列抽屉；空态、有歌态、全屏态分开布局。修复全屏高度约束：普通舞台的 `height: 68vh + min/max-height` 规则排除 `.is-fullscreen`，使 fixed 全屏真正铺满视口并覆盖 App 顶栏（`.88` 投影仪仍待补回归，当前以 `.77` 为准）。
- **音乐形态（沉浸页）**：`/music` 路由隐藏全局 `AppHeader`（TV/PC/Web 共用），音乐页头右侧保留「退出音乐」按钮返回上一页/首页；桌面壳在音乐页改挂 `DesktopTopChrome` 保留窗口拖拽与红黄绿控制，不丢失 PC 窗口能力。
- **Chromium 66 兼容**：KTV 媒体高度改用固定 `height: 46vh + min/max-height` 与 `width/height: 100%` 覆盖层，避免 `clamp()`/`inset` 在投影仪失效；构建产物 CSS 校验无 `inset` 简写。
- **当前能力边界**：KTV 已有扫码点歌/切歌/音量/进度/队列、热门榜与弹幕（彩色/多位置/大号），但暂无弹幕审核/撤回/屏蔽词管理；全屏已对齐点播播放器（真全屏 / 伪全屏降级），但未做控制栏自动隐藏；跨端共享依赖同一宿主后端（各端各自后端数据不自动云同步）。
### 16.7 麦动 Muse 可选源与 KTV 增强（2026-12-30 第二轮）

- **Muse 可选源**：新增 `MusicMuse`（`/api/music/muse` GET/POST、`MusicLx.resolve` 支持 `platform=muse`）。从官方首页曲库同步后内置精简索引 `server/host/resources/muse-catalog.tsv.gz`（45 万首，字段 tid/name/artists/lang），启用后 `/api/ktv/videos`、`/api/ktv/songs`、`/api/ktv/charts?kind=video` 与点歌台搜索合并返回（badge「点歌机」/「点歌机视频」）。默认关闭，在「音乐 → 来源与设置 → 洛雪与点歌机」里开关；启用状态与稳定设备身份持久化在 `music-muse.json`（优先取本机网卡 MAC，取不到回退随机）。
- **视频解析风控处理**：`e.ac19.cn` / `w.w345.my` / `zk.ktv1.top:6677` 三线路轮询；`/music/poison/` 占位、403「检测到异常行为」按风控/试用窗口失败处理（上游 `Eac19WindowGuard` 说明：按出口 IP 计约 10 分钟试用窗口，需换 IP 或稍后重试；Meow 端自动回退 B 站源）。请求使用中性头（Go UA、`Accept-Encoding: identity`、`Connection: close`）避免默认 UA 触发风控。
- **Muse .ts 播放**：点歌台/房间 `online.mediaKind=mv` 强制视频；解析结果 `format=ts` 时 `KtvStage` 用 `hls.js` + `/api/proxy/stream` 代理 Range 播放；画质默认 1080，可在底栏切换（Muse 重新解析 720/1080，B 站切已返回清晰度 URL）。
- **播放容错**：视频加载失败先重载一次并恢复进度，再在同名候选中找不同源（本地 MV/B 站/Muse）以 `enqueue top + skip` 自动切换；`/api/proxy/stream` 支持 Range 与 `video/mp2t`。
- **KTV 互动**：`KtvLibrary`（`ktv-library.json`）持久化收藏、已唱历史、房间评论；点歌台新增「KTV 收藏」「已唱」固定 tab、语种下拉、歌手/分类筛选输入与每行 ☆/★；点歌台「评分」按钮启用麦克风人声热度评分（0–100，基于 RMS 能量，仅在播放时累计），「混响」开关对麦克风返听加 0.16s 延时反馈；队列按歌手做公平轮转（置顶曲保持原序）；H5 遥控弹幕页新增「房间评论记录」列表。
- **移动端快速入房**：应用内遥控面板新增扫码识别（`BarcodeDetector + getUserMedia`，降级提示系统相机/粘贴链接）；H5 顶栏新增「在 Meow 打开」深链 `meow://ktv/open#/music?tab=ktv&remote=1...`，Android Manifest 注册 `meow://ktv` VIEW intent-filter，壳的既有深链路由自动带 `ktv_base/ktv_room/ktv_pair` 打开遥控面板；首页根据 localStorage 中最近 KTV 房间显示「进行中的 KTV 房间」横幅（进入点歌台/移除）。
- **音乐模块**：`/music` 设置页拆成「全部 / 音乐目录 / 洛雪与点歌机 / 下载与离线 / 诊断」分组；曲库行增加封面/首字占位；Now Playing 队列支持拖拽与 ↑/↓ 排序；歌词区新增 ±0.5s 偏移、LRC 编辑保存（`POST /api/music/lyrics`）；离线下载页沿用已有队列管理。

### 16.8 开源音乐 / KTV 项目可借鉴结论（2026-12-30）

> 上游目录：`research/upstream/`（仅调研，不复制代码）。下面逐项标注参考项目与已/可落地建议。

| 项目 | 值得借鉴的交互/能力 | Meow 落地状态 |
|---|---|---|
| lx-music-desktop / lx-music-mobile | 自定义源脚本导入、源优先级/回退、音质切换、桌面歌词 | 已支持 LX 源文件/URL/粘贴与顺序回退、在线音质；桌面歌词未做 |
| MusicFreeDesktop | 插件化音源、歌单导入导出、桌面端播放队列管理 | 源管理已有；歌单导入导出、队列拖拽排序本轮已补排序 |
| YesPlayMusic / feishin / navidrome | 音乐库封面网格、正在播放底部栏、服务端曲库索引/搜索 | 曲库行封面、Now Playing、MiniBar 已有；网格视图可继续 |
| LenoMusic | 多平台无损搜索与批量下载 | 搜索/下载已有；批量下载队列可继续 |
| maidong-ktv / ktv-home / kge-fnos | 点歌机曲库接口、设备身份、试用窗口风控、电视端大屏与手机遥控、原伴唱/评分 | Muse 可选源、风控降级、大屏/遥控/原伴唱已接；评分已做音量热度版 |
| home-ktv-system / KTVyrps | 榜单接口（QQ/酷狗/网易云）、搜索参数、已点队列 | 榜单与队列/历史/公平轮转已接 |
| junyao-ktv / ktv-select_music-system / NAS-KTV | 触摸点歌台布局、分类筛选、多歌手排队、麦克风混响 | 分类/语种/歌手筛选、公平轮转、混响已做；触摸分栏可继续 |
| maiba-ktv / pikaraoke / nightingale / openk | 卡拉OK音轨切换、评分动画、歌单投影、离线缓存、远程点歌网页 | 音轨切换/离线缓存/远程页已有；评分动画可继续细化 |

### 16.9 内置播放解析源与并发先到先得（2026-12-30 第三轮）

> 上游参考：`cheng8214/LenoMusicSources`（`builtin_provider.leno` / `kuwo_core.leno` / `netease_core.leno` / `kugou_core.leno` / `qq_core.leno` / `songrow.leno` / `thirdparty.leno`）；仅参考公开协议与端点顺序，不引入其运行时。

- **内置源 `core/MusicBuiltin.java`**：不依赖 Node / 洛雪源脚本，开箱解析网易云（`dm.jfjt.cc/Song_V1` + `musicapi.haitangw.net/music/wy.php`）、酷我（`musicapi.haitangw.net/music/kw.php` + `music.nxinxz.com/kw.php`）、酷狗（`trackercdn.kugou.com/i/v2`，`key=md5(hash+"kgcloudv2")` + HYW 兜底）、QQ（`music.xn--q35am7h.site` 聚合 + `api.vkeys.cn` quality 10/6/4 + HYW）。每个平台内部的多条线路也并发竞速（8s 上限），先返回可用 `http(s)` 地址的线路获胜。
- **内置 + 洛雪并发先到先得**：`MusicLx.resolve` 按 `music-builtin.json` 的 `order` 把内置源和每个匹配当前平台的已启用洛雪源一起提交给 `MusicBuiltin.race`（12s 上限），谁先返回可用 URL 谁获胜；显式 `lxSourceId` 仍只走指定洛雪源并关闭内置源。全关闭或没有可用源时返回结构化错误（`resolver_disabled` / `lx_source_missing` / `resolver_unavailable`）。
- **配置与接口**：`music-builtin.json` 字段 `builtinEnabled`（默认 true）、`lxEnabled`（默认 true）、`order`（默认 `["builtin","lx"]`）。`GET/POST /api/music/resolvers` 读写；`POST /api/music/online/meta` 按 `{platform,remoteId,extra}` 返回补全的 `coverUrl` / `lyric`（wy 走 `music.163.com/api/song/media` + detail；kw 走 `m.kuwo.cn/newh5/singles/songinfoandlrc`；kg 走 `krcs.kugou.com/search` + `lyrics.kugou.com/download`；tx 走 QQ 歌词接口）。
- **搜索**：`MusicOnline.searchAll` / `searchForKtv` 改为网易云 / QQ / 酷狗 / 酷我四路并行（单次上限约 5s），酷我采用 HTTPS 搜索接口（HTTP 301 会导致反爬 HTML）；网易云批量补专辑封面、QQ 按 `albumMid` 拼 `y.gtimg.cn` 封面；搜索行来源标签统一为平台名，不再暗示必须导入洛雪源。已知上游波动：QQ 搜索接口偶发 500/超时；酷狗/QQ 付费曲第三方直链取不到（返回空可回退洛雪源）。
- **前端**：`MusicView` 设置页新增「播放解析源」卡片（「全部」两列布局排在右列洛雪卡下方；「洛雪与点歌机」单列展示），可分别关闭/启用内置源与洛雪源、上移/下移顺序并持久化；旧「没导入洛雪源就拦播放」门禁改为同时判断内置源覆盖平台与洛雪源。`stores/musicPlayer.ts` 解析后写入 `coverUrl` / `lyricText`，在线曲目播放后调用 `fetchOnlineMeta` 补封面歌词（带 `lyricLoading`）；`playOnline` 与曲库播放自动打开 Now Playing，新增封面模糊海报背景（`now-backdrop`）与歌词加载提示。
- **验证（.77，2026-12-30）**：在线搜索「成都」四平台并行返回 wy 20 / tx 15 / kg 15 / kw 15；点击网易云《成都》播放后 Now Playing 自动打开，封面来自 `music.126.net`、模糊海报背景生效、歌词 8 行在窗口内、`resolve ok ... by=内置源 · 网易云 ms=444`；关闭内置源后同一曲目由 `lx.plugin` 30ms 解析成功；设置页开关与上移/下移均能即时改写 `GET /api/music/resolvers`。内置源单测：wy/kw 正常出链，kg 免费曲正常出链（付费原曲 trackercdn status=2 属上游限制），tx 直链依赖第三方聚合可用性。

### 16.10 公众号洛雪源兼容补丁（2026-12-31）

> 参考文章：公众号「数码芯」《洛雪优质音源---ikun音源[公益]V5 免费用了》（2026-12-26）与《洛雪优质音源---六源合一 1.7.2 更新》（2026-12-25）。两篇正文均未直接附脚本，资源称放评论区；第二篇给出 `https://github.com/hebijunge/musicfree-plugins/blob/master/plugins/lx.plugin.js`。

- **LX 引擎 console 兼容（`server/drpy/lx-engine.js`）**：部分洛雪源（含 ikun 公益 V5）在非 `mobile` 环境调用 `console.group/groupEnd/debug/table/time` 等，原沙箱只有 `log/warn/error/info` 会抛 `console.group is not a function`。沙箱 `console` 已补齐 `debug/group/groupCollapsed/groupEnd/table/trace/dir/time/timeEnd` 空实现，`server/drpy/tests/lx.test.mjs` 增加回归断言。
- **链接导入归一化（`MusicLx.normalizeScriptUrl`）**：链接导入同时接受 GitHub / Gitee 文件页地址并转成脚本直链（`github.com/{owner}/{repo}/blob|raw/{ref}/{path}` → `raw.githubusercontent.com/...`；`gitee.com/{owner}/{repo}/blob/{ref}/{path}` → `gitee.com/.../raw/...`），保存的 `sourceUrl` 使用归一化后的直链。`fetchRemoteScript` 对返回 HTML 的地址给出 `not_script` 明确错误，避免把网页当脚本保存。
- **复用 GitHub 加速（不另写镜像列表）**：前端 `fetchLxFromUrl` 直接传 `configProxies()`（与配置/源导入同一函数，取设置页「网络与加速 → GitHub 加速 → 配置导入」渠道的启用前缀）；后端 `MusicLx.fetchRemoteScript(url, proxies)` 在直连 `raw.githubusercontent.com` 失败时按这些前缀依次重试（请求未带 proxies 时回退 `Jars.getAccelProxies()` 已落盘配置）。公开 GitHub 判定、前缀拼接和 proxies 解析抽到 `core/GitAccel.java`，`ApiServer` 的配置导入与 `MusicRoutes` 的 LX 导入共用同一份实现。设置页链接导入提示同步说明支持 GitHub / Gitee 文件链接。
- **可用性实测**：六源合一 1.7.6（`plugins/lx.plugin.js`）可通过引擎 `inspect`，平台 `tx/wy/kg/kw/mg/qs`，网易云《成都》可解析；QQ 平台受上游线路波动影响偶发全线路失败。ikun 公益 V5 脚本可初始化并注册平台，但其脚本内后端 `110.42.57.14` 返回 Envoy 503（upstream connection failure），官方相关域名均 NXDOMAIN，文章评论区资源因微信评论接口要求会话未能取得，暂时没有可播放的 ikun 公益后端；脚本本身已能通过 Meow LX 引擎兼容加载，后端恢复后即可使用。
- **验证**：`node server/drpy/tests/lx.test.mjs` 通过；`server/host` 编译通过；`.77` 安装新 APK 后 `POST /api/music/lx/fetch` 传入文章二 GitHub 文件页地址返回 `ok:true`、`source.scriptLength=284249`、`inspect.platforms=[tx,wy,kg,kw,mg,qs]`、`sourceUrl=https://raw.githubusercontent.com/hebijunge/musicfree-plugins/master/plugins/lx.plugin.js`（设备直连 raw 失败，使用设置页加速前缀拉取成功）；`MusicLx.normalizeScriptUrl` 直调覆盖 GitHub blob/raw、Gitee blob。

### 16.11 音乐/KTV 近期实现去重复收敛（2026-12-31）

- **二维码**：`KtvStage` 改用既有 `utils/qr`（vendored qrcode-generator，Chromium 66 兼容），移除 `qrcode`/`@types/qrcode` 依赖。
- **出站请求**：`MusicBuiltin`、`MusicOnline`、`MusicMuse`、`MusicLibrary`、`MusicLx`、`KtvDiscoveryLan` 统一走 `core.Outbound.open`，复用代理与出站 trace。
- **URL/HTML 校验**：`MusicLx.fetchRemoteScript` 复用 `UrlSafety.isSafeHttpUrl` 与 `ConfigText.idnUrl`，HTML 页面判定抽为 `ConfigText.looksLikeHtml` 供 `ApiServer` 共用。
- **SSDP**：新增共享 `core.Ssdp`（`search` + `Responder`），`Cast.discover`、`CastReceiver`、`KtvDiscoveryLan` 与 TV `KtvLanBridge` 不再各自维护 UDP/组播循环；`KtvLanBridge.pickLanIp` 复用 `CastLan.pickIp`。
- **GitHub 加速**：`Jars` 与 `ApiServer` 复用 `core.GitAccel`（新增 `normalizeProxies`），不再保留两套 GitHub host/前缀判断。
- **死代码清理**：删除 `MusicRoutes` 中未使用的旧版在线搜索/解析/洛雪调用辅助方法，`/api/music/sources` 的 runtime 统一取 `MusicLx.runtimeInfo()`。
- **保留边界**：`KtvLanBridge` 的局域网临时反向代理与 `CastLan` 投屏旁路因令牌模型、白名单路径和房间生命周期不同，暂不强行合并。

### 16.12 主流音响插件与应用推音乐到音响（2026-12-31）

> 目标：让 DLNA/UPnP 音响和小爱音箱成为 Meow 音乐服务的输出端；应用内「正在播放 → 输出」可一键把当前歌曲推给音响，后续队列切歌自动续推。

- **后端插件路由 `routes/SpeakerRoutes.java`**（`/api/speaker/*` 只在回环主 API 暴露，不加入 LAN 白名单）：
  - `GET /api/speaker/providers`：返回播放输出插件列表（`local` / `dlna` / `xiaomi`）与小爱登录状态；后续接入新品牌只需扩展 provider。
  - `GET /api/speaker/discover?timeout=2600`：复用 `Cast.discover` 发现 `kind=dlna` 的 MediaRenderer（过滤掉猫窝自有 Cast 设备），叠加已登录的小爱设备列表；每台设备带 `provider` / `id` / `canVolume`。
  - `POST /api/speaker/play`：输入 `{device, track}`；服务端重新解析曲目并生成 **LAN 令牌流地址**（本地曲库走只读 `/api/music/stream?id=...&ct=TOKEN`，在线曲目重新解析后用既有 `/api/proxy/stream?url=...&ct=TOKEN` 包一层），再把地址交给音响拉取，前端不传任意可代理 URL。
  - `POST /api/speaker/control`：统一 `pause / resume / stop / seek / volume / getVolume / status`；`POST /api/speaker/status` 简化状态轮询。
  - `GET/POST /api/speaker/xiaomi/{status,qr,logout,devices}` 与 `GET /api/speaker/diag`：小米扫码登录、设备列表与诊断。
- **DLNA 投音（复用 `Cast` / `CastLan` / `Ssdp`）**：`Cast` 新增 `playAudio`（DIDL 使用 `object.item.audioItem.musicTrack` 与真实音频 MIME，不再用视频 `videoItem/video/*`）；解析设备描述时补齐 `RenderingControl` 地址，新增 `Cast.setVolume/getVolume`（设备无该服务时返回明确失败）。`CastLan` 白名单只增加只读 `/api/music/stream`（仍强制 `ct` 进程随机令牌），并新增 `lanUrl(peer,path)` 自动补令牌；`ApiServer` 通过 `CastLan.setStarter` 在首次需要音响流时按需启动 LAN 旁路。
- **小爱音箱插件 `core/SpeakerXiaomi.java`**：
  - **扫码登录**：用 `account.xiaomi.com` 的 `/pass/serviceLogin` + `/longPolling/loginUrl` 拿二维码内容与 `lp` 长轮询地址，后台等待米家 App 扫码；拿到 `passToken` 后再用 `serviceLogin?sid=micoapi` + `clientSign` 换 `micoapi` 的 `serviceToken`。二维码由前端复用 `utils/qr.qrSvg` 渲染，后端不生成图片。
  - **设备与控制**：`api2.mina.mi.com/admin/v2/device_list` 拉小爱设备；`/remote/ubus` 下发 `player_play_url`（部分老型号走 `player_play_music`，失败自动回退另一条）、`player_play_operation`（pause/play/stop）、`player_set_volume`、`player_get_play_status`。
  - **凭据**：只存本机数据目录 `speaker-xiaomi.json`（`DataPaths.restrictFile` 仅属主读写），日志与前端只暴露 `loggedIn` / 脱敏尾号；出站请求复用 `Outbound.open`（设置页代理）。不依赖 MIoT 的 RC4 加密信封，也不引入外部 Node/Python 依赖。
- **前端输出路由（`stores/musicPlayer.ts`）**：新增 `output: SpeakerDevice | null` 与 `outputState`；`playTrack/nextTrack/prevTrack/togglePlay/seekToMs/setVolume/stopPlayer/removeQueueItem` 在选中音响时走远程控制，本机 `<audio>` 自动静音并由 `setInterval(1500ms)` 轮询音响状态。DLNA 使用设备回报的 `position/duration`；小爱缺少精确进度时用本地时钟估算，两者都在曲末自动切下一首/单曲循环。切回本机时恢复本机播放当前曲目。
- **前端入口与 UI**：
  - Now Playing 控制条新增「输出：本机 / 输出：设备名」按钮，点击弹出输出选择面板（本机 + DLNA + 小爱设备）；Now Playing 音量条在远程输出时联动音响音量；底部新增当前输出与状态（连接中/播放中/已暂停/已停止/失败）。
  - 来源与设置新增「音响与输出」分组页签及两张卡片：DLNA 扫描/设为输出；小爱米家扫码登录（显示二维码、轮询登录状态、退出登录）及小爱设备列表。样式沿用现有 `card-panel` / `music-btn` / `music-modal` 与 TV 单环聚焦，不新增原生下拉。
- **验证（2026-12-31）**：
  - `server/host` `build.bat` → `BUILD OK`；`client/apps/web` `pnpm build`（vue-tsc + vite）通过。
  - 新增 `smoke/speaker_smoke.py` 通过（`PASS speaker_smoke`）：起本机假 DLNA MediaRenderer，验证 `providers` → `discover` → 入库本地 mp3 → `speaker/play` 收到 `audioItem.musicTrack` / `audio/mpeg` DIDL（不含 `videoItem`）→ 捕获 LAN 流 URL 带 `ct` 拉流 200 且字节一致、无令牌/错令牌 403 → pause/status/seek/volume/getVolume/resume/stop 的 SOAP 动作齐全 → 小爱未登录 `needLogin` 与诊断接口正常。
  - 真实小米账号接口只验证到「获取登录二维码」：`POST /api/speaker/xiaomi/qr` 返回 `status=waiting` 与有效 `loginUrl`（约 0.6s），未完成扫码与实机推流。
- **已知限制 / 待实机验**：
  - 小爱云端接口并非公开稳定协议，扫码换票、部分型号的 `player_play_music` 与状态字段需真实账号/小爱音箱实机验收；当前无实机凭据，扫码确认、设备列表、推流与停控仍未真机验证。
  - 在线曲目解析到 HLS/DASH（视频流）时音响插件会直接返回明确错误；FLAC/M4A 等格式能否播放取决于音响解码能力，暂未加 FFmpeg 转 MP3 流。
  - 小爱音箱不支持精确 seek（前端已提示）；DLNA 设备是否有 `RenderingControl` 决定能否远程调音量。
  - 猫窝自有 Cast 设备（`kind=meow`）未纳入音响输出列表，视频投屏仍走既有 `/api/cast`。
### 16.13 小爱语音指令接管与 TTS 回复（2026-12-31 第四轮）

> 参考 Songloft `songloft-plugin-miot` 的 `src/conversation/monitor.ts`、`src/chat/speech.ts`、`src/playback/voice_resume.ts` 与 `docs/interrupt-answer.md`，以及 xiaomusic 的语音/队列实现。

- **后端监听 `core/SpeakerVoice.java`**：常驻守护线程（`ApiServer` 启动时调用 `SpeakerVoice.start()`；未登录米家时只空闲等待）。轮询设备对话记录：普通硬件 GET `https://userprofile.mina.mi.com/device_profile/v2/conversation?source=dialogu&hardware=<hardware>&timestamp=<ms>&limit=5`（Cookie 带 `userId` / `serviceToken` / `yetAnotherServiceToken` / `cUserId` / `deviceId`）；M01 走 UBus `nlp_result_get`。首轮只建立服务端时间戳基线，不重放历史对话；记录按时间升序、`time > lastTs` 去重；读取失败不更新基线；`401/403` 复用 `SpeakerXiaomi.invalidateAuth()` 清凭据并提示重新扫码。配置写入数据目录 `speaker-voice.json`（默认开启，可在设置页关闭；关闭时清空队列）。
- **指令识别 `SpeakerVoice.parseCommand`**：支持 `播放X / 点播X / 我想听X / 来一首X / 放一首X`（含“X的歌”歌手意图）、`播放本地歌曲X`、`暂停 / 暂停播放`、`继续 / 继续播放 / 接着放`、`下一首 / 换一首 / 切歌`、`上一首`、`停止播放 / 别放了`、`猫窝在播放什么 / 这是什么歌 / 谁唱的`；普通聊天不拦截。暂停/继续不打断小爱原生处理（只排队让前端幂等同步状态，避免清掉已加载的流），其它命中指令会打断小爱回答。最多处理最近 3 条新记录。
- **接管小爱回答**：命中指令后调用 `SpeakerXiaomi.interrupt(deviceId)`：两轮 `player_play_operation` `pause → stop`，两轮间隔 600ms（对齐 Songloft 的中断策略，忽略单条失败）。仅当两个条件同时满足才处理：前端心跳在 15 秒内（避免 App 未打开时打断小爱后无人接管）；非点歌指令还要求 Meow 当前输出正是这台 `xiaomi` 设备且有当前曲目（避免别处聊天误控本机/DLNA 播放）。
- **前端桥 `stores/musicVoice.ts`（全局挂在 `App.vue`）**：每 3 秒上报播放状态心跳（当前输出 provider/deviceId、是否有曲目、播放状态、歌名歌手、队列长度、位置）；每 700ms 拉取待执行事件并 ack，`seenIds` 防重复执行。事件处理：`play` 先本地曲库搜索再在线多源搜索（标题精确匹配 > 包含 > 歌手/分词匹配，分数相同优先本地；`localOnly` 只搜本地；`artistOnly` 按歌手匹配），随后 `setOutput(device,{attachOnly:true})` 切到正在对话的这台小爱并 `playTrack`；`next/prev/stop` 复用现有队列操作；`status` 与播放失败通过 `/api/speaker/voice/speak` 调 `SpeakerXiaomi.speakWait`（先 `mibrain/text_to_speech`，失败回退 `mediaplayer/player_play_tts`，按文本长度保底等待后轮询状态确认播报结束），播完后重推当前曲目（小爱无精确 seek，从头开始）。
- **事件与接口**：`/api/speaker/voice/status`（GET 状态/最近指令/上次错误）、`/api/speaker/voice/config`（POST `{enabled}`）、`/api/speaker/voice/state`（POST 前端心跳）、`/api/speaker/voice/events`（GET 待执行事件，超过 12 秒的积压事件自动过期不补发）、`/api/speaker/voice/ack`（POST `{id,ok,result}`）、`/api/speaker/voice/speak`（POST `{device,text}`）。
- **前端防误切保护**：`musicPlayer.ts` 新增 `setVoiceHold()`；语音事件执行期间暂停远端状态轮询，避免小爱被后端打断时被误判为自然播放结束而自动切歌。
- **UI**：设置页「小爱音箱」卡片内新增「小爱语音指令」区：显示监听状态、开启/关闭按钮、最近指令与结果、上次错误、前端心跳提示；示例口令写进卡片说明。
- **验证**：`server/host` `build.bat` 通过；`client/apps/web` `pnpm build` 通过；`smoke/speaker_smoke.py` 增加语音状态/心跳/事件/开关/缺设备 TTS/ack 接口断言并通过；临时 Java 单测 `VoiceParseTest` 覆盖 19 条解析与“非当前设备指令忽略/事件队列 ack”通过；`smoke/cast_smoke.py` 通过。
- **已知限制 / 待实机验**：对话记录接口、打断和 TTS 只在开源协议层面验证，尚未用真实账号/小爱实机验收；小爱不同型号对话记录字段/状态码、以及“暂停/继续”原生播控行为可能差异；TTS 后当前曲目从头重播（未实现 Songloft 式精确锚点续播）；未实现 AI 问答、自定义口令与群组语音；音量仍由小爱原生调节，猫窝通过状态轮询同步显示。

### 16.14 音响能力插件化与缺口补齐（2026-12-31 第五轮）

- **外置音响插件桥**：新增 `core/SpeakerPlugins.java`，对齐 Meow 现有 sidecar 插件体系（同 drpy 的 `policy.json` 注入方式）：读取 `policy.speakerRuntime` 或环境变量 `MEOW_SPEAKER_RUNTIME`，统一转发 `GET /health|/providers|/discover` 与 `POST /play|/control|/status`。插件设备在宿主统一标记 `provider=plugin:<provider>`，推流时宿主生成带 `ct` 的 LAN 流地址交给插件；内置 DLNA/小爱继续作为零配置 provider，两者并存。契约文档见 `site/docs/dev/speaker-plugin.md`。
- **局域网地址覆盖与诊断**：`speaker-config.json` 支持 `lanIp`，`CastLan.pickIp` 优先使用；`/api/speaker/config` GET/POST 读写；`/api/speaker/diag` 输出 `lan`（含候选 IP、配置 IP、实际 IP）与 `speakerPlugins` 状态；DLNA 卡片可在 UI 里固定本机 IP 或恢复自动选择。
- **本地曲目兼容转码 MP3**：`core/SpeakerAudio.java` 复用 `Transcode.ffmpegPath()`，按需把本地非 MP3 曲目转成 `cache/speaker-audio/<md5>.mp3`；`/api/speaker/audio?id=...` 以 Range 方式提供，加入 `CastLan.allowed` 只读白名单（仍需 `ct` 令牌）。`speaker-config.json: audioMode=mp3` 时 `SpeakerRoutes.play` 改推转码流（仅本地曲目；在线曲目保持原逻辑，后续再接代理流转码）。
- **小爱 token 自动刷新**：`SpeakerXiaomi.tryRefreshAuth()` 用保存的 `passToken + userId + deviceId` 走 `serviceLogin?sid=micoapi` + `clientSign` 换新 `serviceToken` 并写回；`ubus` / `device_list` 首次 401/auth 失败先刷新再重试一次，失败才清凭据要求扫码；`SpeakerVoice` 对话接口 401 同样先尝试刷新。
- **输出设备持久化**：`musicPlayer` 会话写入 `output`，重启恢复后保持远程输出选择（仍保持暂停，首次播放再推到音响）。
- **验证**：`server/host` build OK；`client/apps/web` build OK；`smoke/speaker_smoke.py` 新增覆盖外置插件发现/推流/控制/状态、`plugin:` provider 前缀还原、LAN 地址覆盖、audioMode 开关，以及有 ffmpeg 时把 WAV 转 MP3 并经 `/api/speaker/audio` 拉取（校验 MP3 头）；`smoke/cast_smoke.py` 通过；临时 Java `VoiceParseTest` 通过。
- **仍待**：真实小爱账号扫码/语音/打断/TTS 实机验收；真实 DLNA 音响/电视验收；在线流转码、Songloft 式精确断点恢复、自定义口令/AI 问答/设备分组；外置插件仅有协议与假插件验证，尚无真实天猫精灵等生态插件包。
