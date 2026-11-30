# 把 mods 里重复的 lib 临时挪进 _old_version_backup（排查依赖冲突时用）
# 用法: .\_dep29.ps1
param([string]$Instance = '')
$mods = $Instance
if (-not $mods) {
    $vd = (& python (Join-Path $PSScriptRoot 'dppaths.py') version_dir 2>$null | Select-Object -First 1)
    if (-not $vd) { Write-Host '[错误] 找不到游戏目录（MC_VERSION_DIR）'; exit 1 }
    $mods = Join-Path $vd 'mods'
}
$backup = Join-Path $mods '_old_version_backup'
New-Item -ItemType Directory -Path $backup -Force | Out-Null
Get-ChildItem $mods -File | Where-Object { $_.Name -like 'dp_devtools-*' -or $_.Name -like 'fabric-api-*' } |
    ForEach-Object { Move-Item $_.FullName (Join-Path $backup $_.Name) -Force; Write-Host "moved: $($_.Name)" }
