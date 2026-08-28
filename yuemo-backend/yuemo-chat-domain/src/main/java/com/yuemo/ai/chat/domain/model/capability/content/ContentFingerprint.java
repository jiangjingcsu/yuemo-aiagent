package com.yuemo.ai.chat.domain.model.capability.content;

import java.util.List;

/**
 * 内容目录指纹值对象 —— 用于动态感知磁盘变化。
 * <p>
 * 聚合一个源在某个 workspace 下需要感知的全部目录（全局 + 项目级 + 外部兼容）的统计信息，通过与上次快照比对
 * 判断内容是否变化。字段含义：{@code dirMtimeMillis} 各目录目录级 mtime 之和、{@code sizeBytes} 文件字节数之和、
 * {@code fileCount} 文件数之和。三字段任一变化即视为内容变化。
 * </p>
 * <p>
 * <b>为何用目录级统计而非逐文件内容 hash</b>：动态感知发生在 LLM 调用前（{@code doBeforeStream} 等价钩子），
 * 必须在纳秒级完成比对，避免拖慢请求。逐文件 hash 成本高，目录级 mtime/大小/文件数统计仅需一次目录遍历， 相对 LLM 请求可忽略（对齐设计文档
 * §7.2「带指纹的缓存，指纹未变 = 零读盘/解析」）。
 * </p>
 * <p>
 * 不可变值对象，record 自动生成 equals/hashCode，用于变更比对。
 * </p>
 *
 * @param dirMtimeMillis 各目录目录级 mtime 之和（epoch millis），目录不存在计 0
 * @param sizeBytes 各目录下常规文件字节数之和
 * @param fileCount 各目录下常规文件数之和
 */
public record ContentFingerprint(long dirMtimeMillis, long sizeBytes, long fileCount) {

	/** 空指纹：目录集合为空或全部目录不存在时返回，表示无需感知 */
	public static final ContentFingerprint EMPTY = new ContentFingerprint(0L, 0L, 0L);

	/**
	 * 聚合多个单目录指纹。
	 * <p>
	 * 各字段分别求和，空列表返回 {@link #EMPTY}。目录集合顺序不影响结果（求和可交换）。
	 * </p>
	 * @param fingerprints 各目录指纹列表，可为空
	 * @return 聚合指纹
	 */
	public static ContentFingerprint aggregate(List<ContentFingerprint> fingerprints) {
		if (fingerprints == null || fingerprints.isEmpty()) {
			return EMPTY;
		}
		long mtime = 0L;
		long size = 0L;
		long count = 0L;
		for (ContentFingerprint fp : fingerprints) {
			if (fp == null) {
				continue;
			}
			mtime += fp.dirMtimeMillis();
			size += fp.sizeBytes();
			count += fp.fileCount();
		}
		return new ContentFingerprint(mtime, size, count);
	}

	/** 是否为空指纹（三字段均为 0）。 */
	public boolean isEmpty() {
		return dirMtimeMillis == 0L && sizeBytes == 0L && fileCount == 0L;
	}
}