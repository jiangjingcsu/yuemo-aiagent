package com.yuemo.ai.chat.domain.model.configuration;

/**
 * Embedding 测试结果值对象（设置页「测试」按钮返回）。
 * <p>
 * 对测试文本 embed 一次，返回向量维度、前 {@link #SAMPLE_SIZE} 维分量与耗时， 既验证 provider 连通性，又直观展示
 * 向量语义。由接口层序列化返回前端。
 * </p>
 *
 * @param dimensions 完整向量维度（如 1024）
 * @param sample 前 {@link #SAMPLE_SIZE} 维向量分量（不足 10 维时截断为实际长度）
 * @param costMs 请求耗时（毫秒）
 */
public record EmbeddingTestResult(int dimensions, float[] sample, long costMs) {

	/** 测试结果返回的向量前 N 维分量数 */
	public static final int SAMPLE_SIZE = 10;

}
