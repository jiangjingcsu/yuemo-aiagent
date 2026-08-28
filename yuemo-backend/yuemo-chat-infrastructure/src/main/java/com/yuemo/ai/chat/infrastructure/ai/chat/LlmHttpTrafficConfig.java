package com.yuemo.ai.chat.infrastructure.ai.chat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;

import org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.reactive.ClientHttpRequest;
import org.springframework.http.client.reactive.ClientHttpRequestDecorator;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.WebClient;

import org.reactivestreams.Publisher;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * LLM HTTP 通信流量拦截配置。
 *
 * <p>
 * 在 HTTP 层拦截真正发往 LLM 的<b>请求 body</b>与<b>响应 body</b>，按日期聚合到
 * {@code ~/.yuemoagent/logs/llm-http/llm-http-<日期>.log}。 每条请求/响应用 REQUEST/RESPONSE 分隔符标记包裹，
 * 不维护 turn 生命周期（无 TURN START/END 标记）。覆盖三条链路：
 * <ul>
 * <li>OpenAI兼容模型（OkHttp）：通过 {@link OpenAiHttpClientBuilderCustomizer} bean 注入 OkHttp Interceptor</li>
 * <li>Ollama 同步（RestClient）：由 {@link ChatModelRegistry} 构建时调用
 * {@link #customize(RestClient.Builder)} 注入拦截器</li>
 * <li>Ollama 流式（WebClient）：由 {@link ChatModelRegistry} 构建时调用
 * {@link #customize(WebClient.Builder)} 注入过滤器</li>
 * </ul>
 *
 * <p>
 * <b>日志文件定位</b>：{@link LlmHttpTrafficLogger#logRequest}/{@link LlmHttpTrafficLogger#logResponse}
 * 每次调用自行按当天日期确定日志文件路径（{@code WorkspaceLayout.llmHttpLogFile(LocalDate.now())}），
 * 不依赖任何 turn 状态。本配置中的拦截器只负责调用这两个方法追加 REQUEST/RESPONSE 段。
 * </p>
 *
 * <p>
 * <b>响应读取方式</b>：
 * <ul>
 * <li>OkHttp：{@code ResponseBody.string()} 一次性读取（消费原始 body），用 {@code ResponseBody.create}
 * 重构可重复读的 body 返回下游。SSE 流会阻塞到流结束（在 OkHttp 异步线程上，可接受）。</li>
 * <li>RestClient：{@code getBody().readAllBytes()} 一次性读取，用 {@link BufferedClientHttpResponse} 包装
 * 使 body 可重复读。</li>
 * <li>WebClient：用 {@code response.mutate().body(Function)} 装饰响应 Flux，
 * doOnNext 累积 chunk，doFinally 一次性保存，原样透传给下游。</li>
 * </ul>
 *
 * <p>
 * <b>URL 过滤</b>：所有拦截器先判断 {@link LlmHttpTrafficLogger#isLlmChatEndpoint(URI)}，非 LLM 端点直接放行，
 * 避免影响其他 HTTP 调用。
 *
 * <p>
 * <b>开关</b>：{@code chat.debug.llmHttpEnabled=false}（经 {@link LlmHttpTrafficLogger#isEnabled()} 动态读取）时拦截器直接放行，零开销。
 *
 * <p>
 * <b>为何不使用 RestClientCustomizer/WebClientCustomizer bean</b>：Spring Boot 4.1 将这两个类拆到了
 * {@code spring-boot-restclient}/{@code spring-boot-webclient} 独立模块，infrastructure 模块未引入；
 * 且手工构建 ChatModel 时 Spring Boot 自动配置的 builder bean 不一定存在，customizer 无法自动应用。
 * 故改为暴露 {@code customize} 方法，由 {@link ChatModelRegistry} 显式调用，零额外依赖。
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     subgraph OpenAI["OpenAI兼容（OkHttp）"]
 *         OA["openAiHttpClientCustomizer bean"] --> OB["ChatModelRegistry 注入 List"]
 *         OB --> OC["YuemoOpenAiChatModel.Builder.httpClientBuilderCustomizers"]
 *         OC --> OD["OkHttp Interceptor 拦截请求+响应 body"]
 *     end
 *     subgraph OllamaSync["Ollama 同步（RestClient）"]
 *         SA["ChatModelRegistry 注入 LlmHttpTrafficConfig"] --> SB["customize(RestClient.Builder)"]
 *         SB --> SC["ClientHttpRequestInterceptor 拦截请求+响应 body"]
 *     end
 *     subgraph OllamaStream["Ollama 流式（WebClient）"]
 *         WA["ChatModelRegistry 注入 LlmHttpTrafficConfig"] --> WB["customize(WebClient.Builder)"]
 *         WB --> WD["ExchangeFilterFunction 拦截请求+响应 body\n聚合 chunk 后一次性保存"]
 *     end
 *     OD --> R["LlmHttpTrafficLogger 追加 REQUEST/RESPONSE 段到日志文件\n~/.yuemoagent/logs/llm-http/llm-http-&lt;日期&gt;.log"]
 *     SC --> R
 *     WD --> R
 * ```
 * @formatter:on
 */
@Configuration
public class LlmHttpTrafficConfig {

	private final LlmHttpTrafficLogger logger;

	public LlmHttpTrafficConfig(LlmHttpTrafficLogger logger) {
		this.logger = logger;
	}

	// ===== 1. OpenAI兼容（OkHttp）=====

	/**
	 * OpenAI HTTP 客户端定制器：注册 OkHttp Interceptor（LLM 流量审计）。
	 *
	 * <p>
	 * Spring AI 2.0 OpenAI 模块使用官方 SDK（OkHttp），通过此 Customizer 注入。 需在
	 * {@link ChatModelRegistry} 构建时调用
	 * {@code YuemoOpenAiChatModel.Builder.httpClientBuilderCustomizers(List)} 显式传入才会生效。
	 * </p>
	 * <p>
	 * 注册一个拦截器：
	 * <ul>
	 * <li>{@link #okHttpLoggingInterceptor()}：记录请求体到独立 JSON 文件（开发排障）</li>
	 * </ul>
	 * </p>
	 * <p>
	 * 超时配置不在此设置：由 {@link ChatModelRegistry} 通过
	 * {@code OpenAiChatOptions.builder().timeout()} 传入， 它会成为 per-request timeout 并在
	 * {@code SpringAiOpenAiHttpClient.newCall()} 中覆盖 OkHttpClient 的全部超时项。
	 * </p>
	 */
	@Bean
	OpenAiHttpClientBuilderCustomizer openAiHttpClientCustomizer() {
		return builder -> builder.interceptor(okHttpLoggingInterceptor());
	}

	/**
	 * OkHttp 拦截器：记录请求体 + 响应体到 turn 日志文件。
	 *
	 * <p>
	 * 请求体读取后用 {@link RequestBody#create} 重新构造可重复读的 body，避免原始 RequestBody 为
	 * one-shot（isOneShot=true）时 {@code chain.proceed} 二次 {@code writeTo} 失败。
	 * </p>
	 * <p>
	 * 响应体用 {@link ResponseBody#string()} 一次性读取（会消费并关闭原始 body），再用
	 * {@link ResponseBody#create} 重构可重复读的 body 返回给下游。 对于流式响应（SSE），{@code string()}
	 * 会阻塞直到整个流结束 —— 这在 OkHttp 异步线程上是可接受的（不阻塞主线程），且仅在 {@code enabled=true}（开发排障）时触发。
	 * </p>
	 */
	private Interceptor okHttpLoggingInterceptor() {
		return chain -> {
			Request request = chain.request();
			URI uri = request.url().uri();
			if (!logger.isEnabled() || !LlmHttpTrafficLogger.isLlmChatEndpoint(uri)) {
				return chain.proceed(request);
			}

			// 请求体：读取后用 RequestBody.create 重新构造可重复读的 body
			RequestBody originalBody = request.body();
			String reqBody = readOkHttpRequestBody(originalBody);
			logger.logRequest(request.method(), uri, reqBody);

			Request newRequest = request;
			if (originalBody != null && reqBody != null) {
				RequestBody repeatableBody = RequestBody.create(reqBody, originalBody.contentType());
				newRequest = request.newBuilder().method(request.method(), repeatableBody).build();
			}

			Response response = chain.proceed(newRequest);

			// 响应体：string() 消费并关闭原始 body，需用 ResponseBody.create 重构返回给下游
			ResponseBody respBody = response.body();
			if (respBody != null) {
				String respBodyStr = respBody.string();
				logger.logResponse(uri, respBodyStr);
				MediaType contentType = respBody.contentType();
				ResponseBody newRespBody = ResponseBody.create(respBodyStr, contentType);
				response = response.newBuilder().body(newRespBody).build();
			}

			return response;
		};
	}

	/** 读取 OkHttp RequestBody 为字符串（一次性，不影响原始 body） */
	private static String readOkHttpRequestBody(RequestBody body) throws IOException {
		if (body == null) {
			return null;
		}
		Buffer buffer = new Buffer();
		body.writeTo(buffer);
		return buffer.readUtf8();
	}

	// ===== 2. Ollama 同步（RestClient）=====

	/**
	 * 对 RestClient.Builder 注入 LLM 流量审计拦截器（供 ChatModelRegistry 构建 OllamaApi 时调用）。
	 *
	 * <p>
	 * {@code enabled=false} 时不加拦截器，零开销。
	 */
	public void customize(RestClient.Builder builder) {
		if (!logger.isEnabled()) {
			return;
		}
		builder.requestInterceptor(restClientLoggingInterceptor());
	}

	/**
	 * RestClient 拦截器：记录请求体 + 响应体。
	 * <p>
	 * 请求体直接从 byte[] 参数读取；响应体读取后用匿名 {@link ClientHttpResponse} 包装， {@code getBody()}
	 * 返回基于缓存 byte[] 的 {@link ByteArrayInputStream}，可重复读。
	 * </p>
	 */
	private ClientHttpRequestInterceptor restClientLoggingInterceptor() {
		return (request, body, execution) -> {
			URI uri = request.getURI();
			if (!logger.isEnabled() || !LlmHttpTrafficLogger.isLlmChatEndpoint(uri)) {
				return execution.execute(request, body);
			}

			// 请求体：body 参数就是请求 body 的 byte[]（按 Spring 7 JSpecify @NullMarked 契约非空）
			logger.logRequest("POST", uri, new String(body, StandardCharsets.UTF_8));

			ClientHttpResponse response = execution.execute(request, body);
			// 响应体：一次性读取后缓存到 byte[]，包装 response 使 body 可重复读
			byte[] respBytes = response.getBody().readAllBytes();
			logger.logResponse(uri, new String(respBytes, StandardCharsets.UTF_8));

			return new BufferedClientHttpResponse(response, respBytes);
		};
	}

	// ===== 3. Ollama 流式（WebClient）=====

	/**
	 * 对 WebClient.Builder 注入 LLM 流量审计过滤器（供 ChatModelRegistry 构建 OllamaApi 时调用）。
	 *
	 * <p>
	 * {@code enabled=false} 时不加过滤器，零开销。
	 */
	public void customize(WebClient.Builder builder) {
		if (!logger.isEnabled()) {
			return;
		}
		builder.filter(webClientLoggingFilter());
	}

	/**
	 * WebClient 过滤器：请求体 + 响应体聚合所有 chunk 后一次性保存到 turn 文件。
	 *
	 * <p>
	 * <b>请求方向</b>：通过 {@link ClientHttpRequestDecorator} 装饰底层 request，重写
	 * {@code writeWith}， 在 {@code doOnNext} 累积 DataBuffer，{@code doFinally} 一次性保存完整请求体。
	 * </p>
	 * <p>
	 * <b>响应方向</b>：用 {@link ClientResponse#from} + {@link BodyInserters#fromDataBuffers}
	 * 装饰响应 body 的 {@link Flux}，在 {@code doOnNext} 累积 DataBuffer，{@code doFinally}
	 * 一次性保存完整响应体， 原样透传给下游消费。天花板：完整响应体缓存在内存中（SSE 流可能较大），但仅开发排障启用，可接受。
	 * </p>
	 */
	private ExchangeFilterFunction webClientLoggingFilter() {
		return (request, next) -> {
			URI uri = request.url();
			if (!logger.isEnabled() || !LlmHttpTrafficLogger.isLlmChatEndpoint(uri)) {
				return next.exchange(request);
			}

			// 请求体：聚合所有 DataBuffer 后一次性保存
			ClientRequest tappedRequest = ClientRequest.from(request).body((httpRequest, hints) -> {
				ClientHttpRequest decorated = new ClientHttpRequestDecorator(httpRequest) {
					@Override
					public Mono<Void> writeWith(Publisher<? extends DataBuffer> body) {
						StringBuilder requestBody = new StringBuilder();
						Flux<? extends DataBuffer> tapped = Flux.from(body)
							.doOnNext(buffer -> requestBody.append(readDataBuffer(buffer)))
							.doFinally(signal -> {
								if (!requestBody.isEmpty()) {
									logger.logRequest("POST", uri, requestBody.toString());
								}
							});
						return super.writeWith(tapped);
					}
				};
				return request.body().insert(decorated, hints);
			}).build();

			// 响应体：用 mutate().body(Function) 装饰响应 Flux，累积 chunk 后一次性保存，原样透传给下游
			// ponytail: Spring 7 的 ClientResponse.Builder.body 接收装饰器函数，下游订阅时才触发，零中间缓存
			return next.exchange(tappedRequest).map(response -> {
				StringBuilder responseBody = new StringBuilder();
				return response.mutate()
					.body(original -> original.doOnNext(buffer -> responseBody.append(readDataBuffer(buffer)))
						.doFinally(signal -> {
							if (!responseBody.isEmpty()) {
								logger.logResponse(uri, responseBody.toString());
							}
						}))
					.build();
			});
		};
	}

	/**
	 * 非消费式读取 DataBuffer 内容为字符串（不移动读位置，不 release）。
	 * <p>
	 * ponytail: Spring Framework 7.0 已弃用 {@link DataBuffer#toByteBuffer()} 与
	 * {@link DataBuffer#toByteBuffer(int, int)}，推荐使用
	 * {@link DataBuffer#readableByteBuffers()} 返回的 {@link DataBuffer.ByteBufferIterator}。
	 * 但当前用例是「非消费式一次性读取完整缓冲区为字符串」， 迭代器模式反而引入更多样板代码与 try-with-resources 复杂度；且本方法仅在
	 * {@code doOnNext} 中读取单个 DataBuffer chunk，性能不是瓶颈。后续如需迁移到迭代器模式可整体重构。
	 * </p>
	 */
	@SuppressWarnings("deprecation")
	private static String readDataBuffer(DataBuffer buffer) {
		ByteBuffer bb = buffer.toByteBuffer();
		byte[] bytes = new byte[bb.remaining()];
		bb.get(bytes);
		return new String(bytes, StandardCharsets.UTF_8);
	}

	/**
	 * 包装 {@link ClientHttpResponse} 使 body 可重复读。
	 * <p>
	 * 原始 response 的 body 是一次性 InputStream，读取后无法重放。本类把 body 缓存到 byte[]， {@code getBody()}
	 * 每次返回新的 {@link ByteArrayInputStream}，下游可重复读取。 其他方法（getStatusCode/getHeaders 等）委托给原始
	 * response。
	 * </p>
	 */
	private static final class BufferedClientHttpResponse implements ClientHttpResponse {

		private final ClientHttpResponse delegate;

		private final byte[] body;

		BufferedClientHttpResponse(ClientHttpResponse delegate, byte[] body) {
			this.delegate = delegate;
			this.body = body;
		}

		@Override
		public InputStream getBody() {
			return new ByteArrayInputStream(body);
		}

		@Override
		public HttpHeaders getHeaders() {
			return delegate.getHeaders();
		}

		@Override
		public HttpStatusCode getStatusCode() throws IOException {
			return delegate.getStatusCode();
		}

		@Override
		public String getStatusText() throws IOException {
			return delegate.getStatusText();
		}

		@Override
		public void close() {
			delegate.close();
		}

	}

}
