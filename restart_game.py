# -*- coding: utf-8 -*-
"""dp_devtools 游戏重启（停游戏 → 部署 jar → 拉起游戏，自动加载最近世界）。

为什么不用 .bat / PowerShell 拼命令行：
  * .bat —— 启动命令约 16 KB，超过 cmd.exe 单行上限 8191，会被**截断**成半个参数；
  * PowerShell `Start-Process -ArgumentList <一整串>` —— 会对引号做额外转义，
    java 收到字面量 `"`，Fabric 启动即崩：InvalidPathException: Illegal char <">；
    同时中文路径会被按 GBK 误读。
  * 正解：把命令行拆成 **argv 列表**交给 CreateProcessW / MSVCRT 引号规则。
    Python 的 subprocess 就是这么做的。

用法：
  python restart_game.py              # 停游戏 → 部署 jar → 拉起
  python restart_game.py --no-build   # 不复制 jar，只重启
  python restart_game.py --no-autoload
实例目录由 dppaths.py 解析（环境变量 MC_VERSION_DIR / discover.json / --instance）。
"""

import ctypes
import os
import shutil
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import dppaths

PS = os.path.join(os.environ.get("SystemRoot", r"C:\Windows"),
                  "System32", "WindowsPowerShell", "v1.0", "powershell.exe")
SRC = os.path.dirname(os.path.abspath(__file__))
JAR_NAME = "dp_devtools-1.3.0.jar"
CMD_FILE = os.path.join(SRC, "game_launch_cmd.txt")
BUILT_JAR = os.path.join(SRC, "build", "libs", JAR_NAME)


def ps(cmd: str) -> str:
    r = subprocess.run([PS, "-NoProfile", "-Command", cmd],
                       capture_output=True, text=True, encoding="gbk", errors="replace")
    return (r.stdout or "") + (r.stderr or "")


def kill_game() -> None:
    """停掉当前实例的游戏进程（Gradle daemon 不满足 *fabricmc* 条件，不会被误杀）。"""
    name = dppaths.version_name()
    out = ps("Get-CimInstance Win32_Process -Filter \"Name='java.exe' OR Name='javaw.exe'\" | "
             f"Where-Object {{ $_.CommandLine -like '*{name}*' -and $_.CommandLine -like '*fabricmc*' }} | "
             "ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue; $_.ProcessId }")
    pids = out.split()
    print("[1/3] 停止游戏进程:", " ".join(pids) if pids else "无")
    if pids:
        time.sleep(3)


def deploy() -> None:
    if "--no-build" in sys.argv:
        print("[2/3] 跳过部署（--no-build）")
        return
    vd = dppaths.version_dir()
    mods = os.path.join(vd, "mods") if vd else ""
    if not mods or not os.path.isdir(mods):
        print(f"[2/3] !! 找不到 mods 目录: {mods}（检查 MC_VERSION_DIR）")
        return
    bak = os.path.join(mods, "_old_version_backup")
    os.makedirs(bak, exist_ok=True)
    for f in os.listdir(mods):
        if f.startswith("dp_devtools-") and f.endswith(".jar") and f != JAR_NAME:
            shutil.move(os.path.join(mods, f),
                        os.path.join(bak, f"{os.path.splitext(f)[0]}_old_{time.strftime('%Y%m%d_%H%M%S')}.jar"))
            print(f"[2/3] 旧版本移入备份: {f}")
    if not os.path.exists(BUILT_JAR):
        print(f"[2/3] !! 找不到构建产物 {BUILT_JAR}，先跑 Build DpDevTools")
        return
    shutil.copy2(BUILT_JAR, os.path.join(mods, JAR_NAME))
    print(f"[2/3] 已部署 {JAR_NAME}")


def launch() -> None:
    # 启动命令每次从版本 json 重建（见 make_launch_cmd.py），再以 argv 列表启动。
    from make_launch_cmd import build

    argv = build()
    if "--no-autoload" in sys.argv:
        argv = [a for a in argv if "dpdevtools.autoload" not in a]

    i = argv.index("-cp")
    print(f"[3/3] 启动: {argv[0]}")
    print(f"      classpath {len(argv[i+1].split(';'))} 项 | 主类 {argv[i+2]} | "
          f"autoload={'是' if any('autoload' in a for a in argv) else '否'}")

    # stdout/stderr 必须重定向到文件：否则父进程一退出，继承的管道句柄就失效，
    # 游戏若在日志初始化前崩溃（Fabric 早期阶段），latest.log 一行都不写，闪退无从排查。
    console = os.path.join(SRC, "game_console.log")
    with open(console, "wb") as fo:
        p = subprocess.Popen(argv, cwd=dppaths.version_dir(), stdout=fo,
                             stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL)
        print(f"      已拉起，PID={p.pid}；控制台输出 → {console}")
        print("      （窗口十几秒后出现；若闪退，看这个文件尾部）")


def main() -> None:
    if not dppaths.version_dir():
        print("[x] 找不到游戏实例。请设置环境变量 MC_VERSION_DIR，"
              "或运行 python dppaths.py --init \"<游戏目录>\"")
        sys.exit(1)
    kill_game()
    deploy()
    launch()


if __name__ == "__main__":
    main()
