package dev.dpdevtools.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.fabricmc.loader.api.FabricLoader;

/**
 * 配置文件（config/dp_devtools.json）。
 * 支持 // 行注释，方便手动编辑。
 */
public class DevToolsConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final String FILE_NAME = "dp_devtools.json";

	/** 全局单例，首次访问时自动加载 */
	public static final DevToolsConfig INSTANCE = load();

	/** 快速指令列表（在发送界面中一键点击发送，支持 / 指令与普通聊天） */
	public List<String> quickCommands = new ArrayList<>(List.of(
			"/reload",
			"/tick rate 20",
			"/tick rate 0",
			"/kill @e[type=item]",
			"/gamerule doDaylightCycle false",
			"/say §a[开发] 这是一条测试消息"));

	/** 日志查看器最多保留的行数 */
	public int logMaxLines = 2000;

	/** 日志查看器自动刷新间隔（秒），0 表示不自动刷新 */
	public int autoRefreshSeconds = 2;

	/** 发送指令/聊天后是否保持窗口打开（方便连续执行多条） */
	public boolean stayOpenAfterSend = false;

	/** 日志文件路径（相对游戏目录） */
	public String logFile = "logs/latest.log";

	// ── 稳定性兜底 ──

	/**
	 * 退出存档卡死兜底（默认开）。
	 * 详见 dev.dpdevtools.client.mixin.MinecraftChatFreezeGuardMixin 的说明。
	 */
	public boolean fixChatFreezeOnExit = true;

	// ── 网桥（Bridge）：本地 HTTP 服务，供外部（AI/脚本）执行指令、发消息、读日志 ──

	/** 是否启用网桥 */
	public boolean bridgeEnabled = true;

	/** 网桥监听端口（仅绑定 127.0.0.1 本机） */
	public int bridgePort = 17800;

	/** 网桥鉴权 token（留空 = 不鉴权；本机其他进程可访问，请注意） */
	public String bridgeToken = "";

	private static Path configPath() {
		return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
	}

	private static DevToolsConfig load() {
		DevToolsConfig cfg = new DevToolsConfig();
		Path path = configPath();
		if (!Files.exists(path)) {
			cfg.save();
			return cfg;
		}
		try {
			String raw = Files.readString(path, StandardCharsets.UTF_8);
			JsonObject obj = JsonParser.parseString(stripComments(raw)).getAsJsonObject();
			cfg.applyJson(obj);
		} catch (Exception e) {
			DpDevToolsLog.warn("读取配置文件失败，使用默认配置: {}", e.toString());
		}
		return cfg;
	}

	public void save() {
		try {
			Path path = configPath();
			Files.createDirectories(path.getParent());
			Files.writeString(path, toJsonString(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			DpDevToolsLog.warn("保存配置文件失败: {}", e.toString());
		}
	}

	private void applyJson(JsonObject obj) {
		if (obj.has("quickCommands") && obj.get("quickCommands").isJsonArray()) {
			JsonArray arr = obj.getAsJsonArray("quickCommands");
			List<String> list = new ArrayList<>();
			for (JsonElement e : arr) {
				if (e.isJsonPrimitive()) {
					list.add(e.getAsString());
				}
			}
			this.quickCommands = list;
		}
		if (obj.has("logMaxLines")) this.logMaxLines = obj.get("logMaxLines").getAsInt();
		if (obj.has("autoRefreshSeconds")) this.autoRefreshSeconds = obj.get("autoRefreshSeconds").getAsInt();
		if (obj.has("stayOpenAfterSend")) this.stayOpenAfterSend = obj.get("stayOpenAfterSend").getAsBoolean();
		if (obj.has("logFile")) this.logFile = obj.get("logFile").getAsString();
		if (obj.has("fixChatFreezeOnExit")) this.fixChatFreezeOnExit = obj.get("fixChatFreezeOnExit").getAsBoolean();
		if (obj.has("bridgeEnabled")) this.bridgeEnabled = obj.get("bridgeEnabled").getAsBoolean();
		if (obj.has("bridgePort")) this.bridgePort = obj.get("bridgePort").getAsInt();
		if (obj.has("bridgeToken")) this.bridgeToken = obj.get("bridgeToken").getAsString();
	}

	private String toJsonString() {
		StringBuilder sb = new StringBuilder();
		sb.append("{\n");
		sb.append("  // 快速指令列表：发送界面中一键点击执行。以 / 开头为指令，否则作为聊天消息发送\n");
		sb.append("  \"quickCommands\": ").append(jsonArray(quickCommands)).append(",\n");
		sb.append("  // 日志查看器最多保留的行数\n");
		sb.append("  \"logMaxLines\": ").append(logMaxLines).append(",\n");
		sb.append("  // 日志自动刷新间隔（秒），0 = 不自动刷新\n");
		sb.append("  \"autoRefreshSeconds\": ").append(autoRefreshSeconds).append(",\n");
		sb.append("  // 发送指令/聊天后是否保持窗口打开\n");
		sb.append("  \"stayOpenAfterSend\": ").append(stayOpenAfterSend).append(",\n");
		sb.append("  // 日志文件路径（相对游戏目录）\n");
		sb.append("  \"logFile\": ").append(GSON.toJson(logFile)).append(",\n");
		sb.append("  // 退出存档卡死兜底：退出前清空聊天记录，避免聊天遍历 NPE 把服务端线程弄死\n");
		sb.append("  \"fixChatFreezeOnExit\": ").append(fixChatFreezeOnExit).append(",\n");
		sb.append("  // ── 网桥：本地 HTTP 服务，供外部（AI/脚本）执行指令、发消息、读日志 ──\n");
		sb.append("  // 是否启用网桥\n");
		sb.append("  \"bridgeEnabled\": ").append(bridgeEnabled).append(",\n");
		sb.append("  // 网桥端口（仅绑定 127.0.0.1 本机）\n");
		sb.append("  \"bridgePort\": ").append(bridgePort).append(",\n");
		sb.append("  // 网桥鉴权 token（留空 = 不鉴权）\n");
		sb.append("  \"bridgeToken\": ").append(GSON.toJson(bridgeToken)).append("\n");
		sb.append("}\n");
		return sb.toString();
	}

	/** 生成单行 JSON 数组字符串 */
	private static String jsonArray(List<String> list) {
		StringBuilder sb = new StringBuilder("[");
		for (int i = 0; i < list.size(); i++) {
			if (i > 0) {
				sb.append(", ");
			}
			sb.append(GSON.toJson(list.get(i)));
		}
		sb.append("]");
		return sb.toString();
	}

	/** 移除 // 与 /* *\/ 注释（不会误删字符串内的内容） */
	static String stripComments(String json) {
		StringBuilder sb = new StringBuilder(json.length());
		boolean inString = false;
		boolean escape = false;
		for (int i = 0; i < json.length(); i++) {
			char c = json.charAt(i);
			if (inString) {
				sb.append(c);
				if (escape) {
					escape = false;
				} else if (c == '\\') {
					escape = true;
				} else if (c == '"') {
					inString = false;
				}
			} else if (c == '"') {
				inString = true;
				sb.append(c);
			} else if (c == '/' && i + 1 < json.length() && json.charAt(i + 1) == '/') {
				while (i < json.length() && json.charAt(i) != '\n') {
					i++;
				}
			} else if (c == '/' && i + 1 < json.length() && json.charAt(i + 1) == '*') {
				i += 2;
				while (i + 1 < json.length() && !(json.charAt(i) == '*' && json.charAt(i + 1) == '/')) {
					i++;
				}
				i++;
			} else {
				sb.append(c);
			}
		}
		return sb.toString();
	}
}
