package dev.dpdevtools.client.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;

/**
 * 暴露 {@link MouseHandler} 的私有鼠标事件处理，供网桥的 /api/click 复现实机点击。
 *
 * <p>为什么必须走私有方法：原版的鼠标事件入口 {@code onMove}/{@code onButton} 都是私有的，
 * 而 {@code Screen} 的控件只有在 hover 状态正确时才会响应点击（{@code mouseClicked} 前先判
 * {@code isMouseOver}）。用 GLFW 的 {@code glfwSetCursorPos} 只能移动光标，不会触发原版
 * 的坐标更新与 hover 计算，点了也没反应。走这两个方法 = 与真实手点完全同一条路径。
 */
@Mixin(MouseHandler.class)
public interface MouseHandlerAccessor {

	/** 等价于 GLFW 的 cursor-pos 回调（坐标是 GUI 归一化坐标，不是窗口像素）。 */
	@Invoker("onMove")
	void dpDevTools$onMove(long window, double guiX, double guiY);

	/** 等价于 GLFW 的 mouse-button 回调（action = GLFW_PRESS / GLFW_RELEASE）。 */
	@Invoker("onButton")
	void dpDevTools$onButton(long window, MouseButtonInfo button, int action);

		/** 等价于 GLFW 的 scroll 回调（自绘滚动列表测试用）。 */
		@Invoker("onScroll")
		void dpDevTools$onScroll(long window, double xOffset, double yOffset);
}