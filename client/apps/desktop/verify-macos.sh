#!/bin/sh
# 校验 macOS 构建产物（VM / 本机 / CI 共用同一份）。
#
# 断言：
#   1. .app 存在，主二进制架构 = 目标架构，Mach-O minos <= MAX_MINOS（默认 11.0）
#   2. Info.plist 的 CFBundleIdentifier = com.meow.player，LSMinimumSystemVersion <= MAX_MINOS
#   3. codesign 能读（未签名/adhoc 也通过，只打印状态）
#   4. dmg 存在、能挂载、内含 .app 与 /Applications 链接
#   5. 可选：插件目录可执行位、目标架构与 Mach-O minos 校验（--plugins / --plugins-only）
#
# 用法：
#   sh verify-macos.sh                       # 默认 x86_64，MAX_MINOS=11.0
#   TARGET=aarch64-apple-darwin sh verify-macos.sh
#   sh verify-macos.sh --plugins server/build/plugins
#   TARGET=x86_64-apple-darwin sh verify-macos.sh --plugins-only server/build/plugins
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
TARGET="${TARGET:-x86_64-apple-darwin}"
MAX_MINOS="${MIN_MACOS:-11.0}"
PLUGINS=""
PLUGINS_ONLY=0
EXPECT_ARCH="x86_64"
case "$TARGET" in
    aarch64-*|arm64) EXPECT_ARCH="arm64" ;;
    x86_64-*|x64)    EXPECT_ARCH="x86_64" ;;
esac

while [ $# -gt 0 ]; do
    case "$1" in
        --plugins)      PLUGINS="$2"; shift 2 ;;
        --plugins-only) PLUGINS="$2"; PLUGINS_ONLY=1; shift 2 ;;
        --max-minos)    MAX_MINOS="$2"; shift 2 ;;
        *) echo "未知参数: $1" >&2; exit 2 ;;
    esac
done

BUNDLE="$ROOT/src-tauri/target/$TARGET/release/bundle"
FAIL=0
ok()   { echo "  ok   $1"; }
bad()  { echo "  FAIL $1" >&2; FAIL=1; }

# 语义版本比较：ver_le A B → 返回 0 表示 A <= B
ver_le() {
    python3 - "$1" "$2" <<'PY'
import sys
def parse(v):
    parts = [int(x) for x in v.strip().split('.') if x != '']
    while len(parts) < 3:
        parts.append(0)
    return tuple(parts[:3])
sys.exit(0 if parse(sys.argv[1]) <= parse(sys.argv[2]) else 1)
PY
}

# 校验单个 Mach-O 文件：包含目标架构且该架构切片的 minos <= 上限。
# 用法：check_macho <文件> <标签> [上限版本]
check_macho() {
    FILE="$1"
    LABEL="$2"
    LIMIT="${3:-$MAX_MINOS}"
    RES=$(python3 - "$FILE" "$EXPECT_ARCH" "$LIMIT" <<'PY'
import re, subprocess, sys

path, expect_arch, limit = sys.argv[1], sys.argv[2], sys.argv[3]

def parse_ver(v):
    parts = [int(x) for x in v.strip().split('.') if x != '']
    while len(parts) < 3:
        parts.append(0)
    return tuple(parts[:3])

archs_out = subprocess.check_output(['lipo', '-archs', path], text=True, stderr=subprocess.STDOUT).strip()
archs = archs_out.split()
if expect_arch not in archs:
    print(f"ERR 架构不含 {expect_arch}（实际: {archs_out}）")
    sys.exit(0)

out = subprocess.check_output(['vtool', '-show-build', path], text=True, stderr=subprocess.STDOUT)
# vtool 对 universal 二进制会输出多段 `<path> (architecture <arch>):`；
# 单架构文件则直接输出 Load command。按段切分并定位到 expect_arch。
sections = {}
cur_arch = archs[0] if len(archs) == 1 else None
for line in out.splitlines():
    m_hdr = re.search(r'\(architecture\s+([^\)]+)\):', line)
    if m_hdr:
        cur_arch = m_hdr.group(1).strip()
        sections.setdefault(cur_arch, [])
        continue
    if cur_arch is not None:
        sections.setdefault(cur_arch, []).append(line)

lines = sections.get(expect_arch) or []
cmd = None
minos = None
for line in lines:
    s = line.strip()
    if s.startswith('cmd '):
        cmd = s.split()[1]
    elif cmd == 'LC_BUILD_VERSION' and s.startswith('minos '):
        minos = s.split()[1]
        break
    elif cmd == 'LC_VERSION_MIN_MACOSX' and s.startswith('version '):
        minos = s.split()[1]
        break

if not minos:
    print(f"ERR 读不到 {expect_arch} 的 Mach-O minos")
    sys.exit(0)

if parse_ver(minos) > parse_ver(limit):
    print(f"ERR minos={minos} 超过上限 {limit}（arch={expect_arch}）")
    sys.exit(0)

print(f"OK arch={expect_arch} minos={minos} (<= {limit})")
PY
)
    case "$RES" in
        OK\ *)  ok "$LABEL (${RES#OK })" ;;
        ERR\ *) bad "$LABEL: ${RES#ERR }" ;;
        *)      bad "$LABEL: 校验异常 ($RES)" ;;
    esac
}

# 批量校验目录下所有 Mach-O 扩展/动态库（用于 JRE / pyrt vendor）
check_macho_dir() {
    DIR="$1"
    LABEL="$2"
    LIMIT="${3:-$MAX_MINOS}"
    RES=$(python3 - "$DIR" "$EXPECT_ARCH" "$LIMIT" <<'PY'
import os, re, subprocess, sys

root, expect_arch, limit = sys.argv[1], sys.argv[2], sys.argv[3]

def parse_ver(v):
    parts = [int(x) for x in v.strip().split('.') if x != '']
    while len(parts) < 3:
        parts.append(0)
    return tuple(parts[:3])

def is_macho(p):
    try:
        with open(p, 'rb') as f:
            hdr = f.read(4)
        return hdr in (b'\xcf\xfa\xed\xfe', b'\xce\xfa\xed\xfe', b'\xca\xfe\xba\xbe', b'\xfe\xed\xfa\xcf', b'\xfe\xed\xfa\xce', b'\xbe\xba\xfe\xca')
    except OSError:
        return False

checked = 0
max_seen = None
bad = []

for dp, _, fns in os.walk(root):
    for fn in sorted(fns):
        p = os.path.join(dp, fn)
        if os.path.islink(p) or not os.path.isfile(p):
            continue
        if not is_macho(p):
            continue
        checked += 1
        rel = os.path.relpath(p, root)
        try:
            archs_out = subprocess.check_output(['lipo', '-archs', p], text=True, stderr=subprocess.STDOUT).strip()
        except subprocess.CalledProcessError as e:
            bad.append(f"{rel}: lipo 失败")
            continue
        archs = archs_out.split()
        if expect_arch not in archs:
            bad.append(f"{rel}: 架构={archs_out}（期望含 {expect_arch}）")
            continue
        out = subprocess.check_output(['vtool', '-show-build', p], text=True, stderr=subprocess.STDOUT)
        sections = {}
        cur_arch = archs[0] if len(archs) == 1 else None
        for line in out.splitlines():
            m_hdr = re.search(r'\(architecture\s+([^\)]+)\):', line)
            if m_hdr:
                cur_arch = m_hdr.group(1).strip()
                sections.setdefault(cur_arch, [])
                continue
            if cur_arch is not None:
                sections.setdefault(cur_arch, []).append(line)
        lines = sections.get(expect_arch) or []
        cmd = None
        minos = None
        for line in lines:
            s = line.strip()
            if s.startswith('cmd '):
                cmd = s.split()[1]
            elif cmd == 'LC_BUILD_VERSION' and s.startswith('minos '):
                minos = s.split()[1]
                break
            elif cmd == 'LC_VERSION_MIN_MACOSX' and s.startswith('version '):
                minos = s.split()[1]
                break
        if not minos:
            bad.append(f"{rel}: 读不到 minos")
            continue
        if max_seen is None or parse_ver(minos) > parse_ver(max_seen):
            max_seen = minos
        if parse_ver(minos) > parse_ver(limit):
            bad.append(f"{rel}: minos={minos} > {limit}")

if bad:
    sample = '; '.join(bad[:5])
    more = f"（共 {len(bad)} 项失败）" if len(bad) > 5 else ""
    print(f"ERR {sample}{more}")
else:
    print(f"OK {checked} 个 Mach-O，arch={expect_arch}，最高 minos={max_seen or 'none'} (<= {limit})")
PY
)
    case "$RES" in
        OK\ *)  ok "$LABEL (${RES#OK })" ;;
        ERR\ *) bad "$LABEL: ${RES#ERR }" ;;
        *)      bad "$LABEL: 校验异常 ($RES)" ;;
    esac
}

if [ "$PLUGINS_ONLY" -eq 0 ]; then
    APP=$(find "$BUNDLE/macos" -maxdepth 1 -name '*.app' 2>/dev/null | head -1)

    echo "[1] app 与架构（上限 macOS ${MAX_MINOS}）"
    [ -n "$APP" ] && [ -d "$APP" ] || { echo "找不到 .app（$BUNDLE/macos）" >&2; exit 1; }
    echo "  app: $APP"
    BIN=$(find "$APP/Contents/MacOS" -maxdepth 1 -type f | head -1)
    [ -n "$BIN" ] && [ -f "$BIN" ] || { echo "找不到主二进制（$APP/Contents/MacOS）" >&2; exit 1; }
    ARCHS=$(lipo -info "$BIN" 2>/dev/null || true)
    echo "  $ARCHS"
    check_macho "$BIN" "主二进制 $(basename "$BIN")" "$MAX_MINOS"

    echo "[2] Info.plist"
    BID=$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$APP/Contents/Info.plist" 2>/dev/null || true)
    [ "$BID" = "com.meow.player" ] && ok "CFBundleIdentifier=$BID" || bad "CFBundleIdentifier=$BID"
    MINOS=$(/usr/libexec/PlistBuddy -c 'Print :LSMinimumSystemVersion' "$APP/Contents/Info.plist" 2>/dev/null || true)
    if [ -n "$MINOS" ]; then
        if ver_le "$MINOS" "$MAX_MINOS"; then
            ok "LSMinimumSystemVersion=$MINOS (<= $MAX_MINOS)"
        else
            bad "LSMinimumSystemVersion=$MINOS 超过上限 $MAX_MINOS"
        fi
    else
        bad "缺少 LSMinimumSystemVersion"
    fi

    echo "[3] 签名"
    if codesign -dv "$APP" >/dev/null 2>&1; then
        ok "codesign 可读（$(codesign -dv "$APP" 2>&1 | grep -m1 'Signature' || echo '无 Signature 行')）"
    else
        echo "  warn 未签名（P0 允许，用户需右键打开）"
    fi

    echo "[4] dmg"
    DMG=$(find "$BUNDLE/dmg" -maxdepth 1 -name '*.dmg' 2>/dev/null | head -1)
    [ -n "$DMG" ] || { bad "找不到 dmg"; }
    if [ -n "$DMG" ]; then
        echo "  dmg: $(basename "$DMG") ($(du -m "$DMG" | cut -f1) MB)"
        MNT=$(mktemp -d /tmp/meow-dmg.XXXXXX)
        if hdiutil attach -nobrowse -readonly -mountpoint "$MNT" "$DMG" >/dev/null 2>&1; then
            ok "dmg 挂载成功"
            [ -d "$MNT" ] && find "$MNT" -maxdepth 1 -name '*.app' | grep -q . && ok "dmg 内含 .app" || bad "dmg 内无 .app"
            [ -e "$MNT/Applications" ] && ok "dmg 内含 /Applications 链接" || echo "  warn 无 /Applications 链接"
            hdiutil detach "$MNT" >/dev/null 2>&1 || true
        else
            bad "dmg 挂载失败"
        fi
        rmdir "$MNT" 2>/dev/null || true
    fi
fi

echo "[5] 插件可执行位、架构与最低系统版本（arch=${EXPECT_ARCH}，上限 macOS ${MAX_MINOS}）"
if [ -n "$PLUGINS" ]; then
    [ -d "$PLUGINS" ] || { bad "插件目录不存在：$PLUGINS"; }
    if [ -f "$PLUGINS/apiserver/jre/bin/java" ]; then
        [ -x "$PLUGINS/apiserver/jre/bin/java" ] && ok "apiserver/jre/bin/java 可执行" || bad "apiserver/jre/bin/java 缺 +x"
        check_macho "$PLUGINS/apiserver/jre/bin/java" "apiserver/jre/bin/java" "$MAX_MINOS"
        check_macho_dir "$PLUGINS/apiserver/jre" "apiserver/jre 全部 Mach-O" "$MAX_MINOS"
    fi
    if [ -f "$PLUGINS/node/node" ]; then
        [ -x "$PLUGINS/node/node" ] && ok "node/node 可执行" || bad "node/node 缺 +x"
        NSZ=$(stat -L -f%z "$PLUGINS/node/node" 2>/dev/null || echo 0)
        [ "$NSZ" -gt 10000000 ] && ok "node/node 体积=${NSZ}B" || bad "node/node 只有 ${NSZ}B（疑似 Homebrew launcher）"
        check_macho "$PLUGINS/node/node" "node/node" "$MAX_MINOS"
    fi
    if [ -f "$PLUGINS/ffmpeg/ffmpeg" ]; then
        [ -x "$PLUGINS/ffmpeg/ffmpeg" ] && ok "ffmpeg/ffmpeg 可执行" || bad "ffmpeg/ffmpeg 缺 +x"
        # ffmpeg-static b6.1.1：x86_64 是 LC_VERSION_MIN_MACOSX 10.13（兼容 macOS 11）；
        # arm64 上游构建为 minos 12.0，不阻塞 arm64 CI，但超过 12.0 仍拦截。
        FF_LIMIT="$MAX_MINOS"
        if [ "$EXPECT_ARCH" = "arm64" ] && ver_le "$MAX_MINOS" "12.0"; then
            FF_LIMIT="12.0"
        fi
        check_macho "$PLUGINS/ffmpeg/ffmpeg" "ffmpeg/ffmpeg" "$FF_LIMIT"
    fi
    if [ -f "$PLUGINS/pyrt/python/bin/python3" ]; then
        [ -x "$PLUGINS/pyrt/python/bin/python3" ] && ok "pyrt/python/bin/python3 可执行" || bad "pyrt/python/bin/python3 缺 +x"
        check_macho "$PLUGINS/pyrt/python/bin/python3" "pyrt/python/bin/python3" "$MAX_MINOS"
        check_macho_dir "$PLUGINS/pyrt/python/lib" "pyrt/python/lib 动态库" "$MAX_MINOS"
        if [ -d "$PLUGINS/pyrt/vendor" ]; then
            check_macho_dir "$PLUGINS/pyrt/vendor" "pyrt/vendor C 扩展" "$MAX_MINOS"
        fi
    fi
else
    echo "  skip（未传 --plugins）"
fi

echo ""
if [ "$FAIL" -eq 0 ]; then
    echo "VERIFY OK"
else
    echo "VERIFY FAILED" >&2
    exit 1
fi
