#!/bin/sh
# 构建 pyrt 插件（macOS）。对等 server/build-plugin-pyrt.ps1。
#
# 产物：build/plugins/pyrt/
#   ├── pyrt.py / requirements.txt / README.md
#   ├── scripts/base          ← `from base.spider import Spider` 的契约
#   ├── vendor/               ← pip --target 的依赖（含 C 扩展）
#   └── python/               ← 内嵌 CPython 3.12（python-build-standalone）
#
# 为什么内嵌解释器：vendor 里的 C 扩展绑定 cp312；用户机器的 python3 版本
# 不一致就是 ImportError，而日志要等 20 秒健康检查失败后才出现。
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
SRC="$ROOT/pyrt"
OUT="$ROOT/build/plugins/pyrt"
CACHE="$ROOT/build/.tmp/pyrt-dl"
ARCH="${ARCH:-x86_64}"
MIN_MACOS="${MIN_MACOS:-11.0}"
case "$MIN_MACOS" in *.*) ;; *) MIN_MACOS="${MIN_MACOS}.0" ;; esac
export MACOSX_DEPLOYMENT_TARGET="${MACOSX_DEPLOYMENT_TARGET:-$MIN_MACOS}"

[ -f "$SRC/pyrt.py" ] || { echo "缺 $SRC/pyrt.py" >&2; exit 1; }
[ -d "$SRC/scripts/base" ] || { echo "缺 scripts/base" >&2; exit 1; }

# ★ 每次全新 staging：源码里删掉的模块、旧 vendor 不会残留。
rm -rf "$OUT"
mkdir -p "$CACHE" "$OUT"

# python-build-standalone 的架构名是 aarch64 / x86_64，pip --platform 用 arm64 / x86_64。
# 实测（2026-12-01，1.3.8 arm64 腿）：传 arm64 进 grep 一条都匹配不到 → 静默跳过 pyrt。
case "$ARCH" in
    x86_64|x64)     PBS_ARCH="x86_64";  PIP_ARCH="x86_64"; EXPECT_ARCH="x86_64" ;;
    arm64|aarch64)  PBS_ARCH="aarch64"; PIP_ARCH="arm64";  EXPECT_ARCH="arm64" ;;
    *) echo "ARCH 只支持 x86_64 / arm64（收到：${ARCH}）" >&2; exit 2 ;;
esac

# 1) 内嵌 CPython（python-build-standalone，install_only 包）
PY="$OUT/python/bin/python3"
if [ ! -x "$PY" ]; then
    URL="${PBS_URL:-}"
    if [ -z "$URL" ]; then
        # GitHub API 有匿名限流（实测 403 rate limit），改从 release 页面抓：
        # latest 先重定向拿 tag，再取 expanded_assets 的资产名。
        TAG=$(curl -sIL -o /dev/null -w '%{url_effective}' --max-time 25 \
            https://github.com/astral-sh/python-build-standalone/releases/latest | sed 's#.*/tag/##')
        ASSET=$(curl -sL --max-time 30 \
            "https://github.com/astral-sh/python-build-standalone/releases/expanded_assets/$TAG" \
            | grep -o "cpython-3\.12[^\"]*-${PBS_ARCH}-apple-darwin-install_only\.tar\.gz" | head -1 || true)
        [ -n "$ASSET" ] && URL="https://github.com/astral-sh/python-build-standalone/releases/download/$TAG/$ASSET"
    fi
    [ -n "$URL" ] || { echo "找不到 CPython 3.12 (${ARCH} → PBS ${PBS_ARCH}) 下载地址，可设 PBS_URL 指定" >&2; exit 1; }
    # ★ 缓存文件名必须带架构：单 job 串行先跑 arm64 再跑 x86_64，共用 pbs.tar.gz 会让
    #   x64 复用 arm64 压缩包（1.8.1 实测踩坑：x64 pyrt zip 里 python3 是 arm64）。
    TGZ="$CACHE/pbs-${PBS_ARCH}.tar.gz"
    [ -f "$TGZ" ] || curl -L --fail --retry 3 -o "$TGZ" "$URL"
    rm -rf "$OUT/python"
    tar xzf "$TGZ" -C "$OUT"
    # install_only 包解出 python/ 目录
    [ -x "$PY" ] || { echo "解包后没有 python/bin/python3" >&2; exit 1; }
fi
file -b "$PY" | grep -q "$EXPECT_ARCH" || {
    echo "python3 架构不匹配：期望 ${EXPECT_ARCH}，实际 $(file -b "$PY")" >&2
    exit 1
}
echo "  python: $("$PY" -V 2>&1) ($EXPECT_ARCH)"

# 2) 依赖（vendor/，与解释器同架构且锁定最低系统版本 <= MIN_MACOS）
#    在 macOS 15/26 上通过 Rosetta 跑 x86_64 python3 时，platform.mac_ver() 返回宿主
#    版本，不传 --platform 会让 pip 下载需要 macOS 12+ 的 wheel；显式锁定 macosx_11_0_*。
PY_VER=$("$PY" -c 'import sys; print(f"{sys.version_info.major}.{sys.version_info.minor}")')
PY_ABI="cp$(printf '%s' "$PY_VER" | tr -d '.')"
PIP_MACOS=$(printf '%s' "$MIN_MACOS" | tr '.' '_')
rm -rf "$OUT/vendor"
"$PY" -m pip install --no-cache-dir --disable-pip-version-check \
    --only-binary=:all: \
    --platform "macosx_${PIP_MACOS}_${PIP_ARCH}" \
    --python-version "$PY_VER" \
    --implementation cp \
    --abi "$PY_ABI" \
    --target "$OUT/vendor" -r "$SRC/requirements.txt" 2>&1 | tail -5

# 3) 加载器与契约：整棵 server/pyrt 复制，排除测试、私有源目录和缓存。
#    scripts/py 是私有源内容，不进分发包；scripts/base 是基类契约。
cp -R "$SRC/." "$OUT/"
rm -rf "$OUT/tests" "$OUT/scripts/py" "$OUT/.git"
find "$OUT" -name '__pycache__' -type d -prune -exec rm -rf {} + 2>/dev/null || true
find "$OUT" -maxdepth 1 -name '.*' -exec rm -rf {} + 2>/dev/null || true
[ -f "$OUT/pyrt.py" ] || { echo "pyrt 载荷缺 pyrt.py" >&2; exit 1; }
[ -f "$OUT/scripts/base/spider.py" ] || { echo "pyrt 载荷缺 scripts/base" >&2; exit 1; }

# 4) manifest（mac 版：解释器在 python/bin/python3）
#    version 从 plugin-manifests/pyrt.manifest.json 读，禁止在本脚本再写一份。
VER=$(python3 - "$ROOT/plugin-manifests/pyrt.manifest.json" <<'PY'
import json, sys
with open(sys.argv[1], encoding='utf-8') as f:
    print(json.load(f)['version'])
PY
)
[ -n "$VER" ] || { echo "读不到 pyrt 版本" >&2; exit 1; }
cat > "$OUT/manifest.json" <<JSON
{
  "_comment": "pyrt（macOS 构建）：解释器随插件走（python-build-standalone 3.12），exec 指向 python/bin/python3；execFallback 保留系统 python3 以便排查。",
  "id": "pyrt",
  "name": "Python 运行时",
  "capability": "runtime",
  "required": false,
  "fatal": false,
  "version": "$VER",
  "exec": "python/bin/python3",
  "execFallback": ["python3"],
  "args": ["pyrt.py"],
  "cwd": ".",
  "port": 19331,
  "portFallback": [19332, 19333, 19334, 19335],
  "health": "/health",
  "healthExpect": "\"ok\":true",
  "healthTimeoutMs": 20000,
  "healthIntervalMs": 500,
  "autostart": true,
  "env": {
    "PYRT_PORT": "{port}",
    "PYRT_SCRIPTS": "{appData}/py-scripts"
  },
  "inject": {
    "target": "{appData}/data/policy.json",
    "key": "pyRuntimeAddr",
    "value": "http://127.0.0.1:{port}",
    "force": true
  }
}
JSON

# 5) 自检：源脚本依赖的纯 Python 与 C 扩展包（含 lxml / pyquery）
PYTHONPATH="$OUT/vendor" "$PY" -c "import requests, bs4, Crypto, lxml.etree, pyquery; print('  vendor ok')"

SIZE=$(du -sm "$OUT" | cut -f1)
echo "完成: $OUT (${SIZE}MB)"
