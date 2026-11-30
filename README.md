# DataPack DevTools（数据包开发工具）

一个辅助开发 Minecraft 地图数据包的 **Fabric 客户端模组**（当前面向 Minecraft **26.3**，Mojang 新版本号体系；声明兼容 `>=26.2 <26.4`，即同时可用于 26.2 与 26.3）。

> **AI 生成声明**：本项目的全部源码、脚本与文档均由 AI 编程助手生成或在其协助下完成，

## 功能

### 1. 指令 / 聊天 发送器（默认按键 `K`）

- 输入框输入内容：
  - 以 `/` 开头 → 作为**指令**执行（例如 `/reload`、`/tick rate 20`）
  - 其他内容 → 作为**聊天消息**发送
- `↑` / `↓` 切换历史记录
- **快速指令列表**（来自配置文件）：
  - 左键点击 → 立即发送
  - 右键点击 → 填入输入框
  - 鼠标滚轮滚动列表
- 「保持打开」开关：发送后不关闭窗口，方便连续执行多条指令
- 状态栏显示最近发送的内容

### 2. 游戏日志查看器（默认按键 `L`）

- 读取游戏目录下 `logs/latest.log` 的**尾部**（增量读取，性能好）
- 过滤模式：全部 / 错误+警告 / 仅错误（点击按钮循环切换）
- 关键词搜索（不区分大小写）
- 着色：错误**红色**、警告**黄色**、信息灰色
- 自动刷新（默认每 2 秒，可在配置中调整），`F5` 或按钮手动刷新
- 滚轮滚动，`Home` 跳到顶部，`End` 跳到底部，右侧滚动条指示位置
- 底部显示日志路径、行数、文件大小

### 3. 网桥 Bridge（供 AI / 脚本直接接入游戏）

mod 会在游戏内启动一个**仅绑定 `127.0.0.1` 的本地 HTTP 服务**（默认端口 `17800`），
让外部程序（VS Code 里的 AI 助手、你自己的脚本）**无需进游戏**就能：

- **执行指令**：`POST /api/command`（以**控制台权限**执行，无需作弊/op；返回 `success` 与反馈）
- **执行并抓聊天**：`POST /api/runchat`（AI 测试首选：执行后抓取新增 `[CHAT]` 消息）
- **批量执行**：`POST /api/batch`
- **发送聊天消息**：`POST /api/chat`（支持 system 广播 / `say` / `tellraw` 三种模式）
- **读取日志**：`GET /api/logs`（尾部读取 / 级别过滤 / 关键词搜索 / 增量偏移）
- **世界状态快照**：`GET /api/state`（世界/时间/玩家位置/数据包/计分板/bossbar/游戏规则）
- **GUI 自动化**：`GET /api/gui`、`GET /api/dialog`、`POST /api/action`、`POST /api/press`、`POST /api/click`
- **世界重启**：`POST /api/worldrestart`（保存退出到标题画面并自动重进 —— 清 26.x 宏展开缓存）
- **截图**：`POST /api/screenshot`（截取游戏窗口画面，保存到 `screenshots/` 并返回路径）

接口一览：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/health` | 健康检查（含 mod 版本） |
| GET | `/api/status` | 游戏状态（服务器运行、玩家、日志路径、mod 版本） |
| POST | `/api/command` | body `{"command":"tick rate 20","as":"玩家","brief":false,"skip":[]}` |
| POST | `/api/runchat` | body `{"command":"...","as":"玩家","wait_ms":300,"ticks":0,"brief":false,"skip":[]}`，返回 `{feedback, chat, success}` |
| POST | `/api/batch` | body `{"commands":["...","..."],"as":"玩家","wait_ms":300}`，返回 `{results, chat, success}` |
| POST | `/api/chat` | body `{"message":"你好","mode":"system\|say\|tellraw","target":"@a"}` |
| GET | `/api/logs` | query `lines=200&level=error&search=Failed&after=12345&chat=1&dedup=1&ctx=2` |
| GET | `/api/state` | 世界状态快照 |
| GET | `/api/gui` | 当前界面可点击控件及屏幕坐标 |
| GET | `/api/dialog` | 当前对话框定义（标题/正文/按钮及命令） |
| POST | `/api/action` | 按 index 执行对话框按钮（`-1` = 取消/退出） |
| POST | `/api/press` | 按 index 触发控件（不依赖坐标） |
| POST | `/api/click` | 像素坐标点击（真实鼠标事件） |
| POST | `/api/worldrestart` | 世界重启（需单人世界） |
| POST | `/api/screenshot` | 截图（返回保存文件路径） |

> `brief:true` 丢弃 data dump / 记分板噪音；`skip` 为正则列表（字符串或数组）用于丢弃指定行。

配套 PowerShell 脚本 `bridge.ps1`：

```powershell
.\bridge.ps1 status
.\bridge.ps1 state
.\bridge.ps1 command "reload"
.\bridge.ps1 command "tick rate 20"
.\bridge.ps1 runchat "function x" -As 玩家 -Brief
.\bridge.ps1 runchat "function x" -As 玩家 -Ticks 20
.\bridge.ps1 batch "cmd1;cmd2;cmd3" -As 玩家
.\bridge.ps1 chat "大家好"
.\bridge.ps1 logs -Level error -Search "Failed"
.\bridge.ps1 worldrestart
.\bridge.ps1 screenshot
```

> ⚠️ 网桥仅绑定本机回环地址，局域网不可访问。但它**没有默认鉴权**，本机上的任何进程都能调用
> （包括执行任意指令）。若你的电脑上有其他不受信任的程序，请在配置里设置 `bridgeToken`。

## 安装 / 使用

1. 把 `build/libs/dp_devtools-<版本>.jar` 放进 `mods` 文件夹
   （需要 [Fabric Loader](https://fabricmc.net/) 与 [Fabric API](https://modrinth.com/mod/fabric-api)）
2. 进入世界后按 `K` / `L` 使用
3. 按键可在「选项 → 控制」中修改（搜索 “DataPack DevTools”）
4. 发送指令需要**操作员权限**（单机开作弊 / 局域网管理员）；网桥接口走控制台权限，不需要

## 配置文件

首次运行自动生成 `config/dp_devtools.json`（支持 `//` 注释）：

```jsonc
{
  // 快速指令列表：发送界面中一键点击执行
  "quickCommands": ["/reload", "/tick rate 20", "/tick rate 0", "/kill @e[type=item]"],
  // 日志查看器最多保留的行数
  "logMaxLines": 2000,
  // 日志自动刷新间隔（秒），0 = 不自动刷新
  "autoRefreshSeconds": 2,
  // 发送指令/聊天后是否保持窗口打开
  "stayOpenAfterSend": false,
  // 日志文件路径（相对游戏目录）
  "logFile": "logs/latest.log",
  // 退出存档卡死兜底：退出前清空聊天记录，避免聊天遍历 NPE 把服务端线程弄死
  "fixChatFreezeOnExit": true,
  // ── 网桥：本地 HTTP 服务，供外部（AI/脚本）执行指令、发消息、读日志 ──
  // 是否启用网桥
  "bridgeEnabled": true,
  // 网桥端口（仅绑定 127.0.0.1 本机）
  "bridgePort": 17800,
  // 网桥鉴权 token（留空 = 不鉴权；本机其他进程可访问，请注意）
  "bridgeToken": ""
}
```

## 开发

### 一次性配置

脚本通过 [`dppaths.py`](./dppaths.py) 解析游戏目录，**仓库里不含任何个人路径**。
三选一：

```powershell
# A. 写一份本机私有配置（已被 .gitignore）
copy discover.json.example discover.json   # 然后改成你的路径

# B. 环境变量
$env:MC_VERSION_DIR = "D:\...\versions\26.3 Rhythm_Axe"

# C. 生成配置（读取你当前环境）
python dppaths.py --init "D:\...\versions\26.3 Rhythm_Axe"
```

`MC_ROOT` 与 `MC_JAVA_HOME` 可选；不填时由 `MC_VERSION_DIR` 自动推导
（java 运行时取自版本 json 的 `javaVersion.component`）。

### 构建

```powershell
.\gradlew.bat build
```

### 开发启动（热更新工作流）

```powershell
# 游戏目录 = 指定实例（共用存档/数据包/资源包/日志），jar 临时移出以便类路径生效
.\dev_client.ps1
.\dev_client.ps1 -Instance "D:\...\versions\26.3 Rhythm_Axe"
```

> `dev_client.ps1` 会调用 `gradle runClient -PgameDir=<实例目录>`；不加 `-PgameDir` 时
> Gradle 用默认的 `./run` 目录。

### 自动重启（改完代码直接重开游戏）

`restart_game.py` 会：停游戏 → 部署 `build/libs` 的 jar → 用
[`make_launch_cmd.py`](./make_launch_cmd.py) 从**版本 json** 重建启动命令 → 以 argv 列表拉起。

```powershell
python restart_game.py              # 部署 + 重启
python restart_game.py --no-build   # 只重启
```

> 启动命令里的 `--username` / `--uuid` 默认用离线占位值（单机足够）。
> 需要真实账号时用 `--username <名字> --uuid <UUID>` 或环境变量 `MC_USERNAME` / `MC_UUID`。
> **注意**：`game_launch_cmd.txt` 会记录登录令牌，已被 `.gitignore` 排除，请勿手动提交。

## 技术说明

- 纯客户端功能，无服务端逻辑
- 发送消息/指令：`ClientPacketListener#sendChat / sendCommand`
- 日志读取：`RandomAccessFile` 增量读取 + 环形缓冲（只保留最近 N 行）
- 界面渲染：使用 26.x 新版渲染 API（`GuiGraphicsExtractor`）
- Mixin：`GameRendererAccessor`、`DialogScreenAccessor`
  （GUI 自动化所需）、`MinecraftChatFreezeGuardMixin` / `ChatComponentFreezeGuardMixin`（退出卡死兜底）
  > 26.3 起 `MouseHandler` 的 `onMove` 改为 public 且签名为 `(long,double,double,double,double)`，
  > 因此不再需要 `MouseHandlerAccessor`，直接调用 `mouse.onMove(handle, x, y, 0.0, 0.0)` 即可。

## 目录结构

```
dppaths.py            实例路径解析（环境变量 / discover.json / 命令行）
discover.json(.example) 本机私有路径配置（.example 进仓库，真配置不进）
build.gradle          需要 -PgameDir 或 MC_VERSION_DIR 才指定 runClient 目录
bridge.ps1            网桥命令行客户端
dev_client.ps1        gradle runClient + 临时移出重复 jar
restart_game.py       停游戏 → 部署 jar → 拉起
make_launch_cmd.py    从版本 json 重建启动命令
switch_mod.ps1        mods 里 dp_devtools 旧 jar 归档
_chkproc.ps1 / _wait.ps1 / _dep29.ps1   调试小工具
scripts/              个人调试脚本（.gitignore 排除，不进仓库）
```

## License

MIT，见 [LICENSE](./LICENSE)。

本项目与 Mojang Studios / Microsoft 无关联。
