package com.yuemo.ai.chat.infrastructure.memory.store;

import org.springframework.ai.chroma.vectorstore.ChromaApi;
import org.springframework.ai.util.JacksonUtils;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

/**
 * Chroma HTTP 客户端工厂 — 统一构建 {@link ChromaApi}（baseUrl + keyToken）。
 * <p>
 * 从 {@link MemoryVectorStoreConfig} 与 {@link MemoryStoreProbe} 中抽取的共用构建逻辑：两处此前各写一份
 * {@code new ChromaApi(url, restClientBuilder, jsonMapper)} + {@code withKeyToken}，且导致
 * store 管理器 构造器泄漏 Chroma 的 HTTP/JSON 技术依赖。本工厂收敛后，消费方只依赖单一入口，改动 Chroma 客户端装配只需动一处。
 * </p>
 * <p>
 * 装配自包含：{@code RestClient} 用 {@link RestClient#builder()} 静态自建，JSON 用
 * {@link JacksonUtils#getDefaultJsonMapper()}（项目统一 Jackson 3 取法）。两者都不依赖容器 bean —— 项目不引入
 * Spring Boot 4.1 的 RestClientAutoConfiguration，无 {@code RestClient.Builder} bean；此前的
 * {@code @Lazy} 正是掩盖了「bean 不存在」，仅因 Chroma 默认未启用而从未暴露。
 * </p>
 */
@Component
public class ChromaClientFactory {

	/**
	 * 构建 Chroma HTTP 客户端。
	 * @param baseUrl Chroma 服务地址（可为空，由 ChromaApi 兜底默认）
	 * @param keyToken 静态 API Token（可为空）
	 * @return 配置好连接参数的 ChromaApi
	 */
	public ChromaApi create(String baseUrl, String keyToken) {
		ChromaApi api = new ChromaApi(baseUrl, RestClient.builder(), JacksonUtils.getDefaultJsonMapper());
		if (StringUtils.hasText(keyToken)) {
			api.withKeyToken(keyToken);
		}
		return api;
	}

}
