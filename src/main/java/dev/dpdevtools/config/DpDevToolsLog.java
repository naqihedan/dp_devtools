package dev.dpdevtools.config;

import dev.dpdevtools.DpDevTools;

/** 配置模块内部日志辅助（避免与 mod 主日志耦合） */
final class DpDevToolsLog {
	static void warn(String format, Object... args) {
		DpDevTools.LOGGER.warn("[DataPack DevTools] " + format, args);
	}
}
