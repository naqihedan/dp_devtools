# 列出当前运行的 Minecraft（Fabric）进程，用于确认游戏是否还开着
Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='javaw.exe'" |
    Where-Object { $_.CommandLine -like '*fabricmc*' } |
    ForEach-Object { "$($_.ProcessId)  " + ($_.CommandLine -replace '--accessToken \S+', '--accessToken ***' | % { $_.Substring(0, [Math]::Min(200, $_.Length)) }) }
