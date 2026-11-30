package dev.dpdevtools.client;

import dev.dpdevtools.config.DevToolsConfig;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;

public class DpDevToolsClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		// 提前加载配置（首次运行会生成默认配置文件）
		DevToolsConfig.INSTANCE.getClass();

		// 网桥客户端侧动作（世界重启/截图）注册
		ClientBridgeActions.register();

		// 关键：必须在 GameOptions 初始化前触发 DevKeybinds 的静态初始化（注册按键），
		// 否则按键注册会因 "GameOptions has already been initialised" 崩溃。
		DevKeybinds.init();

		// 每游戏刻检测按键
		ClientTickEvents.END_CLIENT_TICK.register(DevKeybinds::tick);

		// 启动自动加载最近世界（-Ddpdevtools.autoload=true 时生效，配合外部重启脚本）
		ClientTickEvents.END_CLIENT_TICK.register(AutoLoadWorld::tick);
	}
}
