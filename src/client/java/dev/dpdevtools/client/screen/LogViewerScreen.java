package dev.dpdevtools.client.screen;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.mojang.blaze3d.platform.InputConstants;

import dev.dpdevtools.DpDevTools;
import dev.dpdevtools.client.log.LogReader;
import dev.dpdevtools.config.DevToolsConfig;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/**
 * 游戏日志查看器（按键 L 打开）。
 * - 读取游戏目录下 logs/latest.log 的尾部
 * - 过滤：全部 / 错误+警告 / 仅错误；支持关键词搜索
 * - 错误红色、警告黄色、信息灰色着色
 * - 自动刷新（间隔可在配置中调整），F5 或点击按钮手动刷新
 * - <b>可选中复制</b>：鼠标拖选（字符级）、双击选整行、Shift+点击连续选择、
 *   Ctrl+A 全选、Ctrl+C 复制到剪贴板
 * - <b>滚动条可拖动</b>：右侧垂直滚动条、底部水平滚动条均可按住拖动；
 *   滚轮垂直滚动，Shift+滚轮横向滚动
 */
public class LogViewerScreen extends Screen {
	private enum FilterMode {
		ALL("过滤: 全部"),
		ERROR_WARN("过滤: 错误+警告"),
		ERROR("过滤: 仅错误");

		final String label;

		FilterMode(String label) {
			this.label = label;
		}

		FilterMode next() {
			return switch (this) {
				case ALL -> ERROR_WARN;
				case ERROR_WARN -> ERROR;
				case ERROR -> ALL;
			};
		}
	}

	private record LogLine(String text, LogReader.Level level) {
	}

	private static final int LINE_HEIGHT = 10;
	private static final int MARGIN = 30;
	/** 文本相对面板左边距 */
	private static final int TEXT_PAD_X = 2;
	/** 滚动条厚度 */
	private static final int SB_W = 10;
	/** 滚动条滑块最小长度 */
	private static final int SB_MIN = 16;
	/** 选择高亮颜色（半透明蓝） */
	private static final int SELECTION_COLOR = 0x8C4A90D9;
	private static final int HINT_MILLIS = 4000;

	private final LogReader reader;
	private final List<LogLine> filtered = new ArrayList<>();

	/** mod 版本号（右下角显示），启动时读取一次 */
	private final String modVersion = resolveModVersion();

	private FilterMode filterMode = FilterMode.ALL;
	private EditBox searchBox;
	private Button filterButton;
	private Button autoRefreshButton;
	private Button refreshButton;
	private Button copyButton;
	private Button selectAllButton;
	private Button copyAllButton;
	private boolean autoRefresh = true;

	private int scrollOffset;
	private int hScroll;
	private long lastRefreshTime;
	private String refreshStatus = "尚未刷新";

	private String hintStatus = "";
	private long hintTime;

	// ── 选择状态（行索引 + 行内字符索引） ──
	private int selLine1 = -1;
	private int selChar1;
	private int selLine2 = -1;
	private int selChar2;
	private int anchorLine = -1;
	private int anchorChar;
	private boolean hasSelection;

	// ── 拖动状态 ──
	private boolean draggingSelection;
	private boolean draggingVScroll;
	private boolean draggingHScroll;
	private int dragGrabY;
	private int dragGrabX;

	/** 当前帧缓存的可见行最大像素宽度（-1 = 需重算） */
	private int frameMaxLineWidth = -1;

	private int panelLeft;
	private int panelRight;
	private int viewTop;
	private int viewBottom;

	public LogViewerScreen() {
		super(Component.literal("游戏日志查看器"));
		Path gameDir = FabricLoader.getInstance().getGameDir();
		Path logFile = gameDir.resolve(DevToolsConfig.INSTANCE.logFile);
		reader = new LogReader(logFile, DevToolsConfig.INSTANCE.logMaxLines);
	}

	@Override
	protected void init() {
		panelLeft = MARGIN;
		panelRight = width - MARGIN;
		viewTop = 112;
		viewBottom = height - 62;
		frameMaxLineWidth = -1;

		int row1 = 40;
		int row2 = 84;

		filterButton = Button.builder(Component.literal(filterMode.label),
				btn -> {
					filterMode = filterMode.next();
					btn.setMessage(Component.literal(filterMode.label));
					applyFilter();
				})
				.bounds(panelLeft, row1, 140, 20)
				.build();
		addRenderableWidget(filterButton);

		searchBox = new EditBox(font, panelLeft + 150, row1, 240, 20,
				Component.literal("搜索关键词…"));
		searchBox.setMaxLength(64);
		searchBox.setResponder(s -> applyFilter());
		addRenderableWidget(searchBox);

		autoRefreshButton = Button.builder(Component.literal("自动刷新: 开"),
				btn -> {
					autoRefresh = !autoRefresh;
					btn.setMessage(Component.literal("自动刷新: " + (autoRefresh ? "开" : "关")));
					if (autoRefresh) {
						refresh();
					}
				})
				.bounds(panelRight - 250, row1, 120, 20)
				.build();
		addRenderableWidget(autoRefreshButton);

		refreshButton = Button.builder(Component.literal("刷新 (F5)"),
				btn -> refresh())
				.bounds(panelRight - 120, row1, 120, 20)
				.build();
		addRenderableWidget(refreshButton);

		copyButton = Button.builder(Component.literal("复制 (Ctrl+C)"),
				btn -> copySelectionOrAll())
				.bounds(panelLeft, row2, 150, 20)
				.build();
		addRenderableWidget(copyButton);

		selectAllButton = Button.builder(Component.literal("全选 (Ctrl+A)"),
				btn -> selectAll())
				.bounds(panelLeft + 156, row2, 130, 20)
				.build();
		addRenderableWidget(selectAllButton);

		copyAllButton = Button.builder(Component.literal("复制全部"),
				btn -> copyAll())
				.bounds(panelLeft + 292, row2, 110, 20)
				.build();
		addRenderableWidget(copyAllButton);

		refresh();
	}

	@Override
	public void tick() {
		if (autoRefresh && DevToolsConfig.INSTANCE.autoRefreshSeconds > 0
				&& System.currentTimeMillis() - lastRefreshTime >= DevToolsConfig.INSTANCE.autoRefreshSeconds * 1000L) {
			refresh();
		}
	}

	private void refresh() {
		boolean wasAtBottom = isAtBottom();
		reader.refresh();
		applyFilter();
		if (wasAtBottom) {
			scrollToBottom();
		}
		lastRefreshTime = System.currentTimeMillis();
		refreshStatus = "已刷新 " + java.time.LocalTime.now().withNano(0);
	}

	private void applyFilter() {
		filtered.clear();
		String search = searchBox == null ? "" : searchBox.getValue().toLowerCase();
		for (String line : reader.getLines()) {
			LogReader.Level level = LogReader.levelOf(line);
			if (filterMode == FilterMode.ERROR && level != LogReader.Level.ERROR) {
				continue;
			}
			if (filterMode == FilterMode.ERROR_WARN
					&& level != LogReader.Level.ERROR && level != LogReader.Level.WARN) {
				continue;
			}
			if (!search.isEmpty() && !line.toLowerCase().contains(search)) {
				continue;
			}
			filtered.add(new LogLine(line, level));
		}
		scrollOffset = Math.max(0, Math.min(scrollOffset, Math.max(0, filtered.size() - visibleLines())));
		frameMaxLineWidth = -1;
		hScroll = Math.max(0, Math.min(hScroll, maxHScroll()));
		clampSelection();
	}

	private void clampSelection() {
		if (!hasSelection) {
			return;
		}
		if (filtered.isEmpty() || selLine1 >= filtered.size() || selLine1 < 0) {
			clearSelection();
			return;
		}
		selLine2 = Math.min(selLine2, filtered.size() - 1);
		selChar1 = Math.min(selChar1, filtered.get(selLine1).text().length());
		selChar2 = Math.min(selChar2, filtered.get(selLine2).text().length());
		normalizeSelection();
		if (anchorLine >= filtered.size()) {
			anchorLine = filtered.size() - 1;
		}
	}

	private int visibleLines() {
		return Math.max(1, (viewBottom - viewTop) / LINE_HEIGHT);
	}

	private boolean isAtBottom() {
		return scrollOffset >= filtered.size() - visibleLines();
	}

	private void scrollToBottom() {
		scrollOffset = Math.max(0, filtered.size() - visibleLines());
	}

	private void scrollBy(int delta) {
		int max = Math.max(0, filtered.size() - visibleLines());
		int next = Math.max(0, Math.min(max, scrollOffset + delta));
		if (next != scrollOffset) {
			scrollOffset = next;
			frameMaxLineWidth = -1;
		}
	}

	private int colorFor(LogReader.Level level) {
		return switch (level) {
			case ERROR -> 0xFFFF5555;
			case WARN -> 0xFFFFFF55;
			case INFO -> 0xFF9A9A9A;
			case OTHER -> 0xFFCCCCCC;
		};
	}

	// ─────────────────────────── 横向滚动几何 ───────────────────────────

	/** 文本可视区宽度（扣除右侧垂直滚动条） */
	private int hViewWidth() {
		return Math.max(1, (panelRight - SB_W - 2) - (panelLeft + TEXT_PAD_X));
	}

	private int computeMaxLineWidth() {
		int max = 0;
		int start = Math.max(0, scrollOffset);
		int end = Math.min(filtered.size(), start + visibleLines());
		for (int i = start; i < end; i++) {
			max = Math.max(max, font.width(filtered.get(i).text()));
		}
		return max;
	}

	private int maxHScroll() {
		if (frameMaxLineWidth < 0) {
			frameMaxLineWidth = computeMaxLineWidth();
		}
		return Math.max(0, frameMaxLineWidth + TEXT_PAD_X * 2 - hViewWidth());
	}

	private int clampHScroll(int value) {
		return Math.max(0, Math.min(maxHScroll(), value));
	}

	// ─────────────────────────── 垂直滚动条几何 ───────────────────────────

	private int vsbX() {
		return panelRight - SB_W - 1;
	}

	private int trackTop() {
		return viewTop + 1;
	}

	private int trackBottom() {
		return viewBottom - 1;
	}

	private int thumbH() {
		int total = filtered.size();
		int vis = visibleLines();
		int trackH = trackBottom() - trackTop();
		if (total <= vis) {
			return trackH;
		}
		return Math.max(SB_MIN, (int) ((double) vis / total * trackH));
	}

	private int thumbY() {
		int total = filtered.size();
		int vis = visibleLines();
		if (total <= vis) {
			return trackTop();
		}
		int trackH = trackBottom() - trackTop();
		int h = thumbH();
		int maxScroll = Math.max(1, total - vis);
		int sc = Math.max(0, Math.min(scrollOffset, maxScroll));
		return trackTop() + (int) ((double) sc / maxScroll * (trackH - h));
	}

	private boolean isOverVScrollbar(double mx, double my) {
		if (filtered.size() <= visibleLines()) {
			return false;
		}
		// ★ 命中区比可见条宽 6px（只朝左扩，不越出面板），避免细条难以点中
		return mx >= vsbX() - 6 && mx <= vsbX() + SB_W && my >= trackTop() && my <= trackBottom();
	}

	private void dragVScrollTo(double my) {
		int total = filtered.size();
		int vis = visibleLines();
		if (total <= vis) {
			return;
		}
		int trackH = trackBottom() - trackTop();
		int h = thumbH();
		int ty = (int) my - dragGrabY;
		ty = Math.max(trackTop(), Math.min(trackBottom() - h, ty));
		int maxScroll = Math.max(1, total - vis);
		scrollOffset = (int) Math.round((double) (ty - trackTop()) / Math.max(1, trackH - h) * maxScroll);
		scrollOffset = Math.max(0, Math.min(maxScroll, scrollOffset));
		frameMaxLineWidth = -1;
	}

	// ─────────────────────────── 水平滚动条几何 ───────────────────────────

	private int hsbY() {
		return viewBottom - SB_W - 1;
	}

	private int hTrackLeft() {
		return panelLeft + 1;
	}

	private int hTrackRight() {
		return panelRight - SB_W - 2;
	}

	private int hThumbW() {
		int trackW = hTrackRight() - hTrackLeft();
		int contentW = (frameMaxLineWidth < 0 ? computeMaxLineWidth() : frameMaxLineWidth) + TEXT_PAD_X * 2;
		if (contentW <= hViewWidth()) {
			return trackW;
		}
		return Math.max(SB_MIN, (int) ((double) hViewWidth() / contentW * trackW));
	}

	private int hThumbX() {
		int trackW = hTrackRight() - hTrackLeft();
		int w = hThumbW();
		int maxH = maxHScroll();
		if (maxH <= 0) {
			return hTrackLeft();
		}
		int sc = Math.max(0, Math.min(hScroll, maxH));
		return hTrackLeft() + (int) ((double) sc / maxH * (trackW - w));
	}

	private boolean isOverHScrollbar(double mx, double my) {
		if (maxHScroll() <= 0) {
			return false;
		}
		// ★ 命中区比可见条高 6px（只朝上扩），避免细条难以点中
		return my >= hsbY() - 6 && my <= hsbY() + SB_W && mx >= hTrackLeft() && mx <= hTrackRight();
	}

	private void dragHScrollTo(double mx) {
		int maxH = maxHScroll();
		if (maxH <= 0) {
			return;
		}
		int trackW = hTrackRight() - hTrackLeft();
		int w = hThumbW();
		int tx = (int) mx - dragGrabX;
		tx = Math.max(hTrackLeft(), Math.min(hTrackRight() - w, tx));
		hScroll = (int) Math.round((double) (tx - hTrackLeft()) / Math.max(1, trackW - w) * maxH);
		hScroll = Math.max(0, Math.min(maxH, hScroll));
	}

	// ─────────────────────────── 选择操作 ───────────────────────────

	private void clearSelection() {
		hasSelection = false;
		selLine1 = selLine2 = -1;
		selChar1 = selChar2 = 0;
		anchorLine = -1;
		anchorChar = 0;
	}

	private void setSelection(int l1, int c1, int l2, int c2) {
		selLine1 = l1;
		selChar1 = c1;
		selLine2 = l2;
		selChar2 = c2;
		normalizeSelection();
	}

	private void normalizeSelection() {
		if (selLine1 < 0 || selLine2 < 0 || filtered.isEmpty()) {
			hasSelection = false;
			return;
		}
		if (selLine2 < selLine1 || (selLine2 == selLine1 && selChar2 < selChar1)) {
			int tl = selLine1;
			int tc = selChar1;
			selLine1 = selLine2;
			selChar1 = selChar2;
			selLine2 = tl;
			selChar2 = tc;
		}
		hasSelection = !(selLine1 == selLine2 && selChar1 == selChar2);
	}

	private void selectAll() {
		if (filtered.isEmpty()) {
			setHint("没有可复制的内容");
			return;
		}
		int last = filtered.size() - 1;
		setSelection(0, 0, last, filtered.get(last).text().length());
		anchorLine = 0;
		anchorChar = 0;
		setHint("已全选 " + filtered.size() + " 行");
	}

	private int countSelectedLines() {
		if (!hasSelection) {
			return 0;
		}
		int from = Math.max(0, selLine1);
		int to = Math.min(filtered.size() - 1, selLine2);
		return Math.max(0, to - from + 1);
	}

	private String selectedText() {
		if (!hasSelection) {
			return "";
		}
		StringBuilder sb = new StringBuilder();
		int from = Math.max(0, selLine1);
		int to = Math.min(filtered.size() - 1, selLine2);
		for (int i = from; i <= to; i++) {
			String text = filtered.get(i).text();
			int cs = (i == selLine1) ? Math.min(selChar1, text.length()) : 0;
			int ce = (i == selLine2) ? Math.min(selChar2, text.length()) : text.length();
			if (ce < cs) {
				ce = cs;
			}
			sb.append(text, cs, ce).append('\n');
		}
		return sb.toString();
	}

	private void copySelectionOrAll() {
		if (!hasSelection) {
			copyAll();
			return;
		}
		String text = selectedText();
		if (text.isEmpty()) {
			setHint("选中内容为空，未复制");
			return;
		}
		Minecraft.getInstance().keyboardHandler.setClipboard(text);
		setHint("已复制 " + countSelectedLines() + " 行到剪贴板");
	}

	private void copyAll() {
		if (filtered.isEmpty()) {
			setHint("没有可复制的内容");
			return;
		}
		StringBuilder sb = new StringBuilder();
		for (LogLine line : filtered) {
			sb.append(line.text()).append('\n');
		}
		Minecraft.getInstance().keyboardHandler.setClipboard(sb.toString());
		setHint("已复制全部 " + filtered.size() + " 行到剪贴板");
	}

	private void setHint(String text) {
		hintStatus = text;
		hintTime = System.currentTimeMillis();
	}

	private void blurSearch() {
		if (searchBox != null && searchBox.isFocused()) {
			searchBox.setFocused(false);
		}
	}

	// ─────────────────────────── 坐标 ⇄ 选择位置 ───────────────────────────

	private int lineAt(double my) {
		if (filtered.isEmpty()) {
			return -1;
		}
		int idx = scrollOffset + (int) Math.floor((my - viewTop) / LINE_HEIGHT);
		return Math.max(0, Math.min(filtered.size() - 1, idx));
	}

	private int charAt(int lineIdx, double mx) {
		if (lineIdx < 0 || lineIdx >= filtered.size()) {
			return 0;
		}
		String text = filtered.get(lineIdx).text();
		int px = (int) (mx - (panelLeft + TEXT_PAD_X) + hScroll);
		if (px <= 0) {
			return 0;
		}
		int lo = 0;
		int hi = text.length();
		while (lo < hi) {
			int mid = (lo + hi + 1) >>> 1;
			if (font.width(text.substring(0, mid)) <= px) {
				lo = mid;
			} else {
				hi = mid - 1;
			}
		}
		return lo;
	}

	// ─────────────────────────── 渲染 ───────────────────────────

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float tickDelta) {
		frameMaxLineWidth = computeMaxLineWidth();

		// 全屏背景
		g.fill(0, 0, width, height, 0xC0000000);
		// 标题
		g.text(font, title, panelLeft, 20, 0xFFFFFFFF);

		// 日志面板
		g.fill(panelLeft - 4, viewTop - 4, panelRight + 4, viewBottom + 4, 0xE6202020);
		g.outline(panelLeft - 4, viewTop - 4, panelRight + 4, viewBottom + 4, 0xFF3A3A3A);

		int visible = visibleLines();
		int start = Math.max(0, Math.min(scrollOffset, Math.max(0, filtered.size() - visible)));
		int textX = panelLeft + TEXT_PAD_X - hScroll;

		// 日志行（裁剪在面板内）
		g.enableScissor(panelLeft, viewTop, panelRight, viewBottom);
		int y = viewTop + 1;
		for (int i = start; i < filtered.size() && i < start + visible; i++) {
			LogLine ll = filtered.get(i);
			String text = ll.text();

			if (hasSelection && i >= selLine1 && i <= selLine2) {
				int cs = (i == selLine1) ? Math.min(selChar1, text.length()) : 0;
				int ce = (i == selLine2) ? Math.min(selChar2, text.length()) : text.length();
				if (ce > cs) {
					int x1 = textX + font.width(text.substring(0, cs));
					int x2 = textX + font.width(text.substring(0, ce));
					int cx1 = Math.max(panelLeft, x1);
					int cx2 = Math.min(panelRight, x2);
					if (cx2 > cx1) {
						g.fill(cx1, y - 1, cx2, y + LINE_HEIGHT - 1, SELECTION_COLOR);
					}
				}
			}

			g.text(font, text, textX, y, colorFor(ll.level()));
			y += LINE_HEIGHT;
		}
		g.disableScissor();

		// 滚动条
		drawScrollbars(g, mouseX, mouseY);

		// 控件（按钮、搜索框）
		super.extractRenderState(g, mouseX, mouseY, tickDelta);

		// 底部信息
		String fileText = reader.isFileMissing()
				? "日志文件不存在: " + reader.getFilePath()
				: "日志: " + reader.getFilePath();
		g.text(font, fileText, panelLeft, viewBottom + 8, 0xFF888888);

		String selInfo = hasSelection ? " · 已选 " + countSelectedLines() + " 行" : "";
		String sizeInfo = reader.isFileMissing() ? "" : " / 文件 " + (reader.getFileLength() / 1024) + " KB";
		g.text(font, "共 " + filtered.size() + " 行" + sizeInfo + " · " + refreshStatus + selInfo,
				panelLeft, viewBottom + 20, 0xFF666666);

		boolean hintFresh = !hintStatus.isEmpty() && System.currentTimeMillis() - hintTime < HINT_MILLIS;
		String tip = hintFresh ? hintStatus
				: "拖选复制 · 双击选整行 · Shift+点击 连续选择 · Ctrl+A 全选 · Ctrl+C 复制 · 拖动滚动条 / Shift+滚轮 横向滚动";
		g.text(font, tip, panelLeft, viewBottom + 32, hintFresh ? 0xFF7CFC7C : 0xFF555555);

		// 右下角：mod 名称 + 版本号
		String versionText = "DataPack DevTools v" + modVersion;
		g.text(font, versionText, panelRight - font.width(versionText), viewBottom + 32, 0xFF5A6A7A);
	}

	/** 读取 mod 自身版本号（fabric.mod.json 中展开） */
	private static String resolveModVersion() {
		try {
			return FabricLoader.getInstance().getModContainer(DpDevTools.MOD_ID)
					.map(c -> c.getMetadata().getVersion().getFriendlyString())
					.orElse("unknown");
		} catch (Exception e) {
			return "unknown";
		}
	}

	private void drawScrollbars(GuiGraphicsExtractor g, int mouseX, int mouseY) {
		int total = filtered.size();
		int vis = visibleLines();

		// 垂直滚动条
		if (total > vis) {
			int tx = vsbX();
			int tTop = trackTop();
			int tBot = trackBottom();
			g.fill(tx, tTop, tx + SB_W, tBot, 0x40000000);
			int h = thumbH();
			int ty = thumbY();
			boolean hover = mouseX >= tx && mouseX <= tx + SB_W && mouseY >= ty && mouseY <= ty + h;
			int color = (draggingVScroll || hover) ? 0xFFE0E0E0 : 0xAAFFFFFF;
			g.fill(tx, ty, tx + SB_W, ty + h, color);
		}

		// 水平滚动条
		if (maxHScroll() > 0) {
			int ty = hsbY();
			int lx = hTrackLeft();
			int rx = hTrackRight();
			g.fill(lx, ty, rx, ty + SB_W, 0x40000000);
			int w = hThumbW();
			int tx = hThumbX();
			boolean hover = mouseY >= ty && mouseY <= ty + SB_W && mouseX >= tx && mouseX <= tx + w;
			int color = (draggingHScroll || hover) ? 0xFFE0E0E0 : 0xAAFFFFFF;
			g.fill(tx, ty, tx + w, ty + SB_W, color);
		}
	}

	// ─────────────────────────── 输入 ───────────────────────────

	@Override
	public boolean keyPressed(KeyEvent event) {
		boolean ctrl = Minecraft.getInstance().hasControlDown();
		boolean typing = searchBox != null && searchBox.isFocused();

		if (event.key() == InputConstants.KEY_F5) {
			refresh();
			return true;
		}

		if (!typing) {
			if (ctrl && event.key() == InputConstants.KEY_A) {
				selectAll();
				return true;
			}
			if (ctrl && event.key() == InputConstants.KEY_C) {
				copySelectionOrAll();
				return true;
			}
			switch (event.key()) {
				case InputConstants.KEY_HOME -> {
					scrollOffset = 0;
					frameMaxLineWidth = -1;
					return true;
				}
				case InputConstants.KEY_END -> {
					scrollToBottom();
					frameMaxLineWidth = -1;
					return true;
				}
				case InputConstants.KEY_PAGEUP -> {
					scrollBy(-visibleLines());
					return true;
				}
				case InputConstants.KEY_PAGEDOWN -> {
					scrollBy(visibleLines());
					return true;
				}
				case InputConstants.KEY_UP -> {
					scrollBy(-1);
					return true;
				}
				case InputConstants.KEY_DOWN -> {
					scrollBy(1);
					return true;
				}
				case InputConstants.KEY_LEFT -> {
					hScroll = clampHScroll(hScroll - 8);
					return true;
				}
				case InputConstants.KEY_RIGHT -> {
					hScroll = clampHScroll(hScroll + 8);
					return true;
				}
				default -> {
				}
			}
		}
		return super.keyPressed(event);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
		if (mouseX >= panelLeft && mouseX <= panelRight && mouseY >= viewTop && mouseY <= viewBottom) {
			if (Minecraft.getInstance().hasShiftDown()) {
				hScroll = clampHScroll(hScroll - (int) Math.signum(vertical) * 12);
				return true;
			}
			int maxScroll = Math.max(0, filtered.size() - visibleLines());
			scrollOffset = (int) Math.max(0, Math.min(maxScroll, scrollOffset - vertical));
			frameMaxLineWidth = -1;
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
	}

	/** 诊断开关（排查拖拽不生效用）：为 true 时把鼠标事件写进日志。 */
	private static final boolean DEBUG_MOUSE = false;

	private static void dbg(String msg) {
		if (DEBUG_MOUSE) {
			DpDevTools.LOGGER.info("[LogViewer] {}", msg);
		}
	}

	/**
	 * 鼠标左键的 {@link MouseButtonEvent#button()} 值。
	 *
	 * <p>★ 26.3 实测为 **1**（不是 GLFW 的 0）。证据：诊断日志里所有左键事件都是
	 * {@code button=1}（1065 条，无一例外），而 {@code == 0} 的判断从未命中
	 * ⇒ 拖选/滚动条拖动全部失效。改用它可兼容两种编号。
	 */
	private static final int BUTTON_LEFT = 1;

	private static boolean isLeftButton(MouseButtonEvent event) {
		return event.button() == BUTTON_LEFT || event.button() == 0;
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		double mx = event.x();
		double my = event.y();
		dbg("click x=" + mx + " y=" + my + " button=" + event.button() + " dbl=" + doubleClick
				+ " panel=[" + panelLeft + "," + panelRight + "]x[" + viewTop + "," + viewBottom + "]"
				+ " filtered=" + filtered.size() + " focused=" + (getFocused() != null) + " dragging=" + isDragging());

		if (isLeftButton(event)) {
			// 1) 滚动条拖动（优先，不触发文本选择）
			if (isOverVScrollbar(mx, my)) {
				blurSearch();
				int ty = thumbY();
				int h = thumbH();
				dragGrabY = (my >= ty && my <= ty + h) ? (int) my - ty : h / 2;
				draggingVScroll = true;
				dragVScrollTo(my);
				return true;
			}
			if (isOverHScrollbar(mx, my)) {
				blurSearch();
				int tx = hThumbX();
				int w = hThumbW();
				dragGrabX = (mx >= tx && mx <= tx + w) ? (int) mx - tx : w / 2;
				draggingHScroll = true;
				dragHScrollTo(mx);
				return true;
			}
		}

		boolean handled = super.mouseClicked(event, doubleClick);
		dbg("  super.mouseClicked -> " + handled + " | after: focused=" + (getFocused() != null) + " dragging=" + isDragging());

		// 3) 面板内：开始文本选择（顺便让搜索框失焦，否则 Ctrl+C 会被它吃掉）
		if (isLeftButton(event) && !filtered.isEmpty()
				&& mx >= panelLeft && mx <= panelRight && my >= viewTop && my <= viewBottom) {
			blurSearch();
			int li = lineAt(my);
			if (li < 0) {
				return false;
			}
			if (doubleClick) {
				String text = filtered.get(li).text();
				setSelection(li, 0, li, text.length());
				anchorLine = li;
				anchorChar = 0;
				draggingSelection = false;
			} else {
				int ci = charAt(li, mx);
				if (Minecraft.getInstance().hasShiftDown() && anchorLine >= 0) {
					setSelection(anchorLine, anchorChar, li, ci);
				} else {
					anchorLine = li;
					anchorChar = ci;
					setSelection(li, ci, li, ci);
				}
				draggingSelection = true;
				// ★ 26.3：MouseHandler 的拖拽派发依赖容器状态，同时置位父类 dragging 更稳
				setDragging(true);
			}
			dbg("  -> 文本选择 li=" + li + " char=" + charAt(li, mx) + " draggingSelection=" + draggingSelection);
			return true;
		}

		dbg("  -> 未处理，返回 false");
		return false;
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
		dbg("drag x=" + event.x() + " y=" + event.y() + " dx=" + dragX + " dy=" + dragY
				+ " button=" + event.button() + " sel=" + draggingSelection + " vs=" + draggingVScroll
				+ " hs=" + draggingHScroll);
		if (draggingVScroll) {
			dragVScrollTo(event.y());
			return true;
		}
		if (draggingHScroll) {
			dragHScrollTo(event.x());
			return true;
		}
		if (draggingSelection) {
			if (filtered.isEmpty()) {
				draggingSelection = false;
			} else {
				double my = event.y();
				int li = lineAt(my);
				int ci = charAt(li, event.x());
				setSelection(anchorLine, anchorChar, li, ci);
				// 拖到面板外自动滚动
				if (my < viewTop) {
					scrollBy(-1);
				} else if (my > viewBottom) {
					scrollBy(1);
				}
				return true;
			}
		}
		return super.mouseDragged(event, dragX, dragY);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		dbg("release button=" + event.button() + " sel=" + draggingSelection + " vs=" + draggingVScroll + " hs=" + draggingHScroll);
		draggingSelection = false;
		draggingVScroll = false;
		draggingHScroll = false;
		setDragging(false);
		return super.mouseReleased(event);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
