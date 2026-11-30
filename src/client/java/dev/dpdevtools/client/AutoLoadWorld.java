package dev.dpdevtools.client;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.ConfirmExperimentalFeaturesScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.world.level.storage.LevelSummary;

/**
 * 启动后自动加载最近游玩的单人世界（配合外部重启脚本使用）。
 * <p>开启方式：JVM 参数 {@code -Ddpdevtools.autoload=true}（默认关闭，不影响正常进游戏）。
 * <p>状态机：0=等待主菜单 → 1=已发起 openWorld（期间自动确认实验性设置弹窗） → 3=完成/放弃。
 * <p>诊断：加载期间记录每次屏幕变化，方便排查卡住位置。
 */
public final class AutoLoadWorld {
	private static final Logger LOGGER = LoggerFactory.getLogger("dp_devtools");
	private static int state = 0; // 0=idle, 1=loading, 3=done
	private static String lastScreen = "";
	private static long startMs = 0;
	private static Object clickedScreen = null; // 已成功处理过的屏幕实例（避免重复触发回调）
	private static String lastJoinScreen = ""; // confirmWhileJoining 里上一次记录的屏幕类名（诊断日志去重）

	private AutoLoadWorld() {
	}

	public static boolean enabled() {
		return "true".equalsIgnoreCase(System.getProperty("dpdevtools.autoload"));
	}

	/** 由客户端 tick 每帧调用 */
	public static void tick(Minecraft client) {
		if (!enabled() || state == 3) {
			return;
		}
		Minecraft mc = client;
		if (mc == null || !mc.isSameThread()) {
			return;
		}
		// 已进入世界 → 完成
		if (mc.getSingleplayerServer() != null || mc.level != null) {
			if (state > 0) {
				LOGGER.info("[AutoLoad] 世界加载完成");
			}
			state = 3;
			return;
		}
		// 加载中：记录屏幕变化（诊断）并自动确认弹窗
		if (state >= 1) {
			String cur = mc.gui.screen() == null ? "null" : mc.gui.screen().getClass().getSimpleName();
			if (!cur.equals(lastScreen)) {
				LOGGER.info("[AutoLoad] 屏幕变化 -> {}", cur);
				lastScreen = cur;
			}
			// 自动确认各类加载弹窗（实验性设置 / 备份 / 普通确认）
			if (confirmScreen(mc, mc.gui.screen())) {
				return;
			}
			// 超时保护：60 秒没进世界也没弹窗 → 放弃
			if (startMs > 0 && System.currentTimeMillis() - startMs > 60_000) {
				LOGGER.warn("[AutoLoad] 60 秒未完成加载，放弃自动加载（当前屏幕={}）", cur);
				state = 3;
				return;
			}
			// 若回到世界选择界面 → 加载被中止，记录
			if (mc.gui.screen() instanceof SelectWorldScreen) {
				LOGGER.warn("[AutoLoad] 回到了世界选择界面，openWorld 流程被中止");
				state = 3;
				return;
			}
		}
		// 等待主菜单出现后发起加载
		if (state == 0) {
			if (mc.gui.screen() instanceof TitleScreen) {
				state = 1;
				startMs = System.currentTimeMillis();
				lastScreen = "TitleScreen";
				loadLastWorld(mc);
			}
		}
	}

	private static void loadLastWorld(Minecraft mc) {
		try {
			mc.getLevelSource().loadLevelSummaries(mc.getLevelSource().findLevelCandidates())
					.whenComplete((list, err) -> {
						if (err != null) {
							LOGGER.warn("[AutoLoad] 扫描世界列表失败: {}", err.toString());
							state = 3;
							return;
						}
						LevelSummary best = null;
						for (LevelSummary s : list) {
							if (best == null || s.getLastPlayed() > best.getLastPlayed()) {
								best = s;
							}
						}
						if (best == null) {
							LOGGER.warn("[AutoLoad] 未找到任何世界");
							state = 3;
							return;
						}
						final String levelId = best.getLevelId();
						LOGGER.info("[AutoLoad] 自动加载最近世界: {} ({})", best.getLevelName(), levelId);
						mc.execute(() -> {
							mc.createWorldOpenFlows().openWorld(levelId, () -> {
							});
						});
					});
		} catch (Exception e) {
			LOGGER.warn("[AutoLoad] 启动自动加载失败: {}", e.toString());
			state = 3;
		}
	}

	/**
	 * 轮询确认加载过程中的弹窗（实验性设置等），直到进入世界或超时。
	 * 供进程内重进（worldrestart）使用，不依赖 -Ddpdevtools.autoload。
	 * <p>★ 每次屏幕变化都打印类名 + 所有按钮文本（诊断用）：万一某个版本的弹窗改了类名/文案，
	 * 从日志就能一眼看出该匹配什么，不必再靠“按钮点了没用”来反推。
	 */
	public static void confirmWhileJoining(Minecraft mc, long timeoutMs) {
		long end = System.currentTimeMillis() + timeoutMs;
		while (System.currentTimeMillis() < end) {
			try {
				Thread.sleep(300);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return;
			}
			if (mc.getSingleplayerServer() != null || mc.level != null) {
				return;
			}
			mc.execute(() -> {
				Screen s = mc.gui.screen();
				String name = s == null ? "null" : s.getClass().getName();
				if (!name.equals(lastJoinScreen)) {
					lastJoinScreen = name;
					LOGGER.info("[AutoLoad] 加载中屏幕 -> {} | 按钮: {}", name, dumpButtons(s));
				}
				confirmScreen(mc, s);
			});
		}
		LOGGER.warn("[AutoLoad] confirmWhileJoining 超时（{}ms）", timeoutMs);
	}

	/**
	 * 自动确认加载弹窗；返回 true 表示屏幕已处理。
	 * <p>★ 只有**确实点成功了**才记进 {@link #clickedScreen}：早期版本无论成功失败都标记已处理，
	 * 一旦反射失败（模块封装下的 IllegalAccessException）就永远不再重试 → 卡住等人手点。
	 */
	public static boolean confirmScreen(Minecraft mc, Screen s) {
		if (s == null) {
			return false;
		}
		if (clickedScreen == s) {
			return true;
		}
		if (s instanceof ConfirmExperimentalFeaturesScreen) {
			if (confirmExperimentalFeatures(s)) {
				clickedScreen = s;
				LOGGER.info("[AutoLoad] 已自动确认实验性设置弹窗（继续进入世界）");
			}
			return true;
		}
		if (s instanceof ConfirmScreen cs) {
			if (pressButton(cs, 0)) {
				clickedScreen = s;
				LOGGER.info("[AutoLoad] 已自动点击 ConfirmScreen 继续按钮");
			}
			return true;
		}
		// ★ 通用兜底（2026-10-01）：不依赖类名与私有字段，纯按**按钮文本**点。
		//   世界加载警告（“我知道我在做什么！”）与备份确认（“不备份直接加载”）在不同版本里
		//   类名/字段名会变（26.x 实测反射拿 onProceed 会 IllegalAccessException），按文本最耐用。
		if (pressButtonByText(s, "我知道我在做什么", "I know what I'm doing")) {
			clickedScreen = s;
			return true;
		}
		if (pressButtonByText(s, "不备份直接加载", "without backup")) {
			clickedScreen = s;
			return true;
		}
		return false;
	}

	/** 反射调用 ConfirmExperimentalFeaturesScreen.callback.accept(true)：确认实验性功能并继续进入世界 */
	private static boolean confirmExperimentalFeatures(Screen s) {
		try {
			for (Field f : s.getClass().getDeclaredFields()) {
				if (f.getName().equals("callback")) {
					f.setAccessible(true);
					Object cb = f.get(s);
					if (cb != null) {
						Method accept = cb.getClass().getMethod("accept", boolean.class);
						accept.invoke(cb, true);
						return true;
					}
				}
			}
			LOGGER.warn("[AutoLoad] 未找到实验性设置弹窗的 callback 字段（{}），改用按钮文本兜底", s.getClass().getSimpleName());
		} catch (Exception e) {
			LOGGER.warn("[AutoLoad] 确认实验性设置弹窗失败（{}），改用按钮文本兜底: {}", s.getClass().getSimpleName(), e.toString());
		}
		return false;
	}

	/** 空实现 InputWithModifiers：AbstractButton.onPress 只看参数、不做别的，随便给个空输入即可 */
	private static final InputWithModifiers DUMMY_INPUT = new InputWithModifiers() {
		@Override
		public int input() {
			return 0;
		}

		@Override
		public int modifiers() {
			return 0;
		}
	};

	/**
	 * 按**按钮文本**匹配并点击（子串、忽略大小写）。
	 * <p>比“类名 + 反射私有字段”耐用：版本升级改了类名/字段名也不会失效。
	 */
	private static boolean pressButtonByText(Screen screen, String... keywords) {
		if (screen == null) {
			return false;
		}
		for (net.minecraft.client.gui.components.events.GuiEventListener g : screen.children()) {
			if (!(g instanceof AbstractButton b)) {
				continue;
			}
			String txt = b.getMessage().getString();
			String lower = txt.toLowerCase(java.util.Locale.ROOT);
			for (String k : keywords) {
				if (lower.contains(k.toLowerCase(java.util.Locale.ROOT))) {
					LOGGER.info("[AutoLoad] 按文本命中按钮 [{}] → 点击", txt);
					b.onPress(DUMMY_INPUT);
					return true;
				}
			}
		}
		return false;
	}

	/** 列出屏幕上所有按钮文本（诊断用） */
	private static String dumpButtons(Screen screen) {
		if (screen == null) {
			return "-";
		}
		StringBuilder sb = new StringBuilder();
		for (net.minecraft.client.gui.components.events.GuiEventListener g : screen.children()) {
			if (g instanceof AbstractButton b) {
				if (sb.length() > 0) {
					sb.append(" / ");
				}
				sb.append('[').append(b.getMessage().getString()).append(']');
			}
		}
		return sb.length() == 0 ? "(无按钮)" : sb.toString();
	}

	/**
	 * 点击 children() 中第 index 个 AbstractButton。
	 */
	private static boolean pressButton(Screen screen, int index) {
		int seen = 0;
		for (net.minecraft.client.gui.components.events.GuiEventListener g : screen.children()) {
			if (g instanceof AbstractButton b) {
				if (seen == index) {
					b.onPress(DUMMY_INPUT);
					return true;
				}
				seen++;
			}
		}
		LOGGER.warn("[AutoLoad] 找不到第 {} 个按钮（当前按钮数={}）", index, seen);
		return false;
	}
}
