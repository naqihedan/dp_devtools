# ============================================================
# dp_devtools 游戏重启脚本
#
# ⚠️ 2026-10-01 起本脚本已废弃，改为转调 Python 版 restart_game.py。
#    原因：它依赖的 game_launch_cmd.txt 是一份**残缺的 PCL 模板**
#      （`-cp` 之后没有主类、路径没引号、留着 ${...} 占位符），
#      用它启动必崩：InvalidPathException: Illegal char <"> at index 136。
#    另外两条老路线也都不行：
#      · .bat  —— 启动命令约 16 KB，超过 cmd.exe 单行上限 8191，会被截断；
#      · PowerShell -ArgumentList <整串> —— 会错误转义引号，并把中文按 GBK 误读。
#    新方案：py make_launch_cmd.py（从版本 json 重建命令行）
#            py restart_game.py    （用 argv 列表启动 + 输出重定向到 game_console.log）
# ============================================================
$ErrorActionPreference = 'Continue'

Write-Host '[废弃] restart_game.ps1 已改为转调 restart_game.py'
& py (Join-Path $PSScriptRoot 'restart_game.py')
exit $LASTEXITCODE
