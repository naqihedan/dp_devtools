# -*- coding: utf-8 -*-
"""
从版本 json 重建 game_launch_cmd.txt（restart_game.py 用它启动游戏）。

用法：
    python make_launch_cmd.py
    python make_launch_cmd.py --instance "D:/.../versions/26.3 Rhythm_Axe"

实例路径解析见 dppaths.py（环境变量 MC_VERSION_DIR / discover.json / 命令行）。
用户名与 UUID 从命令行或环境变量取：
    --username <名字>   或 MC_USERNAME
    --uuid <UUID>       或 MC_UUID
均缺省时装作离线账号（Player / 全 0 UUID），单机足够。
"""

import json
import os
import re
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import dppaths

SRC = os.path.dirname(os.path.abspath(__file__))
CMD_FILE = os.path.join(SRC, "game_launch_cmd.txt")

DEFAULT_USERNAME = "Player"
DEFAULT_UUID = "00000000-0000-0000-0000-000000000000"


def _arg(names, env=""):
    args = sys.argv[1:]
    for i, a in enumerate(args):
        for n in names:
            if a == n and i + 1 < len(args):
                return args[i + 1]
            if a.startswith(n + "="):
                return a.split("=", 1)[1]
    return os.environ.get(env, "").strip() if env else ""


def rules_ok(lib: dict) -> bool:
    """按 Windows / x86_64 判断这条 library 是否应该进 classpath。"""
    rs = lib.get("rules")
    if not rs:
        return True
    allow = False
    for r in rs:
        o = r.get("os") or {}
        if o.get("name") and o["name"] != "windows":
            continue
        if o.get("arch") and o["arch"] not in ("x86_64", "amd64"):
            continue
        allow = (r.get("action") == "allow")
    return allow


def lib_path(lib: dict, mc_root: str) -> str:
    d = (lib.get("downloads") or {}).get("artifact") or {}
    if d.get("path"):
        return os.path.join(mc_root, "libraries", *d["path"].split("/"))
    g, a, v = (lib["name"].split(":") + ["", ""])[:3]
    return os.path.join(mc_root, "libraries", *g.split("."), a, v, f"{a}-{v}.jar")


def build() -> list:
    ver = dppaths.version_dir()
    ver_name = dppaths.version_name()
    mc = dppaths.mc_root()
    java = dppaths.java_exe()
    ver_json = dppaths.find_version_json(ver)
    if not ver or not ver_json or not mc:
        raise SystemExit("[x] 找不到游戏实例，请先设置 MC_VERSION_DIR 或运行 python dppaths.py --init \"<游戏目录>\"")

    j = json.load(open(ver_json, encoding="utf-8"))

    token = "0"
    if os.path.exists(CMD_FILE):
        old = open(CMD_FILE, "rb").read().decode("utf-8-sig")
        m = re.search(r"--accessToken\s+(\S+)", old)
        if m:
            token = m.group(1)

    cp = [lib_path(l, mc) for l in j["libraries"] if rules_ok(l)]
    cp.append(os.path.join(ver, ver_name + ".jar"))   # MC 本体（不在 libraries 里）
    natives = os.path.join(ver, ver_name + "-natives")

    username = _arg(["--username"], "MC_USERNAME") or DEFAULT_USERNAME
    uuid = _arg(["--uuid"], "MC_UUID") or DEFAULT_UUID

    argv = [java,
            "-Xms2G", "-Xmx4G",
            "-XX:+UseCompactObjectHeaders", "-XX:+AlwaysPreTouch", "-XX:+UseStringDeduplication",
            "-XX:+UseZGC",
            "-XX:HeapDumpPath=MojangTricksIntelDriversForPerformance_javaw.exe_minecraft.exe.heapdump",
            "--sun-misc-unsafe-memory-access=allow", "--enable-native-access=ALL-UNNAMED",
            f"-Djava.library.path={natives}", f"-Djna.tmpdir={natives}",
            f"-Dorg.lwjgl.system.SharedLibraryExtractPath={natives}", f"-Dio.netty.native.workdir={natives}",
            "-Dminecraft.launcher.brand=PCL", "-Dminecraft.launcher.version=408",
            "-Ddpdevtools.autoload=true",
            "-cp", ";".join(cp),
            j["mainClass"],
            "--username", username,
            "--version", ver_name,
            "--gameDir", ver,
            "--assetsDir", os.path.join(mc, "assets"),
            "--assetIndex", str((j.get("assetIndex") or {}).get("id", "32")),
            "--uuid", uuid,
            "--accessToken", token,
            "--versionType", "PCL",
            # 1280x720：界面足够大（列表能多显示几行），截图与坐标也够精确
            "--width", "1280", "--height", "720"]
    return argv


def main() -> None:
    argv = build()
    open(CMD_FILE, "w", encoding="utf-8", newline="\n").write(subprocess.list2cmdline(argv))
    i = argv.index("-cp")
    print(f"已写出 {CMD_FILE}")
    print(f"  classpath {len(argv[i+1].split(';'))} 项 | 主类 {argv[i+2]} | 命令行长 {len(subprocess.list2cmdline(argv))}")


if __name__ == "__main__":
    main()
