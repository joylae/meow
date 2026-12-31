import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { describe, expect, it } from 'vitest'

const ROOT = join(__dirname, '..', '..', '..', '..')
const read = (rel: string) => readFileSync(join(ROOT, rel), 'utf8')

describe('macOS 打包系统版本兼容（macOS 11 Big Sur 基线）', () => {
  it('tauri.macos.conf.json 显式声明 minimumSystemVersion=11.0', () => {
    const conf = JSON.parse(read('client/apps/desktop/src-tauri/tauri.macos.conf.json')) as {
      bundle?: { macOS?: { minimumSystemVersion?: string } }
    }
    expect(conf.bundle?.macOS?.minimumSystemVersion).toBe('11.0')
  })

  it('build-macos.sh 锁定 MACOSX_DEPLOYMENT_TARGET、HFS+ DMG 且 SKIP_PLUGINS 不串验插件目录', () => {
    const sh = read('client/apps/desktop/build-macos.sh')
    expect(sh).toContain('MIN_MACOS="${MIN_MACOS:-11.0}"')
    expect(sh).toContain('export MACOSX_DEPLOYMENT_TARGET="${MACOSX_DEPLOYMENT_TARGET:-$MIN_MACOS}"')
    expect(sh).toContain('hdiutil create -volname "Meow" -fs HFS+')
    expect(sh).toContain('if [ "$SKIP_PLUGINS" = "1" ]; then')
    expect(sh).toContain('TARGET="$TARGET" MIN_MACOS="$MIN_MACOS" sh "$ROOT/verify-macos.sh"')
  })

  it('verify-macos.sh 强制校验 Info.plist、Mach-O 架构与 minos 并支持 --plugins-only', () => {
    const sh = read('client/apps/desktop/verify-macos.sh')
    expect(sh).toContain('--plugins-only')
    expect(sh).toContain('vtool')
    expect(sh).toContain('lipo')
    expect(sh).toContain('LC_BUILD_VERSION')
    expect(sh).toContain('LC_VERSION_MIN_MACOSX')
    expect(sh).toContain('LSMinimumSystemVersion')
    expect(sh).toContain('pyrt/python/bin/python3')
    expect(sh).toContain('pyrt/vendor')
  })

  it('pyrt macOS 构建脚本按架构分缓存并锁定 pip macOS 11 wheel', () => {
    const sh = read('server/build-plugin-pyrt-macos.sh')
    expect(sh).toContain('TGZ="$CACHE/pbs-${PBS_ARCH}.tar.gz"')
    expect(sh).not.toContain('TGZ="$CACHE/pbs.tar.gz"')
    expect(sh).toContain('--only-binary=:all:')
    expect(sh).toContain('--platform "macosx_${PIP_MACOS}_${PIP_ARCH}"')
    expect(sh).toContain('lxml.etree, pyquery')
    // 1.8.1 产出的 x64 pyrt 误打包了 arm64 python3，版本必须高于 0.1.7 才能触发客户端更新
    const manifest = JSON.parse(read('server/plugin-manifests/pyrt.manifest.json')) as { version: string }
    expect(manifest.version).not.toBe('0.1.7')
  })

  it('_pc_macos.yml 锁定 macOS 11.0 并在双架构打包 zip 前执行 --plugins-only 门禁', () => {
    const yml = read('.github/workflows/_pc_macos.yml')
    expect(yml).toContain("MIN_MACOS: '11.0'")
    expect(yml).toContain("MACOSX_DEPLOYMENT_TARGET: '11.0'")
    expect(yml).toContain('TARGET=aarch64-apple-darwin MIN_MACOS="${MIN_MACOS}"')
    expect(yml).toContain('TARGET=x86_64-apple-darwin MIN_MACOS="${MIN_MACOS}"')
    expect(yml).toContain('verify-macos.sh --plugins-only server/build/plugins')
    expect(yml).toContain('pc-macos-cargo-${{ runner.os }}-both-${{ env.MIN_MACOS }}-')
  })

  it('插件变动守卫覆盖 server/build-plugin-pyrt-macos.sh', () => {
    const detect = read('deploy/scripts/detect-changed-plugins.sh')
    const guard = read('deploy/scripts/check-release-plugin-versions.ps1')
    expect(detect).toContain('server/build-plugin-pyrt-macos.sh')
    expect(guard).toContain('server/build-plugin-pyrt-macos.sh')
  })
})
