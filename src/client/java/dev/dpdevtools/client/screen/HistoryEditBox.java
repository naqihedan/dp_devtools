package dev.dpdevtools.client.screen;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;

/**
 * 支持历史记录的输入框。
 * 将 ↑/↓ 按键让给外层 Screen（用于切换历史记录），其余按键照常处理。
 */
public class HistoryEditBox extends EditBox {
	public HistoryEditBox(Font font, int x, int y, int width, int height, Component message) {
		super(font, x, y, width, height, message);
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (event.isUp() || event.isDown()) {
			return false; // 交给 Screen 处理历史记录
		}
		return super.keyPressed(event);
	}
}
