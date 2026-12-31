# Web / Docker

::: tip 小白三步
1. 准备一台常开的电脑 / NAS 并装好 Docker；
2. 按下面命令下载启动文件并启动服务；
3. 浏览器打开 `http://<主机IP>:30010` → 设置 →「搜索与源」→ 导入源包。
:::

用 Docker 一次启动整套服务：浏览器打开 `30010` 就能用，PC / TV 等客户端也可以连这里的后端。
一套服务同时服务浏览器、手机、TV 与桌面客户端；技术组成见 [Docker 部署](/dev/docker)。

> 不确定装哪个？先看 [快速开始 · 路线选择](/guide/quick-start#路线选择)。

## 装好它

前置：Docker 24+ 与 Compose 插件；一台能长期开着、有 2 GB 可用内存的机器（NAS / 小主机 / 服务器）。

**最快路径**（下载编排文件 → 起服务 → 打开 → 导入源包）：

```bash
mkdir meow && cd meow
curl -O https://upchr.github.io/meow/docker-compose.yml
docker compose up -d
```

浏览器打开 `http://<主机IP>:30010`。首次只有少量内置入口（豆瓣、内置红果短剧、哔哩哔哩等），按 [导入源包](/guide/source-pack) 导入后才会增加你的站点。
数据写在当前目录的 `./data/`；默认值都内联在编排文件里，这一步**不需要 `.env`**。

::: details 改端口 / 版本 / 绑定地址时：建 `.env` 覆盖

同目录建 `.env`，只写要改的项；查看生效值用 `docker compose config`。
变量按「宿主侧 → 容器内 → 高级」分组，完整注释以仓库 [`.env.example`](https://github.com/upchr/meow/blob/main/deploy/docker/.env.example) 为准。

**A · 宿主侧**（不进容器）

| 变量 | 作用 | 默认 |
|---|---|---|
| `MEOW_VERSION` | web + apiserver 镜像 tag | `latest`（跟随最新发布；要固定才填） |
| `DRPY_VERSION` | drpy tag，**独立版本线**，不要跟着 `MEOW_VERSION` 改 | 编排内钉死的版本 |
| `PYRT_VERSION` | pyrt tag，**独立版本线**，不要跟着 `MEOW_VERSION` 改 | `latest` |
| `WEB_PORT` | 浏览器访问端口 | `30010` |
| `APISERVER_BIND` / `APISERVER_PORT` | 后端绑定地址与端口 | `127.0.0.1` / `30011` |
| `DANMU_BIND` / `DANMU_API_PORT` | 弹幕服务绑定地址与端口 | `127.0.0.1` / `30012` |
| `DANMU_API_IMAGE` | 弹幕服务镜像（官方，不从本仓库构建） | `logvar/danmu-api:…` |
| `WEB_IMAGE` / `APISERVER_IMAGE` | 自定义镜像全名 | 留空用 `chrplus/meow-*` |

**B · 容器内**（会被传进容器）

| 变量 | 作用 | 默认 |
|---|---|---|
| `MEOW_APISERVER` | web 的 `/api` 反代目标；连外部后端改成绝对地址 | `http://apiserver:9979` |
| `MEOW_DANMAKU_API` | 后端要用的弹幕聚合地址；**不用就置空写 `MEOW_DANMAKU_API=`**（容器里 `127.0.0.1` 指容器自己） | `http://danmu_api:9321` |
| `MEOW_AUTH_TOKEN` | 写操作令牌（收藏/配置/片库/缓存/转码）。设了之后前端要填同一个值 | 空（关闭鉴权） |
| `MEOW_LIBRARY_ROOTS` | 片库「选择目录」可浏览的根，冒号分隔的容器内路径，如 `/media:/downloads` | 空（提示未挂载） |
| `DANMU_SOURCE_ORDER` | 弹幕来源顺序 | 内置 8 个来源 |
| `APISERVER_JAVA_OPTS` | JVM 参数，含 `sun.jnu.encoding=UTF-8`（中文路径必须） | `-Xms64m -Xmx512m …` |

**C · CORS 与源服务**（一般不用改）

| 变量 | 作用 | 默认 |
|---|---|---|
| `MEOW_CORS` | `*` 任意来源 / `none` 只放本机与壳 / 逗号分隔的完整 Origin | `*` |
| `MEOW_SOURCES_IMAGE` / `MEOW_SOURCES_BASE` / `MEOW_SOURCES_PORT` | 独立源服务镜像与可选对外地址；`MEOW_SOURCES_BASE` 默认留空 = 按请求 Host 自动生成，不用填 IP | 见 `.env.example` |

`MEOW_DATA` 在容器内固定 `/data`，不通过 `.env` 改；宿主目录由编排的 bind mount 决定，换位置要编辑编排文件。

**镜像 tag**：默认 `latest`，新机器 `up -d` 直接拿到最新发布；要固定版本就在 `.env` 写 `MEOW_VERSION=<版本>`
（填你要固定到的那个版本号，见 [下载与版本](/reference/downloads)）。升级要显式 `docker compose pull`（`up -d` 不会重新拉已有镜像）。

**注意**：`MEOW_DANMAKU_API=` 与不写不一样——不写会回退默认值，显式写空串才表示「不用聚合服务」；
没起 `danmu_api` 又没置空时，每个弹幕请求都会先等一次超时才降级。

:::

### 另一种装法：clone 仓库（要改配置 / 自己构建时用）

```bash
git clone https://github.com/upchr/meow.git
cd meow/deploy/docker
```

然后二选一：

```bash
cp .env.example .env && docker compose up -d              # 拉 Registry 上的预编译镜像（推荐）
docker compose -f docker-compose.build.yml up -d --build   # 或：在本地把源码编译进镜像
```

与「直接下编排文件」的区别只是多了一份仓库与示例配置；项目名与容器名一致，两种方式无缝切换。
仓库构建的四个镜像（web / apiserver / drpy / pyrt）都支持 amd64 + arm64，Docker 按本机架构自动选；弹幕聚合官方镜像同为双架构。

::: details 只想起一部分容器

```bash
docker compose up -d                             # 全部都起
docker compose up -d apiserver drpy pyrt danmu_api  # 只起后端，给 TV / 别的客户端
docker compose up -d web                         # 只起前端，连远端后端
```

只起前端连别的后端：`.env` 里设 `MEOW_APISERVER=http://192.0.2.10:30011` 再 `up -d web`。
不用聚合服务时把 `MEOW_DANMAKU_API` 置空，省一个容器。

:::

## 装好之后

::: tip 接下来：导入源包
容器起来只是有了「播放器」，站点（搜索 / 详情 / 播放地址）来自源包；导入后首页才有内容。
步骤见 [导入源包](/guide/source-pack)。
:::

### 提供后端能力

Web / Docker 这套服务**本身就是一个后端**：浏览器打开 `http://<主机IP>:30010` 即可直接使用，不需要像客户端那样再选「本机后端 / 连接后端」。

PC、TV、手机等其他端想共用它时，在对应客户端选择「连接后端」，填它的**后端地址**即可；各端安装见 [快速开始 · 路线选择](/guide/quick-start#路线选择) 或对应安装页。

### 局域网访问与令牌

默认 `apiserver`、`drpy` 与 `danmu_api` 只绑 `127.0.0.1`，正常访问统一走 web 的 nginx 反代；`pyrt` 当前 compose 仍映射宿主 `0.0.0.0:30014`，公网部署需在防火墙拦截 30014。
TV / 手机直连后端要三件事：**`APISERVER_BIND=0.0.0.0`**、
**设 `MEOW_AUTH_TOKEN`**（否则同网段任何人都能清空你的收藏与配置）、
**客户端在设置 →「连接」→「写操作令牌」填同一个值**（令牌只注入后端，web 不转发，不填会 401）。
只在可信网络这么做；公网暴露走反向代理 + HTTPS。

PC / TV 的填写位置见 [PC 桌面端 · 连接后端](/guide/pc#方式二-连接后端) 与 [TV · 连接后端](/guide/tv#方式二-连接后端)。

装不上 / 起不来：见 [常见问题 · Docker 专项](/guide/faq#docker-专项)。

### 手机遥控网页

在电视或电脑浏览器打开猫窝，手机访问同一网址，点底栏「遥控器」。也可直接打开 `/remote.html`。

**可信内网免扫码**。仅当访问此服务的所有设备都可信时，才给 API 服务设置 `MEOW_REMOTE_ORIGIN`，填写网页的完整来源，例如 `https://tv.example.lan`，末尾不加斜杠。大屏自动上线，手机自动连接唯一的 TV。多台在线时，按大屏顶栏「手机遥控」中显示的 TV 编号选择。要暂停控制，在大屏点击「停止接受遥控」。

开启后，能访问服务的设备可查看当前播放状态并操作大屏，包括设置和 AI。来源检查只能隔离其他网页，请用网络访问控制限制访问范围。不要在公网服务开启免扫码。

**默认扫码模式**。未启用免扫码时，按以下步骤连接。

1. 在电脑或电视浏览器打开手机也能访问的猫窝网址。用局域网地址或域名，避免用 `localhost`。后端开启鉴权时，先在大屏的「设置 → 连接」保存写操作令牌。
2. 点击大屏顶栏设置旁的「手机遥控」图标，用手机相机扫描二维码。二维码两分钟内有效，只能配对一次。手机无需填写大屏的令牌。
3. 用方向键和 OK 操作页面，也可以在手机上搜索影片、选集。点击「AI 助手」会在大屏打开助手，手机输入问题后点「发送」，回答显示在大屏上。播放时可暂停、切集、切台和调节播放器音量。部分浏览器首次有声播放需要在大屏点击一次播放。

两端通过现有猫窝 API 传递按键和播放状态，无需额外开放端口。大屏保持页面打开，手机可以锁屏。用同一手机浏览器重新打开 `/remote.html` 可恢复控制。大屏刷新后会在原标签页重连，服务重启后需要重新扫码。

配对后手机可以操作当前页面，包括设置。只给信任的手机扫码。用完后，在手机底部或大屏「手机遥控」窗口点击「解除配对」。

## 相关文档

- 升级镜像（换版本号、data 不覆盖）：[升级与迁移](/guide/upgrade)
- 导入源包：[导入源包](/guide/source-pack)
- 代理 / 网络出口：[连接与网络 · 代理](/guide/network#代理)
- 容器细节与完整排障：开发文档 [Docker 部署](/dev/docker)
- 令牌与 CORS 的完整说明：[.env.example](https://github.com/upchr/meow/blob/main/deploy/docker/.env.example) 的注释是最终依据
- 源服务（默认源包 / 换自己的源包）：[源服务镜像（使用 / 自制）](/ecosystem/source-service)
- 记不住设置在哪：[设置速查](/guide/quick-start#设置速查)
