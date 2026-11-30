package dev.dpdevtools.client.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.gui.screens.dialog.DialogScreen;
import net.minecraft.server.dialog.Dialog;

/**
 * 暴露 {@link DialogScreen} 的私有 {@code dialog} 字段，供网桥的 /api/dialog 读出
 * 当前对话框的**完整定义**（标题 / 正文 / 每个按钮的 label + run_command 模板）。
 *
 * <p>为什么要读这个而不是模拟点击：点击依赖窗口尺寸、DPI 缩放、hover 状态，链路长、
 * 失败点分散；而「按钮到底会不会发那条命令」这件事，答案就写在 dialog 的 action 里。
 * 读出来既能验证命令拼得对，也能直接派发（见 /api/action），不依赖任何界面坐标。
 */
@Mixin(DialogScreen.class)
public interface DialogScreenAccessor {

	@Accessor("dialog")
	Dialog dpDevTools$dialog();
}