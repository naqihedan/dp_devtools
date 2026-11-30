package dev.dpdevtools.client.screen;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;

import com.mojang.blaze3d.platform.InputConstants;

import dev.dpdevtools.client.send.CommandSender;
import dev.dpdevtools.config.DevToolsConfig;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/**
 * 指令 / 聊天 发送器（按键 K 打开）。
 * - 输入框：以 / 开头 → 执行指令；否则 → 发送聊天消息
 * - ↑/↓：切换历史记录
 * - 快速指令列表：左键点击直接发送，右键点击填入输入框
 * - 支持滚轮滚动快速指令列表
 */
public class CommandSenderScreen extends Screen {
	private static final int PANEL_WIDTH = 420;
	private static final int PANEL_TOP = 44;
	private static final int QUICK_ROW_HEIGHT = 16;
	private static final int QUICK_VISIBLE = 8;

	private HistoryEditBox input;
	private Button stayOpenButton;
	private boolean stayOpen;

	private final Deque<String> history = new ArrayDeque<>();
	private Iterator<String> historyIterator;
	private String draftBeforeHistory = "";

	private final List<String> quickCommands = new ArrayList<>();
	private int quickScroll;

	private String status = "";
	private int statusColor = 0xFF55FF55;
	private long statusUntil;

	private int panelLeft;
	private int panelRight;
	private int panelBottom;
	private int quickTop;
	private int quickBottom;

	public CommandSenderScreen() {
		super(Component.literal("指令 / 聊天发送器"));
	}

	@Override
	protected void init() {
		panelLeft = (width - PANEL_WIDTH) / 2;
		panelRight = panelLeft + PANEL_WIDTH;
		panelBottom = height - 52;

		int inputY = PANEL_TOP + 26;
		input = new HistoryEditBox(font, panelLeft + 10, inputY, PANEL_WIDTH - 20, 20,
				Component.literal("以 / 开头执行指令，否则发送聊天消息"));
		input.setMaxLength(512);
		input.setFocused(true);
		addRenderableWidget(input);
		setInitialFocus(input);

		stayOpen = DevToolsConfig.INSTANCE.stayOpenAfterSend;
		stayOpenButton = Button.builder(
				Component.literal("保持打开: " + (stayOpen ? "开" : "关")),
				btn -> {
					stayOpen = !stayOpen;
					DevToolsConfig.INSTANCE.stayOpenAfterSend = stayOpen;
					DevToolsConfig.INSTANCE.save();
					updateStayOpenLabel();
				})
				.bounds(panelLeft + 10, height - 44, 130, 20)
				.build();
		addRenderableWidget(stayOpenButton);

		addRenderableWidget(Button.builder(Component.literal("关闭 (Esc)"),
				btn -> onClose())
				.bounds(panelRight - 120, height - 44, 110, 20)
				.build());

		quickCommands.clear();
		quickCommands.addAll(DevToolsConfig.INSTANCE.quickCommands);
		quickScroll = 0;

		quickTop = inputY + 28;
		quickBottom = panelBottom - 2;
	}

	private void updateStayOpenLabel() {
		if (stayOpenButton != null) {
			stayOpenButton.setMessage(Component.literal("保持打开: " + (stayOpen ? "开" : "关")));
		}
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float tickDelta) {
		// 全屏半透明背景
		g.fill(0, 0, width, height, 0xC0000000);
		// 面板
		g.fill(panelLeft, PANEL_TOP - 12, panelRight, panelBottom + 6, 0xE6303030);
		g.outline(panelLeft, PANEL_TOP - 12, panelRight, panelBottom + 6, 0xFF444444);

		// 标题
		g.text(font, title, panelLeft + 10, PANEL_TOP - 2, 0xFFFFFFFF);

		// 快速指令区标题
		g.text(font, Component.literal("快速指令（左键发送 · 右键填入输入框）"), panelLeft + 10, quickTop - 14, 0xFFAAAAAA);

		// 快速指令行
		int rowY = quickTop;
		int start = Math.min(quickScroll, Math.max(0, quickCommands.size() - QUICK_VISIBLE));
		for (int i = start; i < quickCommands.size() && i < start + QUICK_VISIBLE; i++) {
			String cmd = quickCommands.get(i);
			boolean hover = mouseX >= panelLeft + 8 && mouseX <= panelRight - 8
					&& mouseY >= rowY && mouseY < rowY + QUICK_ROW_HEIGHT;
			if (hover) {
				g.fill(panelLeft + 6, rowY, panelRight - 6, rowY + QUICK_ROW_HEIGHT, 0x55555555);
			}
			int color = CommandSender.isCommand(cmd) ? 0xFF7EC8FF : 0xFFFFFFFF;
			g.text(font, cmd, panelLeft + 12, rowY + 2, color);
			rowY += QUICK_ROW_HEIGHT;
		}

		// 分隔线
		g.horizontalLine(panelLeft + 6, panelRight - 6, quickBottom + 3, 0xFF333333);

		// 控件（输入框、按钮）
		super.extractRenderState(g, mouseX, mouseY, tickDelta);

		// 状态提示
		if (System.currentTimeMillis() < statusUntil) {
			g.text(font, status, panelLeft + 10, panelBottom + 9, statusColor);
		}
	}

	private void showStatus(String msg, int color) {
		status = msg;
		statusColor = color;
		statusUntil = System.currentTimeMillis() + 3500;
	}

	private void send() {
		String text = input.getValue();
		if (text.isBlank()) {
			return;
		}
		boolean ok = CommandSender.send(text);
		if (!ok) {
			showStatus("未在游戏中，无法发送！", 0xFFFF5555);
			return;
		}
		// 记录历史（去重）
		history.remove(text);
		history.addLast(text);
		while (history.size() > 50) {
			history.removeFirst();
		}
		historyIterator = null;

		String preview = text.length() > 40 ? text.substring(0, 40) + "…" : text;
		showStatus("已发送: " + preview, CommandSender.isCommand(text) ? 0xFF7EC8FF : 0xFF55FF55);

		if (!stayOpen) {
			onClose();
		} else {
			input.setValue("");
			input.setFocused(true);
		}
	}

	private void historyPrev() {
		if (history.isEmpty()) {
			return;
		}
		if (historyIterator == null) {
			draftBeforeHistory = input.getValue();
			List<String> reversed = new ArrayList<>(history);
			Collections.reverse(reversed);
			historyIterator = reversed.iterator();
		}
		if (historyIterator.hasNext()) {
			input.setValue(historyIterator.next());
		}
	}

	private void historyNext() {
		if (historyIterator == null) {
			return;
		}
		if (historyIterator.hasNext()) {
			input.setValue(historyIterator.next());
		} else {
			input.setValue(draftBeforeHistory);
			historyIterator = null;
		}
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (event.isConfirmation()) {
			send();
			return true;
		}
		if (event.isUp()) {
			historyPrev();
			return true;
		}
		if (event.isDown()) {
			historyNext();
			return true;
		}
		return super.keyPressed(event);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
		if (mouseX >= panelLeft && mouseX <= panelRight && mouseY >= quickTop && mouseY <= quickBottom) {
			int maxScroll = Math.max(0, quickCommands.size() - QUICK_VISIBLE);
			quickScroll = (int) Math.max(0, Math.min(maxScroll, quickScroll - vertical));
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		double mx = event.x();
		double my = event.y();
		// 快速指令行点击
		if (mx >= panelLeft && mx <= panelRight && my >= quickTop && my <= quickBottom) {
			int row = quickScroll + (int) ((my - quickTop) / QUICK_ROW_HEIGHT);
			if (row >= 0 && row < quickCommands.size()) {
				String cmd = quickCommands.get(row);
				if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
					input.setValue(cmd);
					input.setFocused(true);
					send();
					return true;
				} else if (event.button() == InputConstants.MOUSE_BUTTON_RIGHT) {
					input.setValue(cmd);
					input.setFocused(true);
					showStatus("已填入输入框，按 Enter 发送", 0xFFFFFF55);
					return true;
				}
			}
		}
		return super.mouseClicked(event, doubleClick);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
