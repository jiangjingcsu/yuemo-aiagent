/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.yuemo.ai.chat.laboratory.dashscope.api;

import java.util.HashMap;
import java.util.Map;

import com.yuemo.ai.chat.laboratory.dashscope.common.DashScopeApiConstants;

/**
 * DashScope API 工具类。
 * <p>
 * 提供请求头构建等通用方法。
 *
 * @author spring-ai-alibaba
 */
public final class ApiUtils {

	private ApiUtils() {
	}

	/**
	 * 构建 DashScope WebSocket 请求头。
	 * @param apiKey API 密钥
	 * @param isAsync 是否异步
	 * @param workSpaceId 工作空间 ID
	 * @param headers 额外请求头
	 * @return 请求头 Map
	 */
	public static Map<String, String> getMapContentHeaders(String apiKey, boolean isAsync, String workSpaceId,
			Map<String, String> headers) {
		Map<String, String> finalHeaders = new HashMap<>();

		if (apiKey != null) {
			finalHeaders.put("Authorization", "Bearer " + apiKey);
		}

		finalHeaders.put("Content-Type", "application/json");
		finalHeaders.put("Accept", "application/json");
		finalHeaders.put(DashScopeApiConstants.HEADER_OPENAPI_SOURCE, DashScopeApiConstants.SOURCE_FLAG);
		finalHeaders.put(DashScopeApiConstants.HEADER_X_ACCEL_BUFFERING, "no");

		if (workSpaceId != null) {
			finalHeaders.put(DashScopeApiConstants.HEADER_WORK_SPACE_ID, workSpaceId);
		}

		if (isAsync) {
			finalHeaders.put(DashScopeApiConstants.HEADER_ASYNC, DashScopeApiConstants.ENABLED);
		}

		if (headers != null) {
			finalHeaders.putAll(headers);
		}

		return finalHeaders;
	}

	/**
	 * 下载 OSS 预签名音频 URL 为字节数组（从正式模块 ProviderParamUtils 复制而来，实验代码自包含）。
	 * @param client JDK HttpClient
	 * @param timeout 下载超时
	 * @param audioUrl 音频 URL
	 * @return 音频字节数组
	 * @throws IllegalStateException 下载失败、非 200、或响应体为空时抛出
	 */
	public static byte[] downloadAudio(java.net.http.HttpClient client, java.time.Duration timeout, String audioUrl) {
		try {
			java.net.http.HttpResponse<byte[]> resp = client.send(java.net.http.HttpRequest.newBuilder()
				.uri(java.net.URI.create(audioUrl))
				.timeout(timeout)
				.GET()
				.build(), java.net.http.HttpResponse.BodyHandlers.ofByteArray());
			if (resp.statusCode() != 200) {
				throw new IllegalStateException("下载音频文件失败: status=" + resp.statusCode() + ", url=" + audioUrl);
			}
			byte[] data = resp.body();
			if (data == null || data.length == 0) {
				throw new IllegalStateException("下载音频文件为空: " + audioUrl);
			}
			return data;
		}
		catch (IllegalStateException e) {
			throw e;
		}
		catch (Exception e) {
			throw new IllegalStateException("下载音频文件异常: " + audioUrl, e);
		}
	}

}