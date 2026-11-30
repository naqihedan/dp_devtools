# -*- coding: utf-8 -*-
# 开发模式启动游戏（热更新工作流）：
# 1. 把与开发类路径重复的 jar（dp_devtools / fabric-api）临时移出 mods 文件夹
# 2. 用 gradle 启动开发客户端（游戏目录 = 实例目录，存档/数据包/资源包/日志共用）
# 3. 游戏关闭后自动把 jar 移回，恢复 PCL 正常启动
# 用法：
#   powershell -ExecutionPolicy Bypass -File dev_client.ps1
#   powershell -ExecutionPolicy Bypass -File dev_client.ps1 -Instance "D:\...\versions\26.3 Rhythm_Axe"
param([string]$Instance = '')

$ErrorActionPreference = 'Continue'
$root = $PSScriptRoot

$verDir = $Instance
if (-not $verDir) {
    $verDir = (& python (Join-Path $root 'dppaths.py') version_dir 2>$null | Select-Object -First 1)
}
if (-not $verDir) {
    Write-Host '[dev] 找不到游戏目录。请设置环境变量 MC_VERSION_DIR，或用 -Instance 指定。'
    exit 1
}
$mods = Join-Path $verDir 'mods'
$backup = Join-Path $mods '_dev_tmp_out'
if (-not (Test-Path $mods)) {
    Write-Host "[dev] 找不到 mods 目录: $mods"
    exit 1
}

New-Item -ItemType Directory -Path $backup -Force | Out-Null
$moved = @()
Get-ChildItem $mods -File | Where-Object { $_.Name -match '^dp_devtools|^fabric-api' } | ForEach-Object {
    Move-Item $_.FullName -Destination (Join-Path $backup $_.Name) -Force
    $moved += $_.Name
}
if ($moved.Count -gt 0) { Write-Host "[dev] 已临时移出: $($moved -join ', ')" }
Set-Location $root
try {
    & .\gradlew.bat runClient --console=plain "-PgameDir=$($verDir.Replace('\', '/'))"
} finally {
    Get-ChildItem $backup -File -ErrorAction SilentlyContinue | ForEach-Object {
        if (Test-Path (Join-Path $mods $_.Name)) {
            Remove-Item $_.FullName -Force
        } else {
            Move-Item $_.FullName -Destination (Join-Path $mods $_.Name) -Force
        }
    }
    Remove-Item $backup -Force -ErrorAction SilentlyContinue
    Write-Host '[dev] jar 已移回 mods 文件夹'
}