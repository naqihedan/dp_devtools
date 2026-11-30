package dev.dpdevtools;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import dev.dpdevtools.bridge.BridgeServer;
import dev.dpdevtools.config.DevToolsConfig;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;

/**
 * 数据包开发工具（DataPack DevTools）主入口。
 * 本 mod 主要用于辅助开发 Minecraft 地图数据包：
 * - 在游戏内一键发送聊天消息 / 执行指令（客户端按键 K）
 * - 快速查看游戏日志（latest.log），便于排查数据包报错（客户端按键 L）
 * - 网桥（Bridge）：本地 HTTP 服务，供外部（AI 助手 / 脚本）直接执行指令、发消息、读日志
 */
public class DpDevTools implements ModInitializer {
	public static final String MOD_ID = "dp_devtools";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitialize() {
		// 提前加载配置（首次运行会生成默认配置文件）
		DevToolsConfig.INSTANCE.getClass();

		// 网桥：本地 HTTP 服务，供外部直接执行指令/发消息/读日志
		if (DevToolsConfig.INSTANCE.bridgeEnabled) {
			BridgeServer.start(DevToolsConfig.INSTANCE.bridgePort, DevToolsConfig.INSTANCE.bridgeToken);
		}

		// 跟踪服务器生命周期（网桥需要拿到 MinecraftServer 才能执行指令）
		ServerLifecycleEvents.SERVER_STARTED.register(server -> {
			BridgeServer.setServer(server);
			LOGGER.info("[DataPack DevTools] 服务器已启动，网桥就绪: {}", BridgeServer.getUrl());
		});
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> BridgeServer.setServer(null));

		LOGGER.info("[DataPack DevTools] 已加载。按 K 打开指令/聊天发送器，按 L 打开游戏日志查看器。");
	}
}
