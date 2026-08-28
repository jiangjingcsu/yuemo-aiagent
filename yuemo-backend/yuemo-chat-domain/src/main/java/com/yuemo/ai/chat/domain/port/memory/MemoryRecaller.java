package com.yuemo.ai.chat.domain.port.memory;

import com.yuemo.ai.chat.domain.model.memory.MemoryQuery;
import com.yuemo.ai.chat.domain.model.memory.MemoryRecallResult;

/**
 * 记忆召回端口 — 语义相似度检索接口。
 * <p>
 * 由 infrastructure 层的 SpringAiVectorMemoryRecaller 实现， 底层使用 Spring AI
 * SimpleVectorStore.similaritySearch()。
 * </p>
 */
public interface MemoryRecaller {

	/** 按查询条件召回记忆 */
	MemoryRecallResult recall(MemoryQuery query);

}
