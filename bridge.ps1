# DataPack DevTools 网桥脚本
# 通过 mod 的本地 HTTP 服务与游戏交互（游戏需正在运行且已进入世界）。
#
# 用法:
#   .\bridge.ps1 status                        查看游戏状态
#   .\bridge.ps1 command "tick rate 20"        执行游戏指令（控制台权限，无需作弊）
#   .\bridge.ps1 command "reload"
#   .\bridge.ps1 command "function X" -As 玩家  以玩家身份执行（@s 指向玩家，tellraw @s 生效）
#   .\bridge.ps1 command "function X" -Brief   反馈去噪（丢 data dump/记分板噪音）
#   .\bridge.ps1 runchat "function X" -As 玩家  执行并抓取新增 [CHAT] 消息（AI 测试首选）
#   .\bridge.ps1 runchat "function X" -Ticks 20 执行后等待 20 游戏刻（刻级系统）
#   .\bridge.ps1 batch "cmd1;cmd2;cmd3" -As 玩家 批量执行多条指令
#   .\bridge.ps1 chat "大家好"                  以系统消息广播到聊天栏
#   .\bridge.ps1 chat "测试" -Mode say         以 /say 发送（带 [Server] 前缀）
#   .\bridge.ps1 chat "测试" -Mode tellraw     以 /tellraw @a 发送
#   .\bridge.ps1 logs -Lines 200               读取日志尾部 200 行
#   .\bridge.ps1 logs -Level error             只看错误
#   .\bridge.ps1 logs -Search "Failed"         关键词过滤（-Regex 按正则）
#   .\bridge.ps1 logs -Chat                    只提取 [CHAT] 消息内容（去前缀）
#   .\bridge.ps1 logs -Search "xxx" -Ctx 2     命中行前后各 2 行上下文
#   .\bridge.ps1 logs -Trim -Dedup              去日志前缀 + 合并连续重复行
#   .\bridge.ps1 logs -After 12345             增量读取（传上次返回的 offset）
#   .\bridge.ps1 health                        健康检查（含 mod 版本）
#   .\bridge.ps1 state                         世界状态快照（世界/时间/玩家/数据包/计分板/bossbar/规则）
#   .\bridge.ps1 worldrestart                  保存退出当前世界并自动重进（清 26.x 宏展开缓存）
#   .\bridge.ps1 screenshot                    截取游戏窗口画面（返回保存路径）
#   .\bridge.ps1 gui                           列出当前 GUI 可点控件 + 屏幕像素坐标
#   .\bridge.ps1 dialog                        读出当前对话框定义（标题/正文/按钮及命令）
#   .\bridge.ps1 action "0"                    按 index 直接执行对话框按钮（-1 = 取消/退出）
#   .\bridge.ps1 press "5"                     按 index 直接触发控件（按钮/复选框，不依赖坐标）
#   .\bridge.ps1 click "420,450" [button]      在窗口像素坐标点击（真实鼠标事件；button 0=左 1=右）

param(
    [Parameter(Position = 0)] [string]$Action = "status",
    [Parameter(Position = 1)] [string]$Value = "",
    [int]$Lines = 200,
    [string]$Level = "all",
    [string]$Search = "",
    [long]$After = 0,
    [switch]$Regex,
    [switch]$Chat,
    [switch]$Trim,
    [switch]$Dedup,
    [int]$Ctx = 0,
    [ValidateSet("system", "say", "tellraw")] [string]$Mode = "system",
    [string]$Target = "@a",
    [string]$As = "",
    [int]$Wait = 300,
    [int]$Ticks = 0,
    [switch]$Brief,
    [string]$Skip = ""
)

$ErrorActionPreference = 'Stop'

# 默认端口/鉴权（优先从 mod 配置文件读取）
$port = 17800
$token = ""
# 配置路径：优先环境变量 MC_VERSION_DIR，其次 discover.json，最后当前目录向上探测
$cfgScript = Join-Path $PSScriptRoot 'dppaths.py'
$configPath = ''
if ($env:MC_VERSION_DIR) {
    $configPath = Join-Path $env:MC_VERSION_DIR 'config\dp_devtools.json'
}
if ((-not $configPath -or -not (Test-Path $configPath)) -and (Test-Path $cfgScript)) {
    $vd = (& python $cfgScript --get 2>$null)
    if ($vd) { $configPath = Join-Path $vd 'config\dp_devtools.json' }
}
if ($configPath -and (Test-Path $configPath)) {
    try {
        $cfg = Get-Content $configPath -Raw -Encoding UTF8 | ConvertFrom-Json
        if ($cfg.bridgePort) { $port = [int]$cfg.bridgePort }
        if ($cfg.bridgeToken) { $token = [string]$cfg.bridgeToken }
    } catch {
        # 配置读取失败则用默认值
    }
}

$base = "http://127.0.0.1:$port"
$headers = @{}
if ($token) { $headers["X-Auth-Token"] = $token }

function Invoke-Api($method, $path, $bodyObj) {
    try {
        if ($null -eq $bodyObj) {
            return Invoke-RestMethod -Uri "$base$path" -Method $method -Headers $headers
        } else {
            return Invoke-RestMethod -Uri "$base$path" -Method $method -Headers $headers `
                -ContentType "application/json; charset=utf-8" -Body ($bodyObj | ConvertTo-Json -Depth 5)
        }
    } catch {
        if ($_.Exception.Response -and $_.Exception.Response.StatusCode) {
            $code = [int]$_.Exception.Response.StatusCode
            if ($code -eq 409) { Write-Host "[错误] 游戏服务器未运行（请先进入世界）。" }
            elseif ($code -eq 401) { Write-Host "[错误] 鉴权失败：token 不匹配。" }
            else { Write-Host "[错误] HTTP $code：$($_.Exception.Message)" }
        } else {
            Write-Host "[错误] 无法连接游戏网桥（$base）——游戏是否正在运行？$($_.Exception.Message)"
        }
        exit 1
    }
}

switch ($Action.ToLower()) {
    "status" {
        Invoke-Api GET "/api/status" $null | ConvertTo-Json -Depth 5
    }
    "health" {
        Invoke-Api GET "/api/health" $null | ConvertTo-Json -Depth 5
    }
    "command" {
        if (-not $Value) { Write-Host "[错误] 缺少指令参数。用法: .\bridge.ps1 command `"/reload`""; exit 1 }
        $body = @{ command = $Value }
        if ($As) { $body.as = $As }
        if ($Brief) { $body.brief = $true }
        if ($Skip) { $body.skip = $Skip }
        Invoke-Api POST "/api/command" $body | ConvertTo-Json -Depth 5
    }
    "runchat" {
        if (-not $Value) { Write-Host "[错误] 缺少指令参数。用法: .\bridge.ps1 runchat `"function X`" -As 玩家"; exit 1 }
        $body = @{ command = $Value; wait_ms = $Wait; ticks = $Ticks }
        if ($As) { $body.as = $As }
        if ($Brief) { $body.brief = $true }
        if ($Skip) { $body.skip = $Skip }
        Invoke-Api POST "/api/runchat" $body | ConvertTo-Json -Depth 5
    }
    "batch" {
        if (-not $Value) { Write-Host "[错误] 缺少指令参数。用法: .\bridge.ps1 batch `"cmd1;cmd2`" -As 玩家"; exit 1 }
        $cmds = $Value -split ';' | ForEach-Object { $_.Trim() } | Where-Object { $_ }
        $body = @{ commands = @($cmds); wait_ms = $Wait }
        if ($As) { $body.as = $As }
        if ($Brief) { $body.brief = $true }
        if ($Skip) { $body.skip = $Skip }
        Invoke-Api POST "/api/batch" $body | ConvertTo-Json -Depth 5
    }
    "chat" {
        if (-not $Value) { Write-Host "[错误] 缺少消息参数。用法: .\bridge.ps1 chat `"你好`""; exit 1 }
        Invoke-Api POST "/api/chat" @{ message = $Value; mode = $Mode; target = $Target } | ConvertTo-Json -Depth 5
    }
    "state" {
        Invoke-Api GET "/api/state" $null | ConvertTo-Json -Depth 6
    }
    "worldrestart" {
        Invoke-Api POST "/api/worldrestart" @{} | ConvertTo-Json -Depth 5
    }
    "screenshot" {
        Invoke-Api POST "/api/screenshot" @{} | ConvertTo-Json -Depth 5
    }
        "gui" {
            Invoke-Api GET "/api/gui" $null | ConvertTo-Json -Depth 6
        }
        "dialog" {
            Invoke-Api GET "/api/dialog" $null | ConvertTo-Json -Depth 6
        }
        "action" {
            # 用法: .\bridge.ps1 action "0"   （index 见 dialog 输出；-1 = 取消/退出）
            if (-not $Value) { Write-Host "[错误] 缺少 index。用法: .\bridge.ps1 action `"0`""; exit 1 }
            Invoke-Api POST "/api/action" @{ index = [int]$Value } | ConvertTo-Json -Depth 5
        }
        "press" {
            # 用法: .\bridge.ps1 press "5"   （index = gui 返回的 widgets 顺序）
            if (-not $Value) { Write-Host "[错误] 缺少 index。用法: .\bridge.ps1 press `"5`""; exit 1 }
            Invoke-Api POST "/api/press" @{ index = [int]$Value } | ConvertTo-Json -Depth 5
        }
        "click" {
            # 用法: .\bridge.ps1 click "x,y"  或  click "x,y,button"
            if (-not $Value) { Write-Host "[错误] 缺少坐标。用法: .\bridge.ps1 click `"420,450`" [button]"; exit 1 }
            $parts = $Value -split ','
            $body = @{ x = [int]$parts[0].Trim(); y = [int]$parts[1].Trim(); button = 0 }
            if ($parts.Count -ge 3) { $body.button = [int]$parts[2].Trim() }
            Invoke-Api POST "/api/click" $body | ConvertTo-Json -Depth 5
        }
    "logs" {
        $qs = "?lines=$Lines&level=$Level&after=$After&ctx=$Ctx"
        if ($Search) { $qs += "&search=" + [uri]::EscapeDataString($Search) }
        if ($Regex) { $qs += "&regex=1" }
        if ($Chat) { $qs += "&chat=1" }
        if ($Trim) { $qs += "&trim=1" }
        if ($Dedup) { $qs += "&dedup=1" }
        Invoke-Api GET "/api/logs$qs" $null | ConvertTo-Json -Depth 5
    }
    default {
        Write-Host "未知操作: $Action"
        Write-Host "可用操作: status / health / command / runchat / batch / chat / logs / state / worldrestart / screenshot"
    }
}

