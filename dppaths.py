# -*- coding: utf-8 -*-
"""dp_devtools 的实例路径解析（发布版：不含任何个人路径）。

所有脚本（bridge.ps1 / dev_client.ps1 / restart_game.py / make_launch_cmd.py /
scripts/regen_launch_cmd.py）都从这里取路径，改实例时只改一处。

优先级：环境变量 > 项目根目录 discover.json > 内置默认值。

环境变量：
  MC_VERSION_DIR   游戏（版本）目录，例如 ...\\.minecraft\\versions\\26.3 Rhythm_Axe
  MC_ROOT          .minecraft 目录（默认 = MC_VERSION_DIR 的上两级）
  MC_JAVA_HOME     Java 运行时目录（默认读 MC_VERSION_DIR/../PCL/Setup.ini 里的 java_component）

命令行覆盖（脚本里可用）：
  --instance "路径"  或  --instance-dir "路径"
"""

import json
import os
import re
import sys

SRC = os.path.dirname(os.path.abspath(__file__))
CONFIG_FILE = os.path.join(SRC, "discover.json")
DEFAULT_VERSION_NAME = "26.3 Rhythm_Axe"


def _read_config() -> dict:
    """读取本机私有配置 discover.json（不进仓库）。"""
    if not os.path.exists(CONFIG_FILE):
        return {}
    try:
        with open(CONFIG_FILE, "r", encoding="utf-8") as f:
            return json.load(f)
    except Exception:
        return {}


_CFG = _read_config()


def _arg_value(names) -> str:
    """从命令行读取 --name value / --name=value。"""
    args = sys.argv[1:]
    for i, a in enumerate(args):
        for n in names:
            if a == n and i + 1 < len(args):
                return args[i + 1]
            if a.startswith(n + "="):
                return a.split("=", 1)[1]
    return ""


def version_dir() -> str:
    """游戏（版本）目录。"""
    explicit = _arg_value(["--instance", "--instance-dir", "-I"])
    if explicit:
        return os.path.abspath(explicit)
    env = os.environ.get("MC_VERSION_DIR", "").strip()
    if env:
        return os.path.abspath(env)
    cfg = (_CFG.get("versionDir") or "").strip()
    if cfg:
        return os.path.abspath(cfg)
    # 最后的兜底：从当前工作目录往上找 .minecraft/versions/<实例名>
    probe = os.getcwd()
    for _ in range(6):
        cand = os.path.join(probe, "versions", DEFAULT_VERSION_NAME)
        if os.path.isdir(cand):
            return os.path.abspath(cand)
        probe = os.path.dirname(probe)
    return ""


def mc_root() -> str:
    """.minecraft 目录。"""
    env = os.environ.get("MC_ROOT", "").strip()
    if env:
        return os.path.abspath(env)
    cfg = (_CFG.get("mcRoot") or "").strip()
    if cfg:
        return os.path.abspath(cfg)
    vd = version_dir()
    if vd:
        return os.path.dirname(os.path.dirname(vd))
    return ""


def java_exe() -> str:
    """java.exe 路径。"""
    env = os.environ.get("MC_JAVA_HOME", "").strip()
    if env:
        return os.path.join(env, "bin", "java.exe")
    cfg = (_CFG.get("javaHome") or "").strip()
    if cfg:
        return os.path.join(cfg, "bin", "java.exe")
    # 从版本 json 的 java_component 推断运行时目录
    comp = ""
    vd = version_dir()
    if vd and os.path.isdir(vd):
        try:
            vj = [f for f in os.listdir(vd) if f.endswith(".json")]
            if vj:
                data = json.load(open(os.path.join(vd, vj[0]), encoding="utf-8"))
                comp = data.get("javaVersion", {}).get("component", "")
        except Exception:
            pass
    if comp:
        for base in (os.path.join(os.environ.get("APPDATA", ""), ".minecraft", "runtime"),
                     os.path.join(os.environ.get("LOCALAPPDATA", ""), "Programs", "Minecraft", "runtime")):
            cand = os.path.join(base, comp, "bin", "java.exe")
            if os.path.exists(cand):
                return cand
    return "java.exe"


def version_name() -> str:
    """实例名（PCL 里显示的名字 = 目录名 = 版本 json 的 id）。"""
    vd = version_dir()
    return os.path.basename(vd.rstrip("\\/")) if vd else DEFAULT_VERSION_NAME


def find_version_json(vd=None) -> str:
    """返回版本 json 路径。"""
    vd = vd or version_dir()
    if not vd or not os.path.isdir(vd):
        return ""
    cand = os.path.join(vd, version_name() + ".json")
    if os.path.exists(cand):
        return cand
    js = [f for f in os.listdir(vd) if f.endswith(".json")]
    return os.path.join(vd, js[0]) if js else ""


def discover_script() -> str:
    """生成 / 更新本机私有配置 discover.json。"""
    if not version_dir():
        print('[错误] 找不到游戏目录。请设置环境变量 MC_VERSION_DIR，'
              '或先运行 python dppaths.py --init "<游戏目录>"')
        return ""
    cfg = {
        "versionDir": version_dir(),
        "mcRoot": mc_root(),
        "javaHome": os.path.dirname(os.path.dirname(java_exe())),
    }
    with open(CONFIG_FILE, "w", encoding="utf-8") as f:
        json.dump(cfg, f, ensure_ascii=False, indent=2)
    return CONFIG_FILE


if __name__ == "__main__":
    arg = sys.argv[1] if len(sys.argv) > 1 else ""
    if arg == "--init":
        if len(sys.argv) > 2:
            os.environ["MC_VERSION_DIR"] = sys.argv[2]
        print(discover_script())
    elif arg in ("--get", "-g"):
        print(version_dir())
    elif arg in ("--name",):
        print(version_name())
    elif arg in ("--root",):
        print(mc_root())
    elif arg in ("--java",):
        print(java_exe())
    else:
        print("versionDir =", version_dir())
        print("mcRoot     =", mc_root())
        print("javaExe    =", java_exe())
        print("versionName=", version_name())
        print("versionJson=", find_version_json())