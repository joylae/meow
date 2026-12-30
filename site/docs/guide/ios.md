# iPhone / iPad

::: tip 小白三步
1. 选安装方式：不想折腾签名 → 用 **Safari 添加到主屏幕**；想装独立 App → 走 **自签侧载**；
2. 装好并打开：Safari 直接打开后端地址；独立 App 用 SideStore / LiveContainer / Sideloadly 安装 `Meow-unsigned.ipa`（免费 Apple ID，7 天续签）；
3. 导入源包：独立 App 在 设置 →「搜索与源」导入；Safari 方式在后端导入。
:::

iPhone / iPad 有独立客户端，但官方只发布**未签名**的 `Meow-unsigned.ipa`，需要用自己的 Apple ID 签一次名才能装；不想签名就用 Safari 方案，功能一样。客户端自带后端，**不用**另起 Docker 或 PC 后端，装好导入源包就能用。

## 装好它

### 安装方式 A：自签侧载（推荐装独立 App）

支持 URL 安装的侧载工具（LiveContainer / SideStore / Sideloadly 等）**直接填这条**：

```text
https://github.com/upchr/meow/releases/latest/download/Meow-unsigned.ipa
```

没法复制 URL 时，直接点 [下载 IPA](https://github.com/upchr/meow/releases/latest/download/Meow-unsigned.ipa)。

固定名始终指向最新版，不用换版本号。Releases 里同时有版本化的 `MeowTV_03_ios_<版本>.ipa`
（与固定名是同一个包）；固定名暂时取不到时，复制版本化那条的下载地址。想先下载再导入也行，文件在同一页。

<img src="/screenshots/ios-release-assets.png" alt="Releases 页：altstore-source.json 是侧载商店源；Meow-unsigned.ipa 是固定名、始终指向最新的未签名 IPA" width="3093" height="392" loading="lazy" decoding="async">

<img src="/screenshots/ios-release-versioned.png" alt="Releases 页的版本化 IPA：MeowTV_03_ios_<版本>.ipa，与固定名 Meow-unsigned.ipa 是同一个包" width="3051" height="564" loading="lazy" decoding="async">

**从源安装（SideStore / LiveContainer 推荐）**：不想每次手填 URL，就把下面这条源加到
SideStore 或 LiveContainer，之后在应用的「Browse / 源」里直接装、也能收到更新提示：

```text
https://github.com/upchr/meow/releases/latest/download/altstore-source.json
```

- 源里是**每个版本一条**记录：各带该版本自己的 IPA、版本号、更新说明（来自 CHANGELOG）。
  装新版本、回退旧版本都从同一条源里选，不用换地址。
- 测试包走独立通道：SideStore 设置 → **Beta Updates** 打开、轨道选 `nightly`，
  源里会多出 `x.y.z-nightly` 那条（固定链接，每次 CI 覆盖；不开 Beta 看不到）。
- SideStore：设置 → Sources → 加号 → 粘贴上面的源地址。
- LiveContainer：用带 SideStore 的版本（`LiveContainer+SideStore.ipa`），
  在 SideStore 里加同一个源，装好后从 LiveContainer 里启动。
- 上面那条取不到时（最新 Release 里暂时没有该资产），用镜像地址：
  `https://raw.githubusercontent.com/upchr/meow/updates/altstore-source.json`

<div class="mw-shot-row">
  <img src="/screenshots/ios-sideload-add-source.png" alt="侧载商店「添加源」：在手动添加里填入 Meow 的 altstore-source.json 地址，点「添加源」" width="1280" height="2781" loading="lazy" decoding="async">
  <img src="/screenshots/ios-sideload-source-list.png" alt="侧载商店「源」页：猫窝 Meow 源下出现 1.5.3 的猫窝条目（com.meow.player.ios），右侧是「安装」" width="1280" height="2781" loading="lazy" decoding="async">
</div>

源不可用时退回上面的 IPA 直链，两种方式装的是同一个包。

1. 按 [LiveContainer / SideStore 侧载教程](https://livecontainer.github.io/zh-CN/docs/installation/lc_sidestore)
   装：一个免费 Apple ID 就够，签名 **7 天有效**，过期重签；付费开发者账号可到 1 年。
2. 首次打开若提示「未受信任的开发者」：设置 → 通用 → VPN 与设备管理 → 信任对应描述文件。

**手动装 IPA（不走源）**：已经下好文件时，在侧载商店的「App」页点右上角 `+`：

| 菜单项 | 填什么 |
|---|---|
| 通过 IPA 文件安装 | 选本地已下载的 `.ipa` 文件 |
| 通过链接安装 | `https://github.com/upchr/meow/releases/latest/download/Meow-unsigned.ipa`（固定名，始终最新） |

<img src="/screenshots/ios-sideload-apps.png" alt="侧载商店「App」页：右上角 + 号展开安装入口，下面列着已安装的应用" width="1280" height="2781" class="mw-phone" loading="lazy" decoding="async">

<img src="/screenshots/ios-sideload-install-menu.png" alt="安装入口展开后两项：通过 IPA 文件安装、通过链接安装" width="1266" height="349" loading="lazy" decoding="async">

::: tip 为什么没有直接能装的包
iOS 装 App 必须签名。项目没有付费开发者账号，也不上 App Store，
所以只能发未签名 IPA，由你自己签——这是平台限制，不是包坏了。
:::

### 安装方式 B：Safari + 添加到主屏幕（不装 App）

不装 App 也能用：Safari 打开后端地址（`http://<后端 IP>:30010`），
「分享 → 添加到主屏幕」，以后从主屏图标进无地址栏全屏。
这种方式要另有一台机器跑后端（Docker / PC / 飞牛），见 [Web / Docker](/guide/web-docker)。

## 装好之后

两种用法，二选一：

| | 方式一：端内后端（推荐） | 方式二：连接后端 |
|---|---|---|
| 谁来干活 | iPhone / iPad 自带后端 | 同一 Wi-Fi 的 PC / NAS / Docker 后端跑，手机只当播放器 |
| 适合谁 | 只在手机上用，最省事 | 已有后端，或手机 / 电脑 / 电视想共用同一后端，共享源和播放进度 |
| 好处 | 不依赖别的设备，装好导入源包就能用 | 手机压力小，源包只维护一份，功能最全 |
| 限制 | 加密 / 加固源包等平台边界（见已知限制） | 后端设备需要开着，手机能连到它 |

### 方式一：端内后端（推荐）

IPA 自带后端和播放能力，不用连别的设备。

1. 打开 App → 设置 →「搜索与源」→「配置地址」填源包地址并点「读取」，或点「选本地包」选文件（会自动读取预览）→ 点「确认导入」（和 PC 一样）。
2. 首页出现分类就说明导入成功。
3. 搜索、详情、播放都走本机；播放默认用客户端自带播放器，控制栏与弹幕仍是网页界面。

**加密 / 加固源包**：只有部分类型能在 iPhone / iPad 上直接解密运行，纯 32 位包或需要额外转发的壳包不支持；具体边界见 [已知限制](/reference/limits#在-iphone-和-ipad-上)。

**排障**：设置 → 运行日志 → 右上角**诊断中心**，可看网络体检、一键排查结果与站点状态，支持复制 / 导出诊断包。

### 方式二：连接后端

iOS 客户端默认使用端内后端（`127.0.0.1:9978`）；想用同一 Wi-Fi 的 PC / NAS / Docker 后端：

**设置 →「连接」→「后端地址」** 填对应后端地址，保存后壳会重建注入脚本并刷新；切回端内时自动对齐端内运行时。

Safari 方式没有端内后端，始终连这套后端，源包在后端导入。

::: tip 接下来：导入源包
独立 App 在客户端内导入源包；Safari / 连接后端方式在后端导入。
步骤见 [导入源包](/guide/source-pack)。
:::

**远程调试**：排障时可在「设置 → 维护 → 调试」临时打开远程调试，让同一 Wi-Fi 的 PC 带令牌直连网关；App 切后台会被系统挂起。

平台边界（转码、格式、加密源、当后端等）见 [已知限制 · 在 iPhone 和 iPad 上](/reference/limits#在-iphone-和-ipad-上)。
装不上 / 起不来：见 [常见问题 · 安装与启动](/guide/faq#安装与启动)。

## 相关

- 导入源包：[导入源包](/guide/source-pack)
- 下载与版本：[下载与版本](/reference/downloads)
- 后续计划（含 iOS 改进项）：[应用计划](/reference/roadmap)
- 平台边界：[已知限制](/reference/limits)
- 技术契约（开发者）：[iOS 端接入](/dev/ios-integration)
- 记不住设置在哪：[设置速查](/guide/quick-start#设置速查)
