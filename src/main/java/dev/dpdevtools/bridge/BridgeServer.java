package dev.dpdevtools.bridge;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.exceptions.CommandSyntaxException;

import dev.dpdevtools.DpDevTools;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.bossevents.CustomBossEvent;
import net.minecraft.server.level.ServerPlayer;

/**
 * 网桥（Bridge）：在游戏内启动一个仅绑定 127.0.0.1 的本地 HTTP 服务，
 * 供外部（AI 助手 / 脚本）直接执行游戏指令、发送聊天消息、读取游戏日志。
 *
 * <p>API 一览（路径前缀 /api）：
 * <ul>
 *   <li>GET  /health           健康检查（含 mod 版本）</li>
 *   <li>GET  /status           游戏状态（服务器是否运行、在线玩家、日志路径、mod 版本）</li>
 *   <li>POST /command          执行指令（控制台权限，无需作弊/op），body: {"command":"...","as":"玩家","brief":false,"skip":[...]}</li>
 *   <li>POST /runchat          执行指令并抓取执行后新增的 [CHAT] 消息，body: {"command":"...","as":"玩家","wait_ms":300,"ticks":0,"brief":false,"skip":[...]}</li>
 *   <li>POST /batch            批量执行指令（依次执行并各自返回反馈+整体 chat），body: {"commands":[...],"as":"玩家","wait_ms":300}</li>
 *   <li>POST /chat             发送聊天消息，body: {"message":"...","mode":"system|say|tellraw","target":"@a"}</li>
 *   <li>GET  /logs             读取日志尾部，query: lines/level/search/after/regex/chat/trim/ctx/dedup</li>
 *   <li>GET  /state            世界状态快照（世界/时间/玩家位置/数据包/计分板/bossbar/游戏规则）</li>
 *   <li>POST /worldrestart     保存并退出当前世界到标题画面，稍后自动重进同一世界（清 26.x 宏展开缓存）</li>
 *   <li>POST /screenshot       截取当前游戏窗口画面并保存到 screenshots/，返回文件路径</li>
 * </ul>
 *
 * <p>鉴权：配置了 bridgeToken 时，请求需带 X-Auth-Token 头或 ?token= 参数。
 */
public final class BridgeServer {
	public static final int DEFAULT_PORT = 17800;

	/** 客户端侧动作（世界重启/截图/重载资源包），由客户端源码集注册；服务端环境下为 null */
	public interface ClientActions {
		JsonObject restartWorld();

		JsonObject screenshot();

		/** 等价于 F3+T：重载资源包（贴图/模型）。不是 /reload（那只重载数据包） */
		JsonObject reloadResources();

			/** 在窗口像素坐标 (x,y) 处点击；button = GLFW 0/1（左/右）。走真实鼠标事件。 */
			JsonObject click(int x, int y, int button);

			/** 列出当前 GUI 的可点控件及其坐标（配合 click 使用）。 */
			JsonObject gui();

			/** 按 index 直接触发控件（按钮执行 action / 复选框翻转；不依赖坐标）。 */
			JsonObject press(int index);

			/** 在屏幕坐标处滚动（自绘滚动列表测试）。 */
			JsonObject scroll(int x, int y, double amount);

			/** 向 index 对应的输入框写入文本（测试用）。 */
			JsonObject setText(int index, String text);

			/** 读出当前对话框的完整定义（标题/正文/按钮及其命令）。 */
			JsonObject dialog();

			/** 按 index 直接派发对话框按钮的 action（-1 = 取消/退出）。 */
			JsonObject action(int index);
	}

	private static volatile MinecraftServer server;
	private static volatile String token = "";
	private static volatile int port = DEFAULT_PORT;
	private static volatile HttpServer httpServer;
	private static volatile ClientActions clientActions;
	private static final long START_TIME = System.currentTimeMillis();

	private BridgeServer() {
	}

	public static void setServer(MinecraftServer s) {
		server = s;
	}

	public static void setClientActions(ClientActions a) {
		clientActions = a;
	}

	/** 读取 mod 自身版本号（fabric.mod.json 中展开） */
	private static String modVersion() {
		try {
			return FabricLoader.getInstance().getModContainer("dp_devtools")
					.map(c -> c.getMetadata().getVersion().getFriendlyString())
					.orElse("unknown");
		} catch (Exception e) {
			return "unknown";
		}
	}

	public static void start(int configuredPort, String configuredToken) {
		if (httpServer != null) {
			return;
		}
		token = configuredToken == null ? "" : configuredToken;
		port = configuredPort > 0 ? configuredPort : DEFAULT_PORT;
		try {
			httpServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
			httpServer.createContext("/api/health", BridgeServer::handleHealth);
			httpServer.createContext("/api/status", BridgeServer::handleStatus);
			httpServer.createContext("/api/command", BridgeServer::handleCommand);
			httpServer.createContext("/api/runchat", BridgeServer::handleRunChat);
			httpServer.createContext("/api/batch", BridgeServer::handleBatch);
			httpServer.createContext("/api/chat", BridgeServer::handleChat);
			httpServer.createContext("/api/logs", BridgeServer::handleLogs);
			httpServer.createContext("/api/state", BridgeServer::handleState);
			httpServer.createContext("/api/worldrestart", BridgeServer::handleWorldRestart);
			httpServer.createContext("/api/screenshot", BridgeServer::handleScreenshot);
			httpServer.createContext("/api/reloadresources", BridgeServer::handleReloadResources);
		httpServer.createContext("/api/click", BridgeServer::handleClick);
		httpServer.createContext("/api/gui", BridgeServer::handleGui);
				httpServer.createContext("/api/dialog", BridgeServer::handleDialog);
				httpServer.createContext("/api/action", BridgeServer::handleAction);
			httpServer.createContext("/api/press", BridgeServer::handlePress);
			httpServer.createContext("/api/scroll", BridgeServer::handleScroll);
			httpServer.createContext("/api/type", BridgeServer::handleType);
			httpServer.setExecutor(Executors.newCachedThreadPool(r -> {
				Thread t = new Thread(r, "dp-devtools-bridge");
				t.setDaemon(true);
				return t;
			}));
			httpServer.start();
			DpDevTools.LOGGER.info("[DataPack DevTools] 网桥已启动: http://127.0.0.1:{}/api/status"
					+ (token.isEmpty() ? "（无鉴权，仅本机可访问）" : "（带 token 鉴权）"), port);
		} catch (Exception e) {
			DpDevTools.LOGGER.error("[DataPack DevTools] 网桥启动失败: {}", e.toString());
		}
	}

	public static String getUrl() {
		return "http://127.0.0.1:" + port + "/api/status";
	}

	public static boolean isServerRunning() {
		MinecraftServer srv = server;
		return srv != null && srv.isRunning();
	}

	private static Path logFile() {
		return FabricLoader.getInstance().getGameDir().resolve("logs/latest.log");
	}

	// ───────────────────────── 处理函数 ─────────────────────────

	private static void handleHealth(HttpExchange ex) throws IOException {
		JsonObject res = new JsonObject();
		res.addProperty("ok", true);
		res.addProperty("mod", "dp_devtools");
		res.addProperty("mod_version", modVersion());
		sendJson(ex, 200, res);
	}

	private static void handleStatus(HttpExchange ex) throws IOException {
		if (!authOk(ex)) {
			sendJson(ex, 401, errorJson("未授权（token 不匹配）"));
			return;
		}
		JsonObject res = new JsonObject();
		res.addProperty("ok", true);
		MinecraftServer srv = server;
		boolean running = srv != null && srv.isRunning();
		res.addProperty("server_running", running);
		res.addProperty("game_version", srv != null ? srv.getServerVersion() : null);
		res.addProperty("mod_version", modVersion());
		JsonArray players = new JsonArray();
		if (running) {
			for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
				players.add(p.getGameProfile().name());
			}
		}
		res.add("players", players);
		res.addProperty("log_file", logFile().toString());
		res.addProperty("uptime_seconds", (System.currentTimeMillis() - START_TIME) / 1000);
		sendJson(ex, 200, res);
	}

	private static void handleCommand(HttpExchange ex) throws IOException {
		if (!requireMethod(ex, "POST")) {
			return;
		}
		if (!authOk(ex)) {
			sendJson(ex, 401, errorJson("未授权（token 不匹配）"));
			return;
		}
		JsonObject body = readBody(ex);
		if (body == null) {
			sendJson(ex, 400, errorJson("请求体不是合法 JSON"));
			return;
		}
		String command = body.has("command") ? body.get("command").getAsString() : "";
		if (command.isBlank()) {
			sendJson(ex, 400, errorJson("缺少 command 参数"));
			return;
		}
		// as：以指定玩家身份执行（execute as <玩家> run ...），让 @s 指向玩家、tellraw @s 生效
		String as = body.has("as") ? body.get("as").getAsString() : "";
		boolean brief = body.has("brief") && body.get("brief").getAsBoolean();
		List<Pattern> skip = parseSkipPatterns(body);
		String execCommand = as.isBlank() ? command : "execute as " + as + " run " + command;
		if (!isServerRunning()) {
			sendJson(ex, 409, errorJson("服务器未运行（请先进入世界）"));
			return;
		}
		JsonObject res = executeOnServer(execCommand, brief, skip);
		res.addProperty("as", as);
		sendJson(ex, 200, res);
	}

	/**
	 * 执行指令并抓取执行后新增的 [CHAT] 消息（AI 测试函数的首选接口）。
	 * body: {"command":"...", "as":"玩家", "wait_ms":300}
	 * 先记录日志偏移 → 执行（可 as 玩家）→ 等待 wait_ms 让客户端渲染聊天 → 读取新增 [CHAT] 内容。
	 */
	private static void handleRunChat(HttpExchange ex) throws IOException {
		if (!requireMethod(ex, "POST")) {
			return;
		}
		if (!authOk(ex)) {
			sendJson(ex, 401, errorJson("未授权（token 不匹配）"));
			return;
		}
		JsonObject body = readBody(ex);
		if (body == null) {
			sendJson(ex, 400, errorJson("请求体不是合法 JSON"));
			return;
		}
		String command = body.has("command") ? body.get("command").getAsString() : "";
		if (command.isBlank()) {
			sendJson(ex, 400, errorJson("缺少 command 参数"));
			return;
		}
		String as = body.has("as") ? body.get("as").getAsString() : "";
		int waitMs = body.has("wait_ms") ? body.get("wait_ms").getAsInt() : 300;
		int ticks = body.has("ticks") ? body.get("ticks").getAsInt() : 0;
		boolean brief = body.has("brief") && body.get("brief").getAsBoolean();
		List<Pattern> skip = parseSkipPatterns(body);
		if (!isServerRunning()) {
			sendJson(ex, 409, errorJson("服务器未运行（请先进入世界）"));
			return;
		}

		long before = logSize();
		String execCommand = as.isBlank() ? command : "execute as " + as + " run " + command;
		JsonObject exec = executeOnServer(execCommand, brief, skip);
		// ticks 等待（每刻约 50ms）与 wait_ms 取较大者，用于刻级系统
		long sleepMs = Math.max(waitMs, ticks * 50L);
		try {
			Thread.sleep(Math.max(0, Math.min(30000, sleepMs)));
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		long after = logSize();

		JsonObject res = new JsonObject();
		res.addProperty("ok", true);
		res.addProperty("command", command);
		res.addProperty("as", as);
		res.addProperty("success", exec.has("success") && exec.get("success").getAsBoolean());
		if (exec.has("feedback")) {
			res.add("feedback", exec.get("feedback"));
		}
		JsonArray chat = new JsonArray();
		if (after > before) {
			try {
				List<String> delta = BridgeLogs.readRangeLines(logFile(), before, after - before);
				for (String line : delta) {
					String c = BridgeLogs.chatContent(line);
					if (c != null) {
						chat.add(c);
					}
				}
			} catch (IOException e) {
				// 忽略增量读取失败
			}
		}
		res.add("chat", chat);
		res.addProperty("count", chat.size());
		sendJson(ex, 200, res);
	}

	private static long logSize() {
		try {
			return Files.size(logFile());
		} catch (IOException e) {
			return 0;
		}
	}

	private static void handleChat(HttpExchange ex) throws IOException {
		if (!requireMethod(ex, "POST")) {
			return;
		}
		if (!authOk(ex)) {
			sendJson(ex, 401, errorJson("未授权（token 不匹配）"));
			return;
		}
		JsonObject body = readBody(ex);
		if (body == null) {
			sendJson(ex, 400, errorJson("请求体不是合法 JSON"));
			return;
		}
		String message = body.has("message") ? body.get("message").getAsString() : "";
		if (message.isBlank()) {
			sendJson(ex, 400, errorJson("缺少 message 参数"));
			return;
		}
		String mode = body.has("mode") ? body.get("mode").getAsString() : "system";
		String target = body.has("target") ? body.get("target").getAsString() : "@a";
		if (!isServerRunning()) {
			sendJson(ex, 409, errorJson("服务器未运行（请先进入世界）"));
			return;
		}
		JsonObject res;
		switch (mode.toLowerCase()) {
			case "say" -> {
				// 走指令 /say，带 [Server] 前缀
				res = executeOnServer("say " + message);
			}
			case "tellraw" -> {
				JsonObject text = new JsonObject();
				text.addProperty("text", message);
				res = executeOnServer("tellraw " + target + " " + text);
			}
			default -> {
				// system：以系统消息广播，无前缀
				MinecraftServer srv = server;
				res = new JsonObject();
				srv.executeIfPossible(() ->
						srv.getPlayerList().broadcastSystemMessage(Component.literal(message), false));
				res.addProperty("ok", true);
				res.addProperty("mode", "system");
			}
		}
		res.addProperty("message", message);
		res.addProperty("target", target);
		sendJson(ex, 200, res);
	}

	private static void handleLogs(HttpExchange ex) throws IOException {
		if (!authOk(ex)) {
			sendJson(ex, 401, errorJson("未授权（token 不匹配）"));
			return;
		}
		Map<String, String> q = queryParams(ex);
		int lines = parseInt(q.get("lines"), 200);
		lines = Math.max(1, Math.min(BridgeLogs.MAX_LINES, lines));
		String level = q.get("level");
		String search = q.get("search");
		long after = parseLong(q.get("after"), 0);
		boolean regex = parseBool(q.get("regex"), false);
		boolean chatOnly = parseBool(q.get("chat"), false);
		boolean trim = parseBool(q.get("trim"), false);
		boolean dedup = parseBool(q.get("dedup"), false);
		int ctx = parseInt(q.get("ctx"), 0);
		JsonObject res = BridgeLogs.tail(logFile(), lines, level, search, after,
				regex, chatOnly, trim, ctx, dedup);
		res.addProperty("ok", true);
		sendJson(ex, 200, res);
	}

	private static boolean parseBool(String s, boolean def) {
		if (s == null) {
			return def;
		}
		return "1".equals(s) || "true".equalsIgnoreCase(s) || "yes".equalsIgnoreCase(s);
	}

	// ───────────────────────── 工具方法 ─────────────────────────

	/** 在服务器线程上执行指令（控制台权限），等待完成并返回结果 */
	private static JsonObject executeOnServer(String command) {
		return executeOnServer(command, false, null);
	}

	private static JsonObject executeOnServer(String command, boolean brief, List<Pattern> skip) {
		MinecraftServer srv = server;
		CompletableFuture<JsonObject> fut = new CompletableFuture<>();
		srv.executeIfPossible(() -> {
			try {
				CapturingSource cap = new CapturingSource();
				CommandSourceStack src = srv.createCommandSourceStack().withSource(cap);
				// ★ 26.x：函数等命令必须走 Commands.performCommand（ExecutionContext 框架），
				//   直接用 dispatcher.execute(parsed) 会把函数命令节点当普通 brigadier 叶子执行 → "This function should not run"。
				//   brigadier 1.3.10 的 parse 不抛异常（错误内嵌在 ParseResults），需自行检查。
				String cmd = command.startsWith("/") ? command.substring(1) : command;
				boolean ok = true;
				try {
					CommandDispatcher<CommandSourceStack> dispatcher = srv.getCommands().getDispatcher();
					ParseResults<CommandSourceStack> parsed = dispatcher.parse(cmd, src);
					if (!parsed.getExceptions().isEmpty()) {
						ok = false;
						String msg = parsed.getExceptions().values().iterator().next().getMessage();
						cap.messages.add("命令执行失败: " + msg);
					} else {
						srv.getCommands().performCommand(parsed, cmd);
					}
				} catch (Throwable e) {
					ok = false;
					cap.messages.add("命令执行异常: " + e.getMessage());
				}
				JsonObject res = new JsonObject();
				res.addProperty("ok", true);
				res.addProperty("command", command);
				res.addProperty("success", ok);
				JsonArray feedback = new JsonArray();
				for (String m : cap.messages) {
					if (brief && isNoise(m)) {
						continue;
					}
					if (skip != null) {
						boolean drop = false;
						for (Pattern p : skip) {
							if (p.matcher(m).find()) {
								drop = true;
								break;
							}
						}
						if (drop) {
							continue;
						}
					}
					feedback.add(m);
				}
				res.add("feedback", feedback);
				fut.complete(res);
			} catch (Throwable t) {
				fut.complete(errorJson("执行异常: " + t));
			}
		});
		try {
			return fut.get(20, TimeUnit.SECONDS);
		} catch (Exception e) {
			return errorJson("等待执行超时: " + e.getMessage());
		}
	}

	/** brief 模式下丢弃的噪音行（data dump / 记分板赋值 / storage 修改等） */
	private static boolean isNoise(String m) {
		if (m.contains("含有以下内容")) {
			return true;
		}
		if (m.contains("[copy]")) {
			return true;
		}
		if (m.matches("^\\d+$")) {
			return true;
		}
		if (m.matches(".*已将#[^ ]*的\\[.*\\](分数)?设为.*")) {
			return true;
		}
		if (m.matches(".*#[^ ]*在\\[.*\\]记分项里拥有.*")) {
			return true;
		}
		if (m.startsWith("已修改存储")) {
			return true;
		}
		return false;
	}

	/** 解析 skip 参数：JSON 数组或逗号分隔正则字符串，返回 Pattern 列表（无则 null） */
	private static List<Pattern> parseSkipPatterns(JsonObject body) {
		if (!body.has("skip")) {
			return null;
		}
		List<Pattern> list = new ArrayList<>();
		if (body.get("skip").isJsonArray()) {
			for (var el : body.getAsJsonArray("skip")) {
				list.add(Pattern.compile(el.getAsString()));
			}
		} else {
			for (String s : body.get("skip").getAsString().split(",")) {
				if (!s.isBlank()) {
					list.add(Pattern.compile(s.trim()));
				}
			}
		}
		return list.isEmpty() ? null : list;
	}

	/**
	 * 批量执行指令：依次执行并各自返回反馈，整体返回执行期间新增的 [CHAT]。
	 * body: {"commands":[...],"as":"玩家","wait_ms":300,"brief":false,"skip":[...]}
	 */
	private static void handleBatch(HttpExchange ex) throws IOException {
		if (!requireMethod(ex, "POST")) {
			return;
		}
		if (!authOk(ex)) {
			sendJson(ex, 401, errorJson("未授权（token 不匹配）"));
			return;
		}
		JsonObject body = readBody(ex);
		if (body == null || !body.has("commands") || !body.get("commands").isJsonArray()) {
			sendJson(ex, 400, errorJson("缺少 commands 数组参数"));
			return;
		}
		String as = body.has("as") ? body.get("as").getAsString() : "";
		int waitMs = body.has("wait_ms") ? body.get("wait_ms").getAsInt() : 300;
		boolean brief = body.has("brief") && body.get("brief").getAsBoolean();
		List<Pattern> skip = parseSkipPatterns(body);
		if (!isServerRunning()) {
			sendJson(ex, 409, errorJson("服务器未运行（请先进入世界）"));
			return;
		}
		JsonArray commands = body.getAsJsonArray("commands");
		long before = logSize();
		JsonArray results = new JsonArray();
		boolean allOk = true;
		for (int i = 0; i < commands.size(); i++) {
			String c = commands.get(i).getAsString();
			String execCommand = as.isBlank() ? c : "execute as " + as + " run " + c;
			JsonObject r = executeOnServer(execCommand, brief, skip);
			r.addProperty("index", i);
			if (!r.has("success") || !r.get("success").getAsBoolean()) {
				allOk = false;
			}
			results.add(r);
		}
		try {
			Thread.sleep(Math.max(0, Math.min(5000, waitMs)));
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		long after = logSize();
		JsonObject res = new JsonObject();
		res.addProperty("ok", true);
		res.addProperty("count", commands.size());
		res.addProperty("success", allOk);
		res.add("results", results);
		JsonArray chat = new JsonArray();
		if (after > before) {
			try {
				List<String> delta = BridgeLogs.readRangeLines(logFile(), before, after - before);
				for (String line : delta) {
					String c = BridgeLogs.chatContent(line);
					if (c != null) {
						chat.add(c);
					}
				}
			} catch (IOException e) {
				// 忽略增量读取失败
			}
		}
		res.add("chat", chat);
		sendJson(ex, 200, res);
	}

	/** 世界状态快照：世界/时间/玩家/数据包/计分板/bossbar/游戏规则 */
	private static void handleState(HttpExchange ex) throws IOException {
		if (!authOk(ex)) {
			sendJson(ex, 401, errorJson("未授权（token 不匹配）"));
			return;
		}
		JsonObject res = new JsonObject();
		res.addProperty("ok", true);
		MinecraftServer srv = server;
		boolean running = srv != null && srv.isRunning();
		res.addProperty("server_running", running);
		if (running) {
			res.addProperty("world", srv.getWorldData().getLevelName());
			res.addProperty("game_time", srv.overworld().getGameTime());
			JsonArray players = new JsonArray();
			for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
				JsonObject pl = new JsonObject();
				pl.addProperty("name", p.getGameProfile().name());
				JsonArray pos = new JsonArray();
				pos.add(p.getX());
				pos.add(p.getY());
				pos.add(p.getZ());
				pl.add("pos", pos);
				pl.addProperty("dimension", p.level().dimension().identifier().toString());
				pl.addProperty("gamemode", p.gameMode.getGameModeForPlayer().getName());
				pl.addProperty("health", p.getHealth());
				pl.addProperty("selected_slot", p.getInventory().getSelectedSlot());
				pl.addProperty("held_item", p.getMainHandItem().getHoverName().getString());
				players.add(pl);
			}
			res.add("players", players);
			JsonArray packs = new JsonArray();
			for (String id : srv.getPackRepository().getSelectedIds()) {
				packs.add(id);
			}
			res.add("datapacks", packs);
			JsonArray objectives = new JsonArray();
			for (String o : srv.getScoreboard().getObjectiveNames()) {
				objectives.add(o);
			}
			res.add("objectives", objectives);
			JsonArray bossbars = new JsonArray();
			for (CustomBossEvent b : srv.getCustomBossEvents().getEvents()) {
				JsonObject bb = new JsonObject();
				bb.addProperty("id", b.customId().toString());
				bb.addProperty("name", b.getDisplayName().getString());
				bb.addProperty("value", b.value());
				bb.addProperty("max", b.max());
				bb.addProperty("players", b.getPlayers().size());
				bossbars.add(bb);
			}
			res.add("bossbars", bossbars);
			JsonObject gamerules = new JsonObject();
			srv.getGameRules().availableRules().forEach(r ->
					gamerules.addProperty(r.id(), String.valueOf(srv.getGameRules().get(r))));
			res.add("gamerules", gamerules);
		}
		sendJson(ex, 200, res);
	}

	/** 保存并退出当前世界到标题画面，稍后自动重进（清 26.x 宏展开缓存） */
	private static void handleWorldRestart(HttpExchange ex) throws IOException {
		if (!requireMethod(ex, "POST")) {
			return;
		}
		if (!authOk(ex)) {
			sendJson(ex, 401, errorJson("未授权（token 不匹配）"));
			return;
		}
		ClientActions ca = clientActions;
		if (ca == null) {
			sendJson(ex, 409, errorJson("客户端动作不可用（当前为服务端/无客户端侧）"));
			return;
		}
		sendJson(ex, 200, ca.restartWorld());
	}

	/** 截取当前游戏窗口画面并保存到 screenshots/，返回文件路径 */
	private static void handleScreenshot(HttpExchange ex) throws IOException {
		if (!requireMethod(ex, "POST")) {
			return;
		}
		if (!authOk(ex)) {
			sendJson(ex, 401, errorJson("未授权（token 不匹配）"));
			return;
		}
		ClientActions ca = clientActions;
		if (ca == null) {
			sendJson(ex, 409, errorJson("客户端动作不可用（当前为服务端/无客户端侧）"));
			return;
		}
		sendJson(ex, 200, ca.screenshot());
	}

	/** 重载资源包（等价于 F3+T：贴图/模型/模型 JSON 变动的唯一生效途径） */
	private static void handleReloadResources(HttpExchange ex) throws IOException {
		if (!requireMethod(ex, "POST")) {
			return;
		}
		if (!authOk(ex)) {
			sendJson(ex, 401, errorJson("未授权（token 不匹配）"));
			return;
		}
		ClientActions ca = clientActions;
		if (ca == null) {
			sendJson(ex, 409, errorJson("客户端动作不可用（当前为服务端/无客户端侧）"));
			return;
		}
		sendJson(ex, 200, ca.reloadResources());
	}

	/** 在窗口像素坐标点击（真实鼠标事件；AI 测试对话框/菜单按钮用） */
	private static void handleClick(HttpExchange ex) throws IOException {
		if (!requireMethod(ex, "POST")) {
			return;
		}
		if (!authOk(ex)) {
			sendJson(ex, 401, errorJson("未授权（token 不匹配）"));
			return;
		}
		ClientActions ca = clientActions;
		if (ca == null) {
			sendJson(ex, 409, errorJson("客户端动作不可用（当前为服务端/无客户端侧）"));
			return;
		}
		JsonObject body = readBody(ex);
		int x = body.has("x") ? body.get("x").getAsInt() : 0;
		int y = body.has("y") ? body.get("y").getAsInt() : 0;
		int button = body.has("button") ? body.get("button").getAsInt() : 0;
		sendJson(ex, 200, ca.click(x, y, button));
	}

	/** 列出当前 GUI 的可点控件（名字 + 坐标），配合 /api/click */
	private static void handleGui(HttpExchange ex) throws IOException {
		if (!requireMethod(ex, "GET")) {
			return;
		}
		if (!authOk(ex)) {
			sendJson(ex, 401, errorJson("未授权（token 不匹配）"));
			return;
		}
		ClientActions ca = clientActions;
		if (ca == null) {
			sendJson(ex, 409, errorJson("客户端动作不可用（当前为服务端/无客户端侧）"));
			return;
		}
		sendJson(ex, 200, ca.gui());
	}

	/**
	 * 直接读取当前对话框的定义：标题 / 正文 / 每个按钮的 label、tooltip、**将要执行的命令**。
	 *
	 * <p>为什么比 /api/click 好用：命令是否存在、拼得对不对，答案就在 dialog 定义里；
	 * 不需要猜坐标、不受窗口缩放/DPI 影响。
	 */
	private static void handleDialog(HttpExchange ex) throws IOException {
		if (!requireMethod(ex, "GET")) {
			return;
		}
		if (!authOk(ex)) {
			sendJson(ex, 401, errorJson("未授权（token 不匹配）"));
			return;
		}
		ClientActions ca = clientActions;
		if (ca == null) {
			sendJson(ex, 409, errorJson("客户端动作不可用（当前为服务端/无客户端侧）"));
			return;
		}
		sendJson(ex, 200, ca.dialog());
	}

	/**
	 * 按 index 直接派发对话框按钮的 action（等价于点了那个按钮）。
	 *
	 * <p>index 与 /api/dialog 返回的 {@code actions} 数组顺序一致；-1 = 退出/取消按钮。
	 * 走原版 {@code DialogScreen.runAction(ClickEvent)}，与真实点击完全同一条执行路径。
	 */
	private static void handleAction(HttpExchange ex) throws IOException {
		if (!requireMethod(ex, "POST")) {
			return;
		}
		if (!authOk(ex)) {
			sendJson(ex, 401, errorJson("未授权（token 不匹配）"));
			return;
		}
		ClientActions ca = clientActions;
		if (ca == null) {
			sendJson(ex, 409, errorJson("客户端动作不可用（当前为服务端/无客户端侧）"));
			return;
		}
		JsonObject body = readBody(ex);
		int index = body.has("index") ? body.get("index").getAsInt() : 0;
		sendJson(ex, 200, ca.action(index));
	}

	/** 按 index 直接触发控件（按钮执行 action / 复选框翻转，不依赖坐标） */
	private static void handlePress(HttpExchange ex) throws IOException {
			if (!requireMethod(ex, "POST")) {
			return;
		}
		if (!authOk(ex)) {
			sendJson(ex, 401, errorJson("未授权（token 不匹配）"));
			return;
		}
		ClientActions ca = clientActions;
		if (ca == null) {
			sendJson(ex, 409, errorJson("客户端动作不可用（当前为服务端/无客户端侧）"));
			return;
		}
		JsonObject body = readBody(ex);
		int index = body.has("index") ? body.get("index").getAsInt() : 0;
		sendJson(ex, 200, ca.press(index));
	}

	/** 在屏幕坐标处滚动（自绘滚动列表测试） */
	private static void handleScroll(HttpExchange ex) throws IOException {
		if (!requireMethod(ex, "POST")) {
			return;
		}
		if (!authOk(ex)) {
			sendJson(ex, 401, errorJson("未授权（token 不匹配）"));
			return;
		}
		ClientActions ca = clientActions;
		if (ca == null) {
			sendJson(ex, 409, errorJson("客户端动作不可用（当前为服务端/无客户端侧）"));
			return;
		}
		JsonObject body = readBody(ex);
		int x = body.has("x") ? body.get("x").getAsInt() : 0;
		int y = body.has("y") ? body.get("y").getAsInt() : 0;
		double amount = body.has("amount") ? body.get("amount").getAsDouble() : -1;
		sendJson(ex, 200, ca.scroll(x, y, amount));
	}

	/** 向输入框写入文本（测试用） */
	private static void handleType(HttpExchange ex) throws IOException {
		if (!requireMethod(ex, "POST")) {
			return;
		}
		if (!authOk(ex)) {
			sendJson(ex, 401, errorJson("未授权（token 不匹配）"));
			return;
		}
		ClientActions ca = clientActions;
		if (ca == null) {
			sendJson(ex, 409, errorJson("客户端动作不可用（当前为服务端/无客户端侧）"));
			return;
		}
		JsonObject body = readBody(ex);
		int index = body.has("index") ? body.get("index").getAsInt() : 0;
		String text = body.has("text") ? body.get("text").getAsString() : "";
		sendJson(ex, 200, ca.setText(index, text));
	}

	/** 捕获指令输出反馈的 CommandSource */
	private static final class CapturingSource implements CommandSource {
		final List<String> messages = new ArrayList<>();

		@Override
		public void sendSystemMessage(Component component) {
			messages.add(component.getString());
		}

		@Override
		public boolean acceptsSuccess() {
			return true;
		}

		@Override
		public boolean acceptsFailure() {
			return true;
		}

		@Override
		public boolean shouldInformAdmins() {
			return false;
		}

		@Override
		public boolean alwaysAccepts() {
			return true;
		}
	}

	private static boolean requireMethod(HttpExchange ex, String method) throws IOException {
		if (method.equalsIgnoreCase(ex.getRequestMethod())) {
			return true;
		}
		sendJson(ex, 405, errorJson("仅支持 " + method));
		return false;
	}

	private static boolean authOk(HttpExchange ex) {
		String t = token;
		if (t == null || t.isEmpty()) {
			return true;
		}
		String header = ex.getRequestHeaders().getFirst("X-Auth-Token");
		if (t.equals(header)) {
			return true;
		}
		Map<String, String> q = queryParams(ex);
		return t.equals(q.get("token"));
	}

	private static JsonObject readBody(HttpExchange ex) throws IOException {
		try (InputStream in = ex.getRequestBody()) {
			byte[] buf = in.readAllBytes();
			if (buf.length == 0) {
				return new JsonObject();
			}
			try {
				return JsonParser.parseString(new String(buf, StandardCharsets.UTF_8)).getAsJsonObject();
			} catch (Exception e) {
				return null;
			}
		}
	}

	private static Map<String, String> queryParams(HttpExchange ex) {
		Map<String, String> map = new HashMap<>();
		String raw = ex.getRequestURI().getRawQuery();
		if (raw == null || raw.isEmpty()) {
			return map;
		}
		for (String pair : raw.split("&")) {
			int idx = pair.indexOf('=');
			if (idx < 0) {
				map.put(decode(pair), "");
			} else {
				map.put(decode(pair.substring(0, idx)), decode(pair.substring(idx + 1)));
			}
		}
		return map;
	}

	private static String decode(String s) {
		try {
			return URLDecoder.decode(s, StandardCharsets.UTF_8);
		} catch (Exception e) {
			return s;
		}
	}

	private static int parseInt(String s, int def) {
		if (s == null) {
			return def;
		}
		try {
			return Integer.parseInt(s.trim());
		} catch (NumberFormatException e) {
			return def;
		}
	}

	private static long parseLong(String s, long def) {
		if (s == null) {
			return def;
		}
		try {
			return Long.parseLong(s.trim());
		} catch (NumberFormatException e) {
			return def;
		}
	}

	private static JsonObject errorJson(String message) {
		JsonObject res = new JsonObject();
		res.addProperty("ok", false);
		res.addProperty("error", message);
		return res;
	}

	private static void sendJson(HttpExchange ex, int status, JsonObject body) throws IOException {
		byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
		ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
		ex.sendResponseHeaders(status, bytes.length);
		try (OutputStream out = ex.getResponseBody()) {
			out.write(bytes);
		}
	}
}
