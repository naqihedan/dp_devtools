# 切换 dp_devtools 到当前构建版本：把旧版本 jar 移入 _old_version_backup
# （需游戏已完全关闭，否则文件被锁）
# 用法: 完全退出游戏后运行  .\switch_mod.ps1
#       或  .\switch_mod.ps1 -Instance "D:\...\versions\26.3 Rhythm_Axe"
param([string]$Instance = '')

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$verDir = $Instance
if (-not $verDir) {
    $verDir = (& python (Join-Path $root 'dppaths.py') version_dir 2>$null | Select-Object -First 1)
}
if (-not $verDir) {
    Write-Host '[错误] 找不到游戏目录。请设置环境变量 MC_VERSION_DIR，或用 -Instance 指定。'
    exit 1
}
$mods = Join-Path $verDir 'mods'
$backup = Join-Path $mods '_old_version_backup'

if (-not (Test-Path $mods)) { Write-Host "[错误] 找不到 mods 目录: $mods"; exit 1 }
New-Item -ItemType Directory -Path $backup -Force | Out-Null

$keep = Get-ChildItem (Join-Path $root 'build\libs') -Filter 'dp_devtools-*.jar' -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -notmatch 'sources' } |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $keep) { Write-Host '[错误] build/libs 里没有 dp_devtools-*.jar，先构建。'; exit 1 }

$toRemove = Get-ChildItem $mods -Filter 'dp_devtools*.jar' | Where-Object { $_.Name -ne $keep.Name }
if (-not $toRemove) { Write-Host "已经是干净状态（只有 $($keep.Name)）。"; exit 0 }

foreach ($f in $toRemove) {
    try {
        Move-Item $f.FullName (Join-Path $backup $f.Name) -Force
        Write-Host "已备份: $($f.Name)"
    } catch {
        Write-Host "[错误] $($f.Name) 仍被占用——游戏是否还在运行？请完全退出游戏后重试。"
        exit 1
    }
}

Write-Host '--- 当前 dp_devtools 版本 ---'
Get-ChildItem $mods -Filter 'dp_devtools*.jar' | Select-Object Name, Length
Write-Host '现在可以重新启动游戏。'
