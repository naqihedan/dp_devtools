package dev.dpdevtools.client.log;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * 游戏日志尾部读取器。
 * 增量读取：只读取自上次之后新增的字节，内存中只保留最近 N 行。
 * 自动处理日志文件被清空/重建的情况。
 */
public class LogReader {
	public enum Level {
		ERROR,
		WARN,
		INFO,
		OTHER
	}

	private final Path file;
	private final int maxLines;

	private final ArrayDeque<String> lines = new ArrayDeque<>();
	private String pending = "";
	private long readPosition = -1; // -1 = 尚未初始化（首次读取时只取文件尾部）
	private long fileLength;
	private long lastModified;
	private boolean fileMissing;
	private boolean firstRead = true;

	public LogReader(Path file, int maxLines) {
		this.file = file;
		this.maxLines = Math.max(100, maxLines);
	}

	/** 读取自上次以来的新增日志。返回是否有文件可读。 */
	public boolean refresh() {
		if (file == null) {
			return false;
		}
		try {
			if (!Files.exists(file)) {
				fileMissing = true;
				lines.clear();
				pending = "";
				readPosition = -1;
				fileLength = 0;
				firstRead = true;
				return false;
			}
			fileMissing = false;

			long len = Files.size(file);
			long modified = Files.getLastModifiedTime(file).toMillis();

			// 文件被清空/重建/回退：从头重新读取
			if (len < readPosition || (firstRead && readPosition >= 0) || modified < lastModified - 500) {
				lines.clear();
				pending = "";
				readPosition = -1;
				firstRead = true;
			}
			lastModified = modified;
			fileLength = len;

			if (readPosition < 0) {
				// 首次读取：定位到接近末尾，只读取尾部（避免一次性读入超大日志）
				long start = Math.max(0, len - (long) maxLines * 300);
				readPosition = start;
			}
			if (len > readPosition) {
				try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
					raf.seek(readPosition);
					byte[] buf = new byte[(int) (len - readPosition)];
					raf.readFully(buf);
					readPosition = len;
					appendChunk(new String(buf, StandardCharsets.UTF_8), firstRead && readPosition > 0);
				}
			}
			firstRead = false;
			return true;
		} catch (IOException e) {
			return false;
		}
	}

	/**
	 * 追加一段新读取的文本。
	 *
	 * @param dropFirstLine 首次读取且从文件中间开始时，丢弃第一行不完整的行
	 */
	private void appendChunk(String chunk, boolean dropFirstLine) {
		if (chunk.isEmpty()) {
			return;
		}
		boolean endsWithNewline = chunk.endsWith("\n") || chunk.endsWith("\r");
		String[] parts = chunk.split("\r?\n", -1);
		int start = dropFirstLine ? 1 : 0;
		for (int i = start; i < parts.length; i++) {
			String part = parts[i];
			if (!pending.isEmpty()) {
				part = pending + part;
				pending = "";
			}
			if (i == parts.length - 1 && !endsWithNewline) {
				pending = part; // 不完整的行，等待下一次
			} else {
				addLine(part);
			}
		}
	}

	private void addLine(String line) {
		if (line.length() > 20000) {
			line = line.substring(0, 20000) + " …[超长截断]";
		}
		lines.addLast(line);
		while (lines.size() > maxLines) {
			lines.removeFirst();
		}
	}

	public List<String> getLines() {
		return new ArrayList<>(lines);
	}

	public int getLineCount() {
		return lines.size();
	}

	public long getFileLength() {
		return fileLength;
	}

	public boolean isFileMissing() {
		return fileMissing;
	}

	public String getFilePath() {
		return file == null ? "" : file.toString();
	}

	/** 判断日志行级别（用于着色与过滤） */
	public static Level levelOf(String line) {
		if (line.contains("[ERROR]") || line.contains("[FATAL]")
				|| line.contains("Exception") || line.contains("Caused by")
				|| line.startsWith("\tat ") || line.startsWith("at ")) {
			return Level.ERROR;
		}
		if (line.contains("[WARN]") || line.contains("[WARNING]")) {
			return Level.WARN;
		}
		if (line.contains("[INFO]")) {
			return Level.INFO;
		}
		return Level.OTHER;
	}
}
