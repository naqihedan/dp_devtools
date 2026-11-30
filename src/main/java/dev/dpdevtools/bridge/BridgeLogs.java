package dev.dpdevtools.bridge;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * 游戏日志读取工具（网桥用）。
 * - 支持"尾部 N 行"与"从指定字节偏移增量读取"两种模式
 * - 支持按级别过滤（error / warn / info）与关键词搜索
 */
public final class BridgeLogs {
	public static final int MAX_LINES = 5000;

	private BridgeLogs() {
	}

	/**
	 * 读取日志（高级）。
	 *
	 * @param file    日志文件路径
	 * @param lines   最多返回行数（1..5000）
	 * @param level   级别过滤：all / error / warn（不区分大小写，空=all；chatOnly=true 时忽略）
	 * @param search  关键词过滤（不区分大小写，可为空；regex=true 时按正则）
	 * @param after   字节偏移：>0 时从该偏移增量读到结尾（忽略 lines）；否则读尾部 lines 行
	 * @param regex   search 是否按正则匹配
	 * @param chatOnly 只保留 [CHAT] 行并提取消息内容（去前缀），级别标为 CHAT
	 * @param trim    去掉日志行前缀 [HH:MM:SS] [线程/级别]:
	 * @param ctx     命中行前后各包含 ctx 行上下文（0=只返回命中行）
	 * @param dedup   合并连续重复行（清屏空行等噪音）
	 */
	public static JsonObject tail(Path file, int lines, String level, String search, long after,
			boolean regex, boolean chatOnly, boolean trim, int ctx, boolean dedup) {
		JsonObject res = new JsonObject();
		res.addProperty("file", file.toString());
		boolean exists = Files.exists(file);
		res.addProperty("exists", exists);
		if (!exists) {
			res.addProperty("size", 0);
			res.addProperty("offset", 0);
			res.add("lines", new JsonArray());
			res.add("levels", new JsonArray());
			res.addProperty("total", 0);
			return res;
		}
		try {
			long size = Files.size(file);
			res.addProperty("size", size);

			List<String> raw;
			long offset;
			if (after > 0 && after < size) {
				raw = readRangeLines(file, after, size - after);
				offset = size;
			} else {
				raw = readTailLines(file, lines);
				offset = size;
			}
			res.addProperty("offset", offset);

			// 搜索模式（忽略大小写）
			Pattern pat = null;
			if (search != null && !search.isEmpty()) {
				pat = regex ? Pattern.compile(search, Pattern.CASE_INSENSITIVE)
						: Pattern.compile(Pattern.quote(search), Pattern.CASE_INSENSITIVE);
			}

			int n = raw.size();
			boolean[] hit = new boolean[n];
			for (int i = 0; i < n; i++) {
				String line = raw.get(i);
				boolean ok;
				if (chatOnly) {
					ok = chatContent(line) != null;
				} else {
					ok = matchLevel(levelOf(line), level);
				}
				if (ok && pat != null && !pat.matcher(line).find()) {
					ok = false;
				}
				hit[i] = ok;
			}

			JsonArray outLines = new JsonArray();
			JsonArray outLevels = new JsonArray();
			String last = null;
			int count = 0;
			for (int i = 0; i < n; i++) {
				if (!hit[i] && !(ctx > 0 && nearHit(hit, i, ctx))) {
					continue;
				}
				String line = raw.get(i);
				String lv;
				if (chatOnly) {
					String c = chatContent(line);
					if (c != null) {
						line = c;
						lv = "CHAT";
					} else {
						line = trimPrefix(line);
						lv = "CTX";
					}
				} else {
					lv = levelOf(line);
					if (trim) {
						line = trimPrefix(line);
					}
				}
				if (dedup && last != null && last.equals(line)) {
					continue;
				}
				last = line;
				outLines.add(line);
				outLevels.add(lv);
				count++;
			}
			res.add("lines", outLines);
			res.add("levels", outLevels);
			res.addProperty("total", count);
		} catch (IOException e) {
			res.addProperty("error", e.toString());
		}
		return res;
	}

	/** 提取 [CHAT] 消息内容（去掉前缀与 [CHAT] 标记）；非聊天行返回 null */
	public static String chatContent(String line) {
		int idx = line.indexOf("[CHAT]");
		if (idx < 0) {
			return null;
		}
		String rest = line.substring(idx + 6);
		if (rest.startsWith(" ")) {
			rest = rest.substring(1);
		}
		return rest;
	}

	/** 去掉日志行前缀 [HH:MM:SS] [线程/级别]: */
	static String trimPrefix(String line) {
		return line.replaceFirst("^\\s*\\[\\d{2}:\\d{2}:\\d{2}\\]\\s*\\[[^\\]]*\\]:\\s*", "");
	}

	/** [i-ctx, i+ctx] 范围内是否有命中行 */
	private static boolean nearHit(boolean[] hit, int i, int ctx) {
		int lo = Math.max(0, i - ctx);
		int hi = Math.min(hit.length - 1, i + ctx);
		for (int j = lo; j <= hi; j++) {
			if (hit[j]) {
				return true;
			}
		}
		return false;
	}

	/** 判断日志行级别 */
	static String levelOf(String line) {
		if (line.contains("[ERROR]") || line.contains("[FATAL]")
				|| line.contains("Exception") || line.contains("Caused by")
				|| line.startsWith("\tat ") || line.startsWith("at ")) {
			return "ERROR";
		}
		if (line.contains("[WARN]") || line.contains("[WARNING]")) {
			return "WARN";
		}
		if (line.contains("[INFO]")) {
			return "INFO";
		}
		return "OTHER";
	}

	static boolean matchLevel(String lv, String filter) {
		if (filter == null || filter.isBlank() || filter.equalsIgnoreCase("all")) {
			return true;
		}
		return lv.equalsIgnoreCase(filter);
	}

	/** 读取 [start, start+length) 字节并切成行 */
	static List<String> readRangeLines(Path file, long start, long length) throws IOException {
		try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
			raf.seek(start);
			byte[] buf = new byte[(int) length];
			raf.readFully(buf);
			return splitLines(new String(buf, StandardCharsets.UTF_8));
		}
	}

	/** 读取文件尾部最多 maxLines 行 */
	static List<String> readTailLines(Path file, int maxLines) throws IOException {
		long size = Files.size(file);
		if (size == 0) {
			return List.of();
		}
		int window = (int) Math.min(size, Math.max(64 * 1024, (long) maxLines * 512));
		long start = Math.max(0, size - window);
		List<String> lines = readRangeLines(file, start, size - start);
		// 从文件中间开始读取时，第一行可能不完整，丢弃
		if (start > 0 && !lines.isEmpty()) {
			lines.remove(0);
		}
		int n = lines.size();
		if (n > maxLines) {
			return lines.subList(n - maxLines, n);
		}
		return lines;
	}

	static List<String> splitLines(String text) {
		List<String> out = new ArrayList<>();
		String[] parts = text.split("\r?\n", -1);
		for (String p : parts) {
			out.add(p);
		}
		// 去掉结尾换行符产生的空行
		if ((text.endsWith("\n") || text.endsWith("\r")) && !out.isEmpty()) {
			out.remove(out.size() - 1);
		}
		return out;
	}
}
