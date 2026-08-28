package com.yuemo.ai.chat.domain.model.memory;

/**
 * 语义搜索评分结果 —— 记忆 + 向量相似度 + 关键词命中数 + 综合分。
 * <p>
 * 向量相似度（vectorSimilarity）来自 embedding 检索的余弦相似度，综合分（combinedScore）为 「向量相似度 +
 * 关键词命中加分」的精排得分。两者均为 [0,1] 区间，综合分不低于向量相似度。 该值对象用于将检索评分透传到应用层 / 接口层，供前端展示「语义相似度」。
 * </p>
 */
public record ScoredMemory(Memory memory, double vectorSimilarity, int keywordHits, double combinedScore) {
}