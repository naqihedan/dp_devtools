package dev.dpdevtools.client.send;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

/**
 * 聊天消息 / 指令 发送工具。
 * 以 / 开头的文本作为指令发送，其余作为聊天消息发送。
 * 与在聊天框输入的效果一致（需要玩家有对应权限，单机开作弊 / 局域网管理员即可）。
 */
public final class CommandSender {
	private CommandSender() {
	}

	/**
	 * 发送消息或指令。
	 *
	 * @return 是否成功发送（未进入世界 / 不在服务器中时失败）
	 */
	public static boolean send(String text) {
		if (text == null || text.isBlank()) {
			return false;
		}
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		if (player == null || player.connection == null) {
			return false;
		}
		if (text.startsWith("/")) {
			player.connection.sendCommand(text.substring(1));
		} else {
			player.connection.sendChat(text);
		}
		return true;
	}

	public static boolean isCommand(String text) {
		return text != null && text.startsWith("/");
	}
}
