package dev.dpdevtools.client.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import dev.dpdevtools.DpDevTools;
import dev.dpdevtools.config.DevToolsConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.network.chat.Component;

/**
 * 「退出存档卡死」兜底（第一部分）。
 *
 * <h2>症状</h2>
 * 点「保存并退出」后界面永久未响应，日志停在
 * {@code Exception stopping the server}，栈为：
 * <pre>
 * NullPointerException: Cannot read field "item" because "this.lastReturned" is null
 *   at java.util.LinkedList$ListItr.previous
 *   at com.google.common.collect.Lists$ReverseList$1.next
 *   at ChatComponent.refreshTrimmedMessages
 *   at ChatComponent.setVisibleMessageFilter
 *   at LocalPlayer.refreshChatAbilities
 *   at IntegratedServer.updatePermissionAndChatAbilities
 *   at IntegratedServer.teardownPublishedState
 *   at IntegratedServer.stopServer
 *   at MinecraftServer.runServer
 * </pre>
 *
 * <h2>原因</h2>
 * 服务端收尾时会刷新聊天过滤器，而 {@code refreshTrimmedMessages()} 用
 * {@code Lists.reverse(allMessages)} 反向遍历聊天记录链表；聊天记录被
 * 一堆 mod（本实例里是 chat_heads）改写遍历、且被编辑器按钮刷到几千条时，
 * 反序遍历的链表结点会被改坏 → 抛 NPE → <b>服务端线程直接死掉</b> →
 * 客户端主线程在 {@code disconnectFromWorld} 里死等服务端收尾 → 永久卡死。
 * 此时<b>存档已经保存完毕</b>，只是窗口回不来。
 *
 * <h2>兜底做法</h2>
 * 在客户端开始断连（{@code disconnectFromWorld} 第一行）就清空聊天记录，
 * 使收尾阶段 {@code allMessages} 为空 ⇒ 那段遍历不可能再触发 NPE。
 * 清掉的只是「聊天栏里的历史文字」，不碰存档 / 计分板 / 数据包任何状态。
 *
 * <p>对应配置项 {@code fixChatFreezeOnExit}（默认开）。注入点用
 * {@code require = 0}，即使将来原版改了方法名也只会静默失效，不会崩游戏。
 */
@Mixin(Minecraft.class)
public abstract class MinecraftChatFreezeGuardMixin {

	@Inject(method = "disconnectFromWorld", at = @At("HEAD"), require = 0)
	private void dpDevTools$clearChatBeforeTeardown(Component reason, CallbackInfo ci) {
		if (!DevToolsConfig.INSTANCE.fixChatFreezeOnExit) {
			return;
		}
		try {
			Minecraft mc = Minecraft.getInstance();
			if (mc == null || mc.gui == null || mc.gui.hud == null) {
				return;
			}
			ChatComponent chat = mc.gui.hud.getChat();
			if (chat == null) {
				return;
			}
			chat.clearMessages(false);
		} catch (Throwable t) {
			// 兜底本身绝不能影响正常退出
			DpDevTools.LOGGER.warn("[DataPack DevTools] 退出前清空聊天失败（已忽略）: {}", t.toString());
		}
	}
}