package dev.dpdevtools.client;

import java.io.File;
import java.lang.reflect.Field;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.google.gson.JsonObject;

import dev.dpdevtools.bridge.BridgeServer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelStorageSource;

/**
 * 网桥的客户端侧动作实现（世界重启 / 截图）。
 * <p>注册自 {@link DpDevToolsClient}，仅客户端环境可用；服务端/无头环境下 clientActions 为 null。
 */
public final class ClientBridgeActions implements BridgeServer.ClientActions {

	public static void register() {
		BridgeServer.setClientActions(new ClientBridgeActions());
	}

	@Override
	public JsonObject restartWorld() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.isSameThread()) {
			return doRestart(mc);
		}
		CompletableFuture<JsonObject> fut = new CompletableFuture<>();
		mc.execute(() -> fut.complete(doRestart(mc)));
		try {
			return fut.get(5, TimeUnit.SECONDS);
		} catch (Exception e) {
			return error("等待主线程超时: " + e);
		}
	}

	private JsonObject doRestart(Minecraft mc) {
		IntegratedServer srv = mc.getSingleplayerServer();
		if (srv == null) {
			return error("当前不在单人世界（无集成服务器），无法世界重启");
		}
		String levelId = getLevelId(srv);
		if (levelId == null) {
			return error("无法读取世界 ID（" + srv.getWorldData().getLevelName() + "）");
		}
		// 保存世界
		try {
			srv.saveEverything(false, false, false);
		} catch (Exception e) {
			// 保存失败不阻塞退出
		}
		// 退出到标题画面（停止集成服务器）
		mc.disconnectFromWorld(Component.literal("DataPack DevTools: 世界重启中…"));
		// 稍等服务器完全停止后，重进同一世界；期间自动确认加载弹窗（实验性设置等）
		Thread t = new Thread(() -> {
			try {
				Thread.sleep(1500);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			mc.execute(() -> mc.createWorldOpenFlows().openWorld(levelId, () -> {
			}));
			AutoLoadWorld.confirmWhileJoining(mc, 120_000);
		}, "dp-devtools-restart");
		t.setDaemon(true);
		t.start();
		JsonObject res = new JsonObject();
		res.addProperty("ok", true);
		res.addProperty("status", "restarting");
		res.addProperty("level_id", levelId);
		return res;
	}

	/** 读取集成服务器的世界 ID（storageSource 为 protected 字段，用反射取 LevelStorageAccess.getLevelId） */
	private static String getLevelId(IntegratedServer srv) {
		try {
			Field f = MinecraftServer.class.getDeclaredField("storageSource");
			f.setAccessible(true);
			LevelStorageSource.LevelStorageAccess acc =
					(LevelStorageSource.LevelStorageAccess) f.get(srv);
			return acc.getLevelId();
		} catch (Exception e) {
			try {
				return srv.getWorldData().getLevelName();
			} catch (Exception e2) {
				return null;
			}
		}
	}

	@Override
	public JsonObject screenshot() {
		Minecraft mc = Minecraft.getInstance();
		CompletableFuture<JsonObject> fut = new CompletableFuture<>();
		Runnable task = () -> {
			try {
				File dir = new File(mc.gameDirectory, "screenshots");
				dir.mkdirs();
				String name = "bridge_" + System.currentTimeMillis() + ".png";
				File out = new File(dir, name);
				Screenshot.takeScreenshot(
						((dev.dpdevtools.client.mixin.GameRendererAccessor) mc.gameRenderer).dpDevTools$getMainRenderTarget(), img -> {
					try {
						img.writeToFile(out);
						JsonObject r = new JsonObject();
						r.addProperty("ok", true);
						r.addProperty("file", out.getAbsolutePath());
						r.addProperty("size", out.length());
						fut.complete(r);
					} catch (Exception e) {
						fut.complete(error("写入截图失败: " + e));
					}
				});
			} catch (Throwable t) {
				fut.complete(error("截图失败: " + t));
			}
		};
		if (mc.isSameThread()) {
			task.run();
		} else {
			mc.execute(task);
		}
		try {
			return fut.get(10, TimeUnit.SECONDS);
		} catch (Exception e) {
			return error("截图超时: " + e);
		}
	}

	/**
	 * 重载资源包 —— 等价于 F3+T。
	 * <p>这是**贴图 / 模型 JSON** 变动的唯一生效途径；`/reload` 只重载数据包，不会碰资源包。
	 * <p>调用 {@code Minecraft.reloadResourcePacks()}（返回 CompletableFuture），
	 * 立即返回、不等待完成（与 F3+T 行为一致：界面会短暂卡一下）。
	 */
	@Override
	public JsonObject reloadResources() {
		Minecraft mc = Minecraft.getInstance();
		CompletableFuture<JsonObject> fut = new CompletableFuture<>();
		Runnable task = () -> {
			try {
				mc.reloadResourcePacks();
				JsonObject r = new JsonObject();
				r.addProperty("ok", true);
				r.addProperty("status", "reloading");
				fut.complete(r);
			} catch (Throwable t) {
				fut.complete(error("重载资源包失败: " + t));
			}
		};
		if (mc.isSameThread()) {
			task.run();
		} else {
			mc.execute(task);
		}
		try {
			return fut.get(10, TimeUnit.SECONDS);
		} catch (Exception e) {
			return error("重载资源包超时: " + e);
		}
	}

	private static JsonObject error(String message) {
		JsonObject res = new JsonObject();
		res.addProperty("ok", false);
		res.addProperty("error", message);
		return res;
	}

		// ── 点击 / GUI 探测（AI 测试用） ──

		/**
		 * 在游戏窗口内按**屏幕像素坐标**点击。
		 *
		 * <p>为什么不用 {@code /trigger} 伪造：trigger 只能验证「值被处理」，验证不了
		 * 「按钮真的把命令发出去了」；而对话框/聊天栏按钮的 run_command 是客户端发的。
		 * 这里走 {@link net.minecraft.client.MouseHandler} 的真实鼠标事件，与手点完全同一条路径。
		 *
		 * @param x 屏幕 X（像素，左上角原点；与截图坐标一致）
		 * @param y 屏幕 Y
		 * @param button GLFW 按钮号：0=左键 1=右键
		 */
		@Override
		public JsonObject click(int x, int y, int button) {
			Minecraft mc = Minecraft.getInstance();
			CompletableFuture<JsonObject> fut = new CompletableFuture<>();
			Runnable task = () -> {
				try {
					int[] wh = windowSize(mc);
					if (wh == null) {
						fut.complete(error("拿不到窗口尺寸"));
						return;
					}
					int fbW = wh[0];
					int fbH = wh[1];
					if (x < 0 || y < 0 || x >= fbW || y >= fbH) {
						fut.complete(error("坐标超出窗口：" + x + "," + y + " 不在 " + fbW + "x" + fbH + " 内"));
						return;
					}
					// 输入 x,y 是**截图坐标**（framebuffer 物理像素）。
					// onMove 要的是**窗口逻辑坐标**（GUI 缩放前，未经 DPI 缩放）：
					//   gui = fbX * guiScaledWidth / fbWidth     （先换算到 GUI 尺度）
					//   win = gui * windowLogical / guiScaled      （再换算到窗口逻辑）
					// 因为 onMove 存的是「窗口坐标」，onButton 内部才会 /scale 得到 GUI 坐标。
					// 简化：win = fbX * windowLogicalWidth / fbWidth
					double winX = (double) x * mc.getWindow().getWidth() / fbW;
					double winY = (double) y * mc.getWindow().getHeight() / fbH;
					long handle = mc.getWindow().handle();
					net.minecraft.client.MouseHandler mouse = mc.mouseHandler;
					var accessor = (dev.dpdevtools.client.mixin.MouseHandlerAccessor) (Object) mouse;
					accessor.dpDevTools$onMove(handle, winX, winY);
					net.minecraft.client.input.MouseButtonInfo info =
							new net.minecraft.client.input.MouseButtonInfo(button, 0);
					accessor.dpDevTools$onButton(handle, info, org.lwjgl.glfw.GLFW.GLFW_PRESS);
					accessor.dpDevTools$onButton(handle, info, org.lwjgl.glfw.GLFW.GLFW_RELEASE);
					double gx = mouse.getScaledXPos(mc.getWindow());
					double gy = mouse.getScaledYPos(mc.getWindow());
					JsonObject r = new JsonObject();
					r.addProperty("ok", true);
					r.addProperty("x", x);
					r.addProperty("y", y);
					r.addProperty("button", button);
					r.addProperty("win_x", winX);
					r.addProperty("win_y", winY);
					r.addProperty("gui_x", gx);
					r.addProperty("gui_y", gy);
					r.addProperty("screen", mc.gui.screen() == null ? "null" : mc.gui.screen().getClass().getSimpleName());
					fut.complete(r);
				} catch (Throwable t) {
					fut.complete(error("点击失败: " + t));
				}
			};
			if (mc.isSameThread()) {
				task.run();
			} else {
				mc.execute(task);
			}
			try {
				return fut.get(10, TimeUnit.SECONDS);
			} catch (Exception e) {
				return error("点击超时: " + e);
			}
		}

		/**
		 * 列出当前 GUI 里可点的控件（名字 + GUI 坐标 + 换算出的屏幕像素坐标）。
		 *
		 * <p>配合 {@link #click}：先查列表拿到坐标，再点，全程走真实输入路径。
		 */
		@Override
		public JsonObject gui() {
			Minecraft mc = Minecraft.getInstance();
			CompletableFuture<JsonObject> fut = new CompletableFuture<>();
			Runnable task = () -> {
				try {
					com.google.gson.JsonArray items = new com.google.gson.JsonArray();
					int[] wh = windowSize(mc);
					net.minecraft.client.gui.screens.Screen screen = mc.gui.screen();
					if (wh != null && screen != null) {
						// px 坐标 = GUI 坐标 × (framebuffer / guiScaled)：与截图同一坐标系
												double scaleX = (double) wh[0] / mc.getWindow().getGuiScaledWidth();
						double scaleY = (double) wh[1] / mc.getWindow().getGuiScaledHeight();
						java.util.List<net.minecraft.client.gui.components.AbstractWidget> widgets = collectWidgets(screen);
						for (var w : widgets) {
							JsonObject o = new JsonObject();
							o.addProperty("type", w.getClass().getSimpleName());
							String msg = w.getMessage() == null ? "" : w.getMessage().getString();
							o.addProperty("text", msg);
							o.addProperty("active", w.active);
							o.addProperty("gui_x", w.getX());
							o.addProperty("gui_y", w.getY());
							o.addProperty("gui_w", w.getWidth());
							o.addProperty("gui_h", w.getHeight());
							o.addProperty("px_x", Math.round((w.getX() + w.getWidth() / 2.0) * scaleX));
							o.addProperty("px_y", Math.round((w.getY() + w.getHeight() / 2.0) * scaleY));
							items.add(o);
						}
					}
					JsonObject r = new JsonObject();
					r.addProperty("ok", true);
					r.addProperty("screen", screen == null ? "null" : screen.getClass().getSimpleName());
					if (wh != null) {
						r.addProperty("window_w", wh[0]);
						r.addProperty("window_h", wh[1]);
					}
					r.addProperty("gui_scale_w", mc.getWindow().getGuiScaledWidth());
					r.addProperty("gui_scale_h", mc.getWindow().getGuiScaledHeight());
					r.add("widgets", items);
					fut.complete(r);
				} catch (Throwable t) {
					fut.complete(error("读取 GUI 失败: " + t));
				}
			};
			if (mc.isSameThread()) {
				task.run();
			} else {
				mc.execute(task);
			}
			try {
				return fut.get(10, TimeUnit.SECONDS);
			} catch (Exception e) {
				return error("读取 GUI 超时: " + e);
			}
		}

		/**
		 * 读出当前对话框定义：标题、正文、每个按钮的 label / tooltip / 命令。
		 *
		 * <p>不依赖任何坐标：直接读 {@code DialogScreen.dialog} 里的 {@code ActionButton} 列表，
		 * 再用 {@code action.createAction(Map.of())} 把 action 解析成 {@code ClickEvent}
		 * —— 纯命令的 StaticAction 不需要输入值，所以空 Map 就够。
		 */
		@Override
		public JsonObject dialog() {
			Minecraft mc = Minecraft.getInstance();
			CompletableFuture<JsonObject> fut = new CompletableFuture<>();
			Runnable task = () -> {
				try {
					var screen = mc.gui.screen();
					if (!(screen instanceof net.minecraft.client.gui.screens.dialog.DialogScreen<?> ds)) {
						fut.complete(error("当前不在对话框界面（screen=" + (screen == null ? "null"
								: screen.getClass().getSimpleName()) + "）"));
						return;
					}
					net.minecraft.server.dialog.Dialog dlg =
							((dev.dpdevtools.client.mixin.DialogScreenAccessor) (Object) ds).dpDevTools$dialog();
					JsonObject r = new JsonObject();
					r.addProperty("ok", true);
					r.addProperty("screen", ds.getClass().getSimpleName());
					r.addProperty("type", dlg.getClass().getSimpleName());
					r.addProperty("title", dlg.common().title().getString());
					r.addProperty("can_close_with_escape", dlg.common().canCloseWithEscape());

					com.google.gson.JsonArray bodies = new com.google.gson.JsonArray();
					for (var b : dlg.common().body()) {
						if (b instanceof net.minecraft.server.dialog.body.PlainMessage pm) {
							bodies.add(pm.contents().getString());
						} else {
							bodies.add("<" + b.getClass().getSimpleName() + ">");
						}
					}
					r.add("body", bodies);

					com.google.gson.JsonArray actions = new com.google.gson.JsonArray();
					int i = 0;
					for (var btn : buttonList(dlg)) {
						JsonObject o = buttonJson(btn, i++);
						actions.add(o);
					}
					// 退出/取消按钮单独放在 -1
					var exitBtn = exitButton(dlg);
					if (exitBtn.isPresent()) {
						r.add("exit", buttonJson(exitBtn.get(), -1));
					}
					r.add("actions", actions);
					fut.complete(r);
				} catch (Throwable t) {
					fut.complete(error("读取对话框失败: " + t));
				}
			};
			if (mc.isSameThread()) {
				task.run();
			} else {
				mc.execute(task);
			}
			try {
				return fut.get(10, TimeUnit.SECONDS);
			} catch (Exception e) {
				return error("读取对话框超时: " + e);
			}
		}

		/**
		 * 按 index 直接执行对话框按钮的 action —— 等价于点了那个按钮，但完全绕开坐标。
		 *
		 * <p>走原版 {@code DialogScreen.runAction(ClickEvent)}，与真实点击同一条执行路径
		 * （run_command 由客户端发给服务端，权限按玩家的算）。
		 *
		 * @param index {@code /api/dialog} 里 actions 的下标；-1 = 退出/取消按钮
		 */
		@Override
		public JsonObject action(int index) {
			Minecraft mc = Minecraft.getInstance();
			CompletableFuture<JsonObject> fut = new CompletableFuture<>();
			Runnable task = () -> {
				try {
					var screen = mc.gui.screen();
					if (!(screen instanceof net.minecraft.client.gui.screens.dialog.DialogScreen<?> ds)) {
						fut.complete(error("当前不在对话框界面"));
						return;
					}
					net.minecraft.server.dialog.Dialog dlg =
							((dev.dpdevtools.client.mixin.DialogScreenAccessor) (Object) ds).dpDevTools$dialog();
					net.minecraft.server.dialog.ActionButton target;
					if (index < 0) {
						var exit = exitButton(dlg);
						if (exit.isEmpty()) {
							fut.complete(error("该对话框没有退出按钮"));
							return;
						}
						target = exit.get();
					} else {
						java.util.List<net.minecraft.server.dialog.ActionButton> list = buttonList(dlg);
											if (index >= list.size()) {
							fut.complete(error("index 越界：对话框只有 " + list.size() + " 个按钮"));
							return;
						}
						target = list.get(index);
					}

					var clickEvent = target.action()
							.flatMap(a -> a.createAction(java.util.Map.of()));
					if (clickEvent.isEmpty()) {
						fut.complete(error("该按钮没有可执行的 action（label="
								+ target.button().label().getString() + "）"));
						return;
					}
					// 与真实点击完全一致：交给屏幕自己的 runAction
					ds.runAction(clickEvent);
					JsonObject r = new JsonObject();
					r.addProperty("ok", true);
					r.addProperty("index", index);
					r.addProperty("label", target.button().label().getString());
					r.addProperty("command", describeClickEvent(clickEvent.get()));
					fut.complete(r);
				} catch (Throwable t) {
					fut.complete(error("执行 action 失败: " + t));
				}
			};
			if (mc.isSameThread()) {
				task.run();
			} else {
				mc.execute(task);
			}
			try {
				return fut.get(10, TimeUnit.SECONDS);
			} catch (Exception e) {
				return error("执行 action 超时: " + e);
			}
		}

		/** 对话框的主按钮列表（confirmation 的 yes / multi_action 的 actions / notice 的 action）。 */
		private static java.util.List<net.minecraft.server.dialog.ActionButton> buttonList(
				net.minecraft.server.dialog.Dialog dlg) {
			if (dlg instanceof net.minecraft.server.dialog.SimpleDialog sd) {
				return sd.mainActions();
			}
			if (dlg instanceof net.minecraft.server.dialog.MultiActionDialog mad) {
				return mad.actions();
			}
			return java.util.List.of();
		}

		/** 退出/取消按钮（确认框的 no、多按钮框的 exit_action）。 */
		private static java.util.Optional<net.minecraft.server.dialog.ActionButton> exitButton(
				net.minecraft.server.dialog.Dialog dlg) {
			if (dlg instanceof net.minecraft.server.dialog.ConfirmationDialog cd) {
				return java.util.Optional.of(cd.noButton());
			}
			if (dlg instanceof net.minecraft.server.dialog.ButtonListDialog bld) {
				return bld.exitAction();
			}
			return java.util.Optional.empty();
		}

		private static JsonObject buttonJson(net.minecraft.server.dialog.ActionButton btn, int index) {
			JsonObject o = new JsonObject();
			o.addProperty("index", index);
			o.addProperty("label", btn.button().label().getString());
			o.addProperty("tooltip", btn.button().tooltip().map(c -> c.getString()).orElse(""));
			var ev = btn.action().flatMap(a -> a.createAction(java.util.Map.of()));
			o.addProperty("has_action", ev.isPresent());
			o.addProperty("command", ev.map(ClientBridgeActions::describeClickEvent).orElse(""));
			return o;
		}

		/** ClickEvent → 可读字符串（只关心测试里常见的几种）。 */
		private static String describeClickEvent(net.minecraft.network.chat.ClickEvent ev) {
			if (ev instanceof net.minecraft.network.chat.ClickEvent.RunCommand rc) {
				return "run_command: " + rc.command();
			}
			return ev.action().getSerializedName();
		}

		/**
		 * 递归收集屏幕里的所有可见控件。
		 *
		 * <p>为什么不能只看 {@code screen.children()}：对话框把按钮/输入放在
		 * {@code HeaderAndFooterLayout} / {@code LinearLayout} 里，只翻顶层会得到空列表
		 * （2026-11-18 实测：带 inputs 的对话框 {@code children()} 为空，按钮点不到）。
		 *
		 * <p>正解是用 {@code LayoutElement.visitWidgets()}：原版布局自己知道怎么遍历子控件，
		 * 比手动递归更稳（嵌套布局、滚动容器都覆盖）。
		 */
		private static java.util.List<net.minecraft.client.gui.components.AbstractWidget> collectWidgets(Object node) {
			java.util.List<net.minecraft.client.gui.components.AbstractWidget> out = new java.util.ArrayList<>();
			java.util.Set<Integer> seen = new java.util.HashSet<>();
			collectWidgets(node, out, seen, 0);
			return out;
		}

		private static void collectWidgets(Object node,
				java.util.List<net.minecraft.client.gui.components.AbstractWidget> out,
				java.util.Set<Integer> seen, int depth) {
			if (node == null || depth > 16) {
				return;
			}
			// 同一个控件可能被 visitWidgets 与 children() 各访问一次 → 去重
			if (node instanceof net.minecraft.client.gui.components.AbstractWidget w) {
				if (w.visible && seen.add(System.identityHashCode(w))) {
					out.add(w);
				}
			}
			// ① 原版布局自己的遍历（HeaderAndFooterLayout / LinearLayout / FrameLayout 都在这里）
			if (node instanceof net.minecraft.client.gui.layouts.LayoutElement le) {
				le.visitWidgets(w -> {
					if (w.visible && seen.add(System.identityHashCode(w))) {
						out.add(w);
					}
				});
			}
			// ② 容器：递归子节点。⚠️ 别用「类相同就跳过」之类的过滤——Screen 与布局
			//    可能返回同一批控件，靠 seen 去重即可（曾用类名比较导致整个对话框 0 控件）。
			if (node instanceof net.minecraft.client.gui.components.events.ContainerEventHandler ceh) {
				for (var child : ceh.children()) {
					collectWidgets(child, out, seen, depth + 1);
				}
			}
		}

		/**
		 * 向指定 index 的输入框（EditBox）写入文本（测试用）。
		 *
		 * <p>走 {@code EditBox.setValue}，会触发 responder（与玩家输入等价）；不模拟逐键事件。
		 */
			@Override
			public JsonObject setText(int index, String text) {
				Minecraft mc = Minecraft.getInstance();
				CompletableFuture<JsonObject> fut = new CompletableFuture<>();
				Runnable task = () -> {
					try {
						var screen = mc.gui.screen();
						if (screen == null) {
							fut.complete(error("当前没有打开界面"));
							return;
						}
						var widgets = collectWidgets(screen);
						if (index < 0 || index >= widgets.size()) {
							fut.complete(error("index 越界：共 " + widgets.size() + " 个控件"));
							return;
						}
						var w = widgets.get(index);
						if (!(w instanceof net.minecraft.client.gui.components.EditBox box)) {
							fut.complete(error("该控件不是输入框（type=" + w.getClass().getSimpleName() + "）"));
							return;
						}
						box.setValue(text == null ? "" : text);
						box.moveCursorToEnd(false);
						JsonObject r = new JsonObject();
						r.addProperty("ok", true);
						r.addProperty("value", box.getValue());
						fut.complete(r);
					} catch (Throwable t) {
						fut.complete(error("写入文本失败: " + t));
					}
				};
				if (mc.isSameThread()) {
					task.run();
				} else {
					mc.execute(task);
				}
				try {
					return fut.get(10, TimeUnit.SECONDS);
				} catch (Exception e) {
					return error("写入文本超时: " + e);
				}
			}

			/**
		 * 在指定屏幕坐标处滚动（自绘滚动列表测试用）。
		 *
		 * <p>原版 {@code Screen.mouseScrolled} 由 {@code MouseHandler.onScroll} 分发，
		 * 这里直接注入等价事件，不依赖真实滚轮。
		 */
			@Override
			public JsonObject scroll(int x, int y, double amount) {
				Minecraft mc = Minecraft.getInstance();
				CompletableFuture<JsonObject> fut = new CompletableFuture<>();
				Runnable task = () -> {
					try {
						var screen = mc.gui.screen();
						if (screen == null) {
							fut.complete(error("当前没有打开界面"));
							return;
						}
						int[] wh = windowSize(mc);
						double winX = wh == null ? x : (double) x * mc.getWindow().getWidth() / wh[0];
						double winY = wh == null ? y : (double) y * mc.getWindow().getHeight() / wh[1];
						long handle = mc.getWindow().handle();
						var accessor = (dev.dpdevtools.client.mixin.MouseHandlerAccessor) (Object) mc.mouseHandler;
						accessor.dpDevTools$onMove(handle, winX, winY);
						accessor.dpDevTools$onScroll(handle, 0, amount);
						JsonObject r = new JsonObject();
						r.addProperty("ok", true);
						r.addProperty("amount", amount);
						fut.complete(r);
					} catch (Throwable t) {
						fut.complete(error("滚动失败: " + t));
					}
				};
				if (mc.isSameThread()) {
					task.run();
				} else {
					mc.execute(task);
				}
				try {
					return fut.get(10, TimeUnit.SECONDS);
				} catch (Exception e) {
					return error("滚动超时: " + e);
				}
			}

			/**
		 * 按 index **直接触发控件自己的点击回调**（不模拟鼠标坐标）。
		 *
		 * <p>为什么比 {@link #click} 好：坐标点击受窗口尺寸、DPI 缩放、滚动容器影响
		 * （对话框内容一长就溢出屏幕，坐标算不准）。而控件的回调是原版自己接的 —— 按钮直接
		 * 执行它的 action，复选框直接翻转并更新它自己的 ValueGetter。最后这点尤其关键：
		 * 对话框按钮的 {@code $(s0)} 占位符**只有**经过复选框的真实状态才能取到值。
		 *
		 * <p>index 与 {@code /api/gui} 返回的 {@code widgets} 顺序一致。
		 */
			@Override
			public JsonObject press(int index) {
				Minecraft mc = Minecraft.getInstance();
				CompletableFuture<JsonObject> fut = new CompletableFuture<>();
				Runnable task = () -> {
					try {
						var screen = mc.gui.screen();
						if (screen == null) {
							fut.complete(error("当前没有打开界面"));
							return;
						}
						java.util.List<net.minecraft.client.gui.components.AbstractWidget> widgets = collectWidgets(screen);
						if (index < 0 || index >= widgets.size()) {
							fut.complete(error("index 越界：共 " + widgets.size() + " 个控件"));
							return;
						}
						var w = widgets.get(index);
						JsonObject r = new JsonObject();
						r.addProperty("ok", true);
						r.addProperty("index", index);
						r.addProperty("type", w.getClass().getSimpleName());
						r.addProperty("text", w.getMessage() == null ? "" : w.getMessage().getString());

						if (w instanceof net.minecraft.client.gui.components.Checkbox cb) {
							// 复选框：onPress 会翻转 selected 并触发 onValueChange（原版据此更新
							// DialogControlSet 里的 ValueGetter ⇒ $(s0) 拿到的值随之变化）
							cb.onPress(InputMods.NONE);
							r.addProperty("checkbox_selected", readCheckboxSelected(cb));
						} else if (w instanceof net.minecraft.client.gui.components.AbstractButton) {
							net.minecraft.client.input.MouseButtonEvent ev =
									new net.minecraft.client.input.MouseButtonEvent(0, 0,
											new net.minecraft.client.input.MouseButtonInfo(0, 0));
							w.onClick(ev, false);
						} else {
							net.minecraft.client.input.MouseButtonEvent ev =
									new net.minecraft.client.input.MouseButtonEvent(0, 0,
											new net.minecraft.client.input.MouseButtonInfo(0, 0));
							boolean handled = w.mouseClicked(ev, false);
							r.addProperty("handled", handled);
							if (!handled) {
								fut.complete(error("该控件不支持直接触发（type=" + w.getClass().getSimpleName() + "）"));
								return;
							}
						}
						fut.complete(r);
					} catch (Throwable t) {
						fut.complete(error("触发控件失败: " + t));
					}
				};
				if (mc.isSameThread()) {
					task.run();
				} else {
					mc.execute(task);
				}
				try {
					return fut.get(10, TimeUnit.SECONDS);
				} catch (Exception e) {
					return error("触发超时: " + e);
				}
			}

			/** 无修饰键的 InputWithModifiers（空格键 = KeyInput 的 enter/space，这里用 32 = GLFW_SPACE）。 */
			private enum InputMods implements net.minecraft.client.input.InputWithModifiers {
				NONE;

				@Override
				public int input() {
					return org.lwjgl.glfw.GLFW.GLFW_KEY_SPACE;
				}

				@Override
				public int modifiers() {
					return 0;
				}
			}

			/** 反射读 Checkbox.selected（私有字段，无公开 getter）。 */
			private static boolean readCheckboxSelected(net.minecraft.client.gui.components.Checkbox cb) {
				try {
					var f = net.minecraft.client.gui.components.Checkbox.class.getDeclaredField("selected");
					f.setAccessible(true);
					return f.getBoolean(cb);
				} catch (Throwable t) {
					return false;
				}
			}

			/**
		 * 窗口像素尺寸 {w,h}；拿不到返回 null。
		 *
		 * <p>⚠️ 用 {@code Window.getScreenWidth/Height}（framebuffer 物理像素），
		 * <b>不要</b>用 {@code glfwGetWindowSize}（逻辑窗口尺寸）：开启 DPI 缩放时两者不同
		 * （实测逻辑 854×480、framebuffer 1920×1080）。截图是 framebuffer 尺寸，
		 * 而 {@code MouseHandler.onMove} 要的是**窗口逻辑坐标** —— 两者换算必须走 GUI 缩放，
		 * 见 {@link #click}。
		 */
		private static int[] windowSize(Minecraft mc) {
			try {
				int w = mc.getWindow().getScreenWidth();
				int h = mc.getWindow().getScreenHeight();
				if (w <= 0 || h <= 0) {
					return null;
				}
				return new int[] { w, h };
			} catch (Throwable t) {
				return null;
			}
		}
}
