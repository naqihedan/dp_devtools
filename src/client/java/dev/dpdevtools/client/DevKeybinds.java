package dev.dpdevtools.client;

import com.mojang.blaze3d.platform.InputConstants;

import dev.dpdevtools.client.screen.CommandSenderScreen;
import dev.dpdevtools.client.screen.LogViewerScreen;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;

/**
 * 按键绑定：
 * - K：打开 指令/聊天 发送器
 * - L：打开 游戏日志 查看器
 * 可在 选项 → 控制 中修改。
 */
public final class DevKeybinds {
	public static final KeyMapping OPEN_SENDER = KeyMappingHelper.registerKeyMapping(
			new KeyMapping("key.dp_devtools.open_sender", InputConstants.KEY_K, KeyMapping.Category.MISC));
	public static final KeyMapping OPEN_LOG_VIEWER = KeyMappingHelper.registerKeyMapping(
			new KeyMapping("key.dp_devtools.open_log_viewer", InputConstants.KEY_L, KeyMapping.Category.MISC));

	private DevKeybinds() {
	}

	/**
	 * 触发本类静态初始化（注册按键）。
	 * 必须在 {@code GameOptions} 创建之前调用（即在 onInitializeClient 中调用），
	 * 否则 Fabric 的 KeyMappingHelper 会抛 "GameOptions has already been initialised"。
	 */
	public static void init() {
		// 调用静态方法会触发 <clinit>，从而执行上面两个 registerKeyMapping
	}

	/** 每游戏刻调用：检测按键点击并打开对应界面 */
	public static void tick(Minecraft client) {
		while (OPEN_SENDER.consumeClick()) {
			client.setScreenAndShow(new CommandSenderScreen());
		}
		while (OPEN_LOG_VIEWER.consumeClick()) {
			client.setScreenAndShow(new LogViewerScreen());
		}
	}
}
