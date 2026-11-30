# 等待游戏网桥可用（bridge.ps1 health 成功即返回）
param([int]$TimeoutSec = 120, [string]$Bridge = (Join-Path $PSScriptRoot 'bridge.ps1'))
$sw = [Diagnostics.Stopwatch]::StartNew()
while ($sw.Elapsed.TotalSeconds -lt $TimeoutSec) {
    & $Bridge health 2>$null | Out-Null
    if ($LASTEXITCODE -eq 0) { Write-Host '[wait] bridge ready'; exit 0 }
    Start-Sleep -Milliseconds 1500
}
Write-Host "[wait] timeout after $TimeoutSec s"
exit 1
