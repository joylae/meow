# 发版前插件版本守卫（本地 verify.ps1 / CI release.yml plan 共用）。
#
# 背景（2026-12-31）：
#   check-plugin-versions.ps1 原来只在 release.yml 的 publish job（所有构建完成后）
#   才跑。1.7.2 发了 55 分钟 CI，最后才发现 pyrt.py 改了但 manifest 没升版本。
#   这个脚本把「找最新已发布 Release 基线 → 算源码改动插件 → 跑守卫」提前到
#   构建前；本地 verify.ps1 和 CI plan 调同一份逻辑，避免两边口径漂移。
#
# 用法：
#   ./deploy/scripts/check-release-plugin-versions.ps1
#   ./deploy/scripts/check-release-plugin-versions.ps1 -AllowSkip   # 本地无 gh/无网络时跳过
#
# 依赖：git、gh（已登录，可访问 GitHub Release）。
param(
    [string]$Version = '',
    [string]$BaselineTag = '',
    [string]$BaselinePath = '',
    [switch]$AllowSkip
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)

function Stop-Preflight([string]$Message) {
    if ($AllowSkip) {
        Write-Host "::warning::$Message（本地跳过插件版本守卫）" -ForegroundColor Yellow
        exit 0
    }
    Write-Host "::error::$Message" -ForegroundColor Red
    exit 1
}

function Get-RepoSlug {
    if ($env:GITHUB_REPOSITORY) { return $env:GITHUB_REPOSITORY }
    $url = (& git -C $root remote get-url origin 2>$null | Out-String).Trim()
    if ($url -match 'github\.com[:/]([^/]+)/([^/]+?)(?:\.git)?$') {
        return "$($Matches[1])/$($Matches[2])"
    }
    return ''
}

if (-not $Version) {
    $pkg = Join-Path $root 'client/package.json'
    if (-not (Test-Path $pkg)) { Stop-Preflight "找不到 $pkg，无法确定当前壳版本" }
    $Version = [string](([IO.File]::ReadAllText($pkg, [Text.Encoding]::UTF8) | ConvertFrom-Json).version)
}

if (-not (Get-Command gh -ErrorAction SilentlyContinue)) {
    Stop-Preflight '找不到 gh 命令，无法读取最新已发布 Release 基线'
}

$repo = Get-RepoSlug
if (-not $repo) {
    Stop-Preflight '读不到 GitHub 仓库（GITHUB_REPOSITORY / origin remote）'
}

# 基线：最近一个已发布、非 pre-release、且带 packages.json 的 Release。
# 与 release.yml plan 的 buildset 及旧 publish 守卫保持同一口径。
if (-not $BaselineTag) {
    # 不用 gh -q：Windows PowerShell 5.1 向原生 exe 传含引号的 jq 表达式会被拆坏。
    $json = (& gh api "repos/$repo/releases?per_page=50" 2>$null) -join "`n"
    if ($LASTEXITCODE -ne 0) {
        Stop-Preflight "查询 $repo 最新已发布 Release 失败（gh api 返回 $LASTEXITCODE）"
    }
    # PS5.1 的 ConvertFrom-Json 返回 Object[]，不能再套一层 @(...)，否则整个数组
    # 会被当成单个对象（tag_name 变成全量数组、筛选永远不中）。
    $releases = ConvertFrom-Json -InputObject $json
    $latest = $releases | Where-Object {
        -not $_.draft -and -not $_.prerelease -and
        (@($_.assets | ForEach-Object { $_.name }) -contains 'packages.json')
    } | Select-Object -First 1
    if ($latest) { $BaselineTag = [string]$latest.tag_name }
}

if (-not $BaselineTag) {
    Write-Host '::warning::找不到带 packages.json 的已发布 Release，插件版本守卫跳过（首次发版）' -ForegroundColor Yellow
    exit 0
}

$tempBaseline = $null
if (-not $BaselinePath) {
    $tempBaseline = Join-Path ([IO.Path]::GetTempPath()) "meow-baseline-packages-$([guid]::NewGuid().ToString('N')).json"
    & gh release download $BaselineTag --repo $repo -p packages.json -O $tempBaseline --clobber 2>$null
    if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $tempBaseline)) {
        Stop-Preflight "无法从 $BaselineTag 下载 packages.json 基线"
    }
    $BaselinePath = $tempBaseline
} elseif (-not (Test-Path -LiteralPath $BaselinePath)) {
    Stop-Preflight "基线文件不存在：$BaselinePath"
} else {
    $BaselinePath = (Resolve-Path -LiteralPath $BaselinePath).Path
}

try {
    # 本地可能还没拉最新 tag；缺了再补拉一次。
    & git -C $root rev-parse -q --verify "$BaselineTag^{commit}" *> $null
    if ($LASTEXITCODE -ne 0) {
        & git -C $root fetch --tags --force --quiet origin 2>$null
        & git -C $root rev-parse -q --verify "$BaselineTag^{commit}" *> $null
        if ($LASTEXITCODE -ne 0) {
            Stop-Preflight "本地找不到基线 tag：$BaselineTag（git fetch origin --tags 后仍不存在）"
        }
    }

    # 源码改动判定必须与 deploy/scripts/detect-changed-plugins.sh 保持同一路径清单。
    # 用 git diff <基线tag>（不带 ..HEAD）比较基线到当前工作树，这样本地未提交的
    # 插件源码/版本改动也能在 verify.ps1 里提前发现；干净 checkout 的 CI 等价于 diff 到 HEAD。
    $defs = @(
        @{ Guard = 'drpy'; Paths = @('server/drpy', 'server/plugin-manifests/drpy.manifest.json', 'server/build-plugin-drpy.ps1', 'deploy/payloads/drpy.json', 'deploy/payloads/park.json') },
        @{ Guard = 'drpy-engines'; Paths = @('server/drpy', 'server/plugin-manifests/drpy.manifest.json', 'server/build-payload-drpy-engines.ps1', 'deploy/payloads/drpy-engines.json') },
        @{ Guard = 'danmu-api'; Paths = @('client/apps/tv/app/src/main/assets/node-payload-danmu.zip', 'server/build-plugin-danmu.ps1', 'server/build-plugin-danmu-macos.sh', 'server/danmu-payload-tool.mjs', 'server/plugin-manifests/danmu-api.manifest.json', 'deploy/payloads/danmu.json') },
        @{ Guard = 'ffmpeg'; Paths = @('server/build-plugin-ffmpeg.ps1') },
        @{ Guard = 'pyrt'; Paths = @('server/pyrt', 'server/build-plugin-pyrt.ps1', 'server/build-plugin-pyrt-macos.sh', 'server/plugin-manifests/pyrt.manifest.json', 'deploy/payloads/pyrt.json') },
        @{ Guard = 'tv-node'; Paths = @('client/apps/tv/runtime-node', 'client/apps/tv/app/src/main/assets/node-payload-danmu.zip') },
        @{ Guard = 'tv-python'; Paths = @('client/apps/tv/runtime-python') }
    )

    $guardIds = @()
    foreach ($def in $defs) {
        $paths = @($def.Paths)
        $changed = @(& git -C $root diff --name-only $BaselineTag -- @paths 2>$null)
        $untracked = @(& git -C $root ls-files --others --exclude-standard -- @paths 2>$null)
        if ($changed.Count -gt 0 -or $untracked.Count -gt 0) {
            $guardIds += $def.Guard
        }
    }
    $guard = ($guardIds -join ',')

    Write-Host "基线 Release：$BaselineTag（仓库：$repo，当前壳版本：$Version）"
    if (-not $guard) {
        Write-Host '插件版本守卫：自该基线起没有插件源码改动，通过' -ForegroundColor Green
        exit 0
    }
    Write-Host "自 $BaselineTag 起有源码改动的插件单元：$guard"

    & (Join-Path $PSScriptRoot 'check-plugin-versions.ps1') `
        -ChangedIds $guard `
        -Version $Version `
        -BaselinePath $BaselinePath
    exit $LASTEXITCODE
} finally {
    if ($tempBaseline) {
        Remove-Item -LiteralPath $tempBaseline -ErrorAction SilentlyContinue
    }
}
