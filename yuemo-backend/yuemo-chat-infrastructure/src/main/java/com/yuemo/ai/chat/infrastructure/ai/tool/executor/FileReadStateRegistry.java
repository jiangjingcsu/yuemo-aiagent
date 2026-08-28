package com.yuemo.ai.chat.infrastructure.ai.tool.executor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;

import lombok.extern.slf4j.Slf4j;

/**
 * 文件读取状态注册表 —— 跨工具调用的 read-before-write 校验数据源（对齐 Claude Code readFileState）。
 * <p>
 * {@code Read} 工具成功读取文件后记录该文件的 mtime 与内容摘要；{@code Write}/{@code Edit} 工具执行前调用
 * {@link #verify} 校验文件是否自上次读取后被外部修改（人 / IDE / 其他进程 / Bash 等旁路工具），被改则拒绝写入并要求
 * 重新读取，防止基于过期认知的全量覆盖丢失外部修改（lost update）。进程内并发已由 {@link FileOperationLock}
 * 串行化，本注册表解决的是「跨工具调用、跨进程」的过期写入保护。
 * </p>
 *
 * <p>
 * <b>判定规则</b>（mtime 主判 + 内容兜底，双重校验）：
 * </p>
 * <ul>
 * <li>状态不存在：文件已存在 → {@link VerifyResult#NOT_READ}（要求先 read）；文件不存在 → OK（新建文件放行）。</li>
 * <li>mtime 未变新：全文读取记录过内容时比对内容，内容不一致（如 Bash 用 {@code cp -p}/{@code touch -r} 保留 mtime
 * 改内容）→ {@link VerifyResult#STALE}；内容一致或部分读取（无内容基准）→ OK。</li>
 * <li>mtime 变新：Windows 云同步 / 杀毒可能误改 mtime 不改内容 —— 仅全文读取记录过内容时做内容兜底，内容一致放行；
 * 部分读取（offset/limit 分页或预算截断）无全文基准，mtime 变化即判定被改。</li>
 * </ul>
 *
 * <p>
 * <b>作用域</b>：状态按文件路径（normalize 后）全局持有 —— 文件状态是文件自身属性而非 session 属性，全局语义更保守 （任一 session
 * 最近读取过的状态均可作为写入基准）。状态随 Read/Write/Edit 实时更新，无需清理（单次会话操作的文件数
 * 有限）。{@link ConcurrentHashMap} 保证线程安全。
 * </p>
 *
 * <p>
 * ponytail: 状态条目永不移除，会话内持续操作大量文件时会累积（每文件 ~几十字节），可接受。若未来需跨进程协调 （多实例部署），需改用外部存储 +
 * 文件锁；当前单实例场景无需。
 * </p>
 */
@Slf4j
public final class FileReadStateRegistry {

	/** 校验结果 */
	public enum VerifyResult {

		/** 文件与上次读取一致（或新建文件），可安全写入 */
		OK,
		/** 文件自上次读取后被外部修改，需重新读取 */
		STALE,
		/** 文件已存在但从未被工具读取过，需先读取 */
		NOT_READ

	}

	/** 单文件读取状态 */
	private record FileReadState(long mtimeMillis, String content, boolean fullRead) {
	}

	/** 按文件路径（normalize）隔离的状态表 */
	private static final ConcurrentHashMap<Path, FileReadState> STATES = new ConcurrentHashMap<>();

	private FileReadStateRegistry() {
		// 工具类，禁止实例化
	}

	/**
	 * 记录一次全文读取（offset/limit 均未指定且读到文件末尾）。
	 * <p>
	 * 记录文件 mtime 与完整内容（与执行器 Files.readString 同源，UTF-8 解码含 BOM 原样），供后续写操作的内容兜底比对。
	 * </p>
	 * @param path 目标文件
	 * @param content 完整文件内容
	 */
	public static void recordFullRead(Path path, String content) {
		long mtime = mtimeMillis(path);
		if (mtime > 0L) {
			STATES.put(path.normalize(), new FileReadState(mtime, content, true));
		}
	}

	/**
	 * 记录一次部分读取（offset/limit 分页或预算截断）。
	 * <p>
	 * 仅记录 mtime，无法做内容兜底。
	 * </p>
	 * @param path 目标文件
	 */
	public static void recordPartialRead(Path path) {
		long mtime = mtimeMillis(path);
		if (mtime > 0L) {
			STATES.put(path.normalize(), new FileReadState(mtime, null, false));
		}
	}

	/**
	 * 记录一次成功写入/编辑，将状态更新为写入后的文件内容（写入工具自身已确认写入内容，等价于一次全文读取）。
	 * @param path 目标文件
	 * @param content 写入磁盘的实际内容（UTF-8 解码含 BOM 原样）
	 */
	public static void recordWrite(Path path, String content) {
		STATES.put(path.normalize(), new FileReadState(mtimeMillis(path), content, true));
	}

	/**
	 * 校验文件是否自上次读取后被外部修改（read-before-write 前置检查）。
	 * @param path 目标文件
	 * @param currentContent 调用方在锁内读取的文件内容（与记录时同源，UTF-8 解码含 BOM）
	 * @return {@link VerifyResult#OK} 可写入；{@link VerifyResult#STALE} 被外部修改；
	 * {@link VerifyResult#NOT_READ} 文件已存在但从未被工具读取过
	 */
	public static VerifyResult verify(Path path, String currentContent) {
		Path key = path.normalize();
		FileReadState state = STATES.get(key);
		if (state == null) {
			return Files.isRegularFile(key) ? VerifyResult.NOT_READ : VerifyResult.OK;
		}
		long mtime = mtimeMillis(key);
		// mtime 未变：全文读取且内容不一致 → 被改（Bash 用 cp -p / touch -r 保留 mtime 改内容的盲区），其余放行
		if (mtime <= state.mtimeMillis()) {
			if (state.fullRead() && state.content() != null && !state.content().equals(currentContent)) {
				return VerifyResult.STALE;
			}
			return VerifyResult.OK;
		}
		// mtime 变新：Windows 云同步/杀毒误报兜底 —— 仅全文读取且内容未变可放行
		if (state.fullRead() && state.content() != null && state.content().equals(currentContent)) {
			return VerifyResult.OK;
		}
		return VerifyResult.STALE;
	}

	/** 获取文件 mtime（epoch millis），读取失败（文件被删等）返回 0，视为文件状态未知按未修改放行。 */
	private static long mtimeMillis(Path path) {
		try {
			return Files.getLastModifiedTime(path).toMillis();
		}
		catch (IOException e) {
			log.warn("获取文件修改时间失败，按未修改处理: {}", e.getMessage());
			return 0L;
		}
	}

}
