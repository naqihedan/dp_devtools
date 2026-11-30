package dev.dpdevtools.client.mixin;

import java.util.List;
import java.util.function.Predicate;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import dev.dpdevtools.DpDevTools;
import dev.dpdevtools.config.DevToolsConfig;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.multiplayer.chat.GuiMessage;

/**
 * 「退出存档卡死」兜底（第二部分，堵另一条路径）。
 *
 * <p>{@code setVisibleMessageFilter} 的调用方全客户端只有
 * {@code LocalPlayer.refreshChatAbilities}，正常单人游戏里只在
 * <b>登录 / 权限变更 / 退出存档</b> 时触发。它内部反过来调
 * {@code refreshTrimmedMessages()} 反序遍历聊天记录 —— 那正是崩溃点。
 *
 * <p>所以这里在它执行前加一道闸：聊天记录堆到一定量（默认 256 条，
 * 原版上限才 100）就先清空，把链表长度压到不会出事。
 * 阈值刻意留高，避免正常权限刷新时误清玩家的少量聊天历史。
 * 详见 {@link MinecraftChatFreezeGuardMixin}。
 */
@Mixin(ChatComponent.class)
public abstract class ChatComponentFreezeGuardMixin {

	/** 清空聊天记录的最小条数阈值（低于它不动，避免误清正常聊天） */
	private static final int DPDEVTOOLS_CLEAR_THRESHOLD = 256;

	@Shadow
	@Final
	private List<GuiMessage> allMessages;

	@Inject(method = "setVisibleMessageFilter", at = @At("HEAD"), require = 0)
	private void dpDevTools$shrinkBeforeFilterRefresh(Predicate<GuiMessage> filter, CallbackInfo ci) {
		if (!DevToolsConfig.INSTANCE.fixChatFreezeOnExit) {
			return;
		}
		try {
			if (this.allMessages != null && this.allMessages.size() > DPDEVTOOLS_CLEAR_THRESHOLD) {
				int n = this.allMessages.size();
				((ChatComponent) (Object) this).clearMessages(false);
				DpDevTools.LOGGER.info(
						"[DataPack DevTools] 刷新聊天过滤器前清空 {} 条聊天记录（防退出卡死）", n);
			}
		} catch (Throwable t) {
			DpDevTools.LOGGER.warn("[DataPack DevTools] 聊天记录清理失败（已忽略）: {}", t.toString());
		}
	}
}