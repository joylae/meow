# 音响插件协议（speaker sidecar）

> 目标：把「音响生态」做成可插拔能力。DLNA / 小爱等零配置基础能力内置在 host；
> 天猫精灵、AirPlay、Chromecast 等第三方生态可通过 Meow 现有 sidecar 插件体系独立接入，
> 不必改 host 或发客户端版本。参考 Songloft 的 provider 思路与 Meow 的 `jsRuntime` / `ffmpegPath` 注入方式。

## 一、接入方式（复用现有插件系统）

PC（Tauri）插件是独立 sidecar 进程：manifest + 可执行文件 + 端口 + 健康检查，安装后由
`PluginManager` 启动。宿主已支持两种注入：环境变量，或 manifest 的 `inject` 写入
`policy.json`。

音响插件沿用同一套：

1. 插件在 manifest 里声明一个健康端点（如 `/health`），监听本机端口。
2. manifest 用 `inject` 把地址写进 `policy.json`：

```json
{
  "id": "speaker-bridge",
  "name": "音响桥接插件",
  "version": "1.0.0",
  "exec": "node",
  "execFallback": ["../node/node.exe", "../node/node"],
  "args": ["server.js"],
  "port": 9400,
  "health": "/health",
  "healthExpect": "\"ok\":true",
  "autostart": true,
  "env": { "SPEAKER_PORT": "{port}" },
  "inject": {
    "target": "{appData}/data/policy.json",
    "key": "speakerRuntime",
    "value": "http://127.0.0.1:{port}",
    "force": true
  }
}
```

3. 宿主 `core/SpeakerPlugins.java` 读取 `policy.speakerRuntime`（也支持环境变量
   `MEOW_SPEAKER_RUNTIME`，供 Docker / fpk / TV 侧挂独立服务），把它当成所有外置音响的统一入口。
4. 插件设备在宿主里统一标记 `provider = "plugin:<插件内 provider>"`，
   `pluginProvider` 保存插件原始 provider；转发前宿主会把前缀去掉，插件只需认识自己的 provider。

跨端现状：
- **PC**：由插件管理器安装/启停，manifest 自动注入 `speakerRuntime`。
- **Docker / fpk / TV**：没有通用 sidecar 安装器时，可用 `MEOW_SPEAKER_RUNTIME` 指向同网关注入的插件服务；
  不配置时内置 DLNA / 小爱照常工作（零依赖）。
- **Web / 手机**：只调用 host 的 `/api/speaker/*`，不感知插件存在。

## 二、HTTP 契约

所有响应均为 JSON，`ok` 为布尔值。超时由宿主控制（health 1.5s、providers 1.8s、discover 同发现参数、play/control 12s）。

### GET /health

```json
{ "ok": true, "providers": ["tmall"] }
```

### GET /providers

```json
{
  "ok": true,
  "providers": [
    { "id": "tmall", "name": "天猫精灵", "available": true, "description": "通过阿里云/本地桥接" }
  ]
}
```

### GET /discover?timeout=2500

```json
{
  "ok": true,
  "devices": [
    { "id": "tmall-001", "name": "客厅天猫精灵", "provider": "tmall", "canVolume": true, "online": true }
  ]
}
```

`provider` 必填（用于回传 play/control/status 时识别生态）；`id` 在同一插件内唯一；`canVolume`
供前端提示。

### POST /play

宿主会先生成**带局域网令牌的音频流地址**（本地曲目 `/api/music/stream` 或
`/api/speaker/audio` 转码流，在线曲目 `/api/proxy/stream`，都带 `ct`），再转发：

```json
{
  "device": { "id": "tmall-001", "name": "客厅天猫精灵", "provider": "tmall", "canVolume": true },
  "track": { "id": "...", "title": "...", "artists": ["..."] },
  "streamUrl": "http://192.168.1.10:54321/api/speaker/audio?id=...&ct=...",
  "mime": "audio/mpeg",
  "title": "晴天",
  "artist": "周杰伦"
}
```

插件只需让设备拉取 `streamUrl`；返回 `{ "ok": true }` 或 `{ "ok": false, "msg": "..." }`。
宿主会先对 `streamUrl` 做一次 `Range: bytes=0-0` 可达性探测；在线曲目失效会由宿主重新解析一次。

### POST /control

```json
{ "device": { "id": "tmall-001", "provider": "tmall" }, "action": "pause" }
```

`action` 可为 `pause / resume / play / stop / seek`（`seconds`）、`volume`（`volume`: 0–100）、
`getVolume`、`status`。返回 `{ "ok": true, "state": "...", "position": 1.2, "duration": 240, "volume": 30 }`。

### POST /status

```json
{ "device": { "id": "tmall-001", "provider": "tmall" } }
```

返回 `{ "ok": true, "state": "playing|paused|buffering|stopped|unknown", "position": 秒, "duration": 秒, "volume": 0-100 }`。

## 三、宿主已提供的配套

- 网页/电视/桌面端输出选择弹层会自动列出外置插件设备（标注「外置插件」）。
- 远程播放状态轮询、自动下一首、播放器音量同步对插件设备同样生效（`musicPlayer.ts` 的通用远端逻辑）。
- 「音响与输出」设置可固定本机局域网地址（`speaker-config.json: lanIp`），解决多网卡 / 容器 / 端口转发时
  插件或设备拉不到流的问题。
- 本地与在线曲目都可切「兼容转码 MP3」：宿主用已有 FFmpeg 插件转码缓存到 `cache/speaker-audio/`（在线曲目按曲目 id + URL 哈希缓存，首次可能较慢），
  通过带 `ct` 的 `/api/speaker/audio?id=...` 提供给 DLNA / 小爱 / 外置插件设备。

## 四、验证

`smoke/speaker_smoke.py` 内置一个假外置插件（`provider=tmall`），验证：
`/api/speaker/providers` 出现 `plugin:tmall`、`/api/speaker/discover` 汇总设备、
`play` 转发时带 `ct` 的 `streamUrl` 且 provider 还原为 `tmall`、`control/status` 转发成功。
