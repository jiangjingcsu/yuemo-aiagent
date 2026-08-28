package com.yuemo.ai.chat.infrastructure.ai.chat;

import java.net.URI;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.infrastructure.config.BusinessConfigHolder;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;
import com.yuemo.ai.chat.infrastructure.log.ExtraLogExecutor;

import lombok.extern.slf4j.Slf4j;

/**
 * 仅仅为了测试 记录LLM http的信息。
 * LLM HTTP 通信流量审计门面：记录发往 LLM 的 HTTP 请求 body 与 LLM 返回的响应 body。
 *
 * <p>
 * <b>统一异步落盘</b>：本类只负责「启用开关 + 端点过滤 + 段落组装」，实际文件写入统一委托给
 * {@link ExtraLogExecutor}（与额外日志共用同一异步写线程，按日期分文件追加到
 * {@code ~/.yuemoagent/logs/llm-http/llm-http-<日期>.log}）。REQUEST/RESPONSE 由 HTTP 拦截器按时间顺序
 * 提交，异步单写线程串行落盘，天然保序且不阻塞拦截线程。
 * </p>
 *
 * <p>
 * <b>URL 过滤</b>：拦截器侧用 {@link #isLlmChatEndpoint(URI)} 过滤，只记录 LLM chat 端点（path 含 {@code /chat}
 * 或 {@code /messages}），避免影响非 LLM 的 HTTP 调用。
 * </p>
 *
 * <p>
 * <b>输出控制</b>：总开关由 {@code chat.debug.llmHttpEnabled} 控制（生产关闭、开发/排障打开），经
 * {@link BusinessConfigHolder} 合并结果动态读取。关闭时
 * {@code logRequest}/{@code logResponse} 立即返回，不产生任何入队/落盘开销。
 * 可进一步用 {@code chat.debug.llmHttpRequestEnabled}/{@code chat.debug.llmHttpResponseEnabled} 独立控制
 * request/response 是否落盘（前者仅影响 REQUEST 段、后者仅影响 RESPONSE 段，均需在总开关为 true 时生效）。
 * </p>
 *
 * <p>
 * <b>body 原样输出</b>：请求/响应 body 不做 JSON 美化，直接以原始格式单段写入，便于直接查看/对比。
 * </p>
 *
 * <p>
 * <b>并发安全</b>：单写线程串行化全部写入，REQUEST/RESPONSE 追加顺序符合真实调用顺序，任意线程并发提交不产生交错损坏。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     J["logRequest / logResponse"] --> K{"总开关 enabled? body 非空?\n（请求另看 llmHttpRequestEnabled，响应另看 llmHttpResponseEnabled）"}
 *     K -- 否 --> Z["立即返回"]
 *     K -- 是 --> L["组装段落文本（METHOD/URL + 原样 body）"]
 *     L --> M["ExtraLogExecutor.record(LLM_HTTP, ...) 异步入队"]
 *     M --> Z
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class LlmHttpTrafficLogger {

	/** 系统换行符（跨平台一致） */
	private static final String LINE_SEPARATOR = System.lineSeparator();

	/** 是否启用，供拦截器在组装参数前短路判断；动态读取业务配置快照，前端 toggle（settings.json）即时生效 */
	private final BusinessConfigHolder configHolder;

	/** 统一异步日志执行器：实际文件写入由它完成（与额外日志共用同一写线程） */
	private final ExtraLogExecutor extraLogExecutor;

	public LlmHttpTrafficLogger(BusinessConfigHolder configHolder, ExtraLogExecutor extraLogExecutor) {
		this.configHolder = configHolder;
		this.extraLogExecutor = extraLogExecutor;
	}

	/**
	 * 是否启用 LLM HTTP 流量审计（动态读取合并后的 {@code chat.debug.llmHttpEnabled}）。
	 * <p>
	 * 数据源是 {@link BusinessConfigHolder#current()}（yml 默认 + settings.json 覆盖项合并结果）， 与前端
	 * toggle 写入的 {@code settings.json} 同源，故切换即时生效、无需重启。
	 * </p>
	 */
	public boolean isEnabled() {
		return configHolder.current().chat().debug().llmHttpEnabled();
	}

	/**
	 * 是否记录 LLM HTTP 请求 body（总开关 + 请求独立开关双重要求）。
	 * <p>
	 * 请求独立开关留空视为不记录（与「留空用默认」语义一致：默认值由 yml 提供为 true）。
	 * </p>
	 */
	public boolean isRequestEnabled() {
		ChatSettings.Debug debug = configHolder.current().chat().debug();
		return debug.llmHttpEnabled() && Boolean.TRUE.equals(debug.llmHttpRequestEnabled());
	}

	/**
	 * 是否记录 LLM HTTP 响应 body（总开关 + 响应独立开关双重要求）。
	 * <p>
	 * 响应独立开关留空视为不记录（与「留空用默认」语义一致：默认值由 yml 提供为 true）。
	 * </p>
	 */
	public boolean isResponseEnabled() {
		ChatSettings.Debug debug = configHolder.current().chat().debug();
		return debug.llmHttpEnabled() && Boolean.TRUE.equals(debug.llmHttpResponseEnabled());
	}

	/**
	 * 判断 URL 是否为 LLM chat 端点。
	 *
	 * <p>
	 * 各协议的 chat 端点 path：OpenAI/DeepSeek {@code /chat/completions}、Ollama
	 * {@code /api/chat}。 统一用 path 含 {@code /chat} 或 {@code /messages} 匹配。
	 * </p>
	 */
	public static boolean isLlmChatEndpoint(URI uri) {
		if (uri == null) {
			return false;
		}
		String path = uri.getPath();
		return path != null && (path.contains("/chat") || path.contains("/messages"));
	}

	/**
	 * 记录 HTTP 请求体（发往 LLM 的原始 JSON body），异步追加到当天日志文件。
	 * <p>
	 * body 为 null/空时立即返回。
	 * </p>
	 * @param method HTTP 方法（如 POST）
	 * @param url 请求 URL
	 * @param body 请求 body 原始 JSON 字符串
	 */
	public void logRequest(String method, URI url, String body) {
		logHttpSection("REQUEST", method, url, body);
	}

	/**
	 * 记录 HTTP 响应体（LLM 返回的原始 JSON body 或 SSE 流聚合后的完整文本），异步追加到当天日志文件。
	 * <p>
	 * 与 {@link #logRequest} 对称，写入 RESPONSE 段。对于流式响应（SSE），拦截器需先聚合所有 chunk
	 * 后再调用本方法；本方法本身不处理流式聚合。
	 * </p>
	 * @param url 请求 URL（与对应 REQUEST 段一致，便于关联）
	 * @param body 响应 body 原始字符串（JSON 或 SSE 文本）
	 */
	public void logResponse(URI url, String body) {
		logHttpSection("RESPONSE", null, url, body);
	}

	/**
	 * 组装一个 HTTP 段（REQUEST/RESPONSE）并交给统一异步执行器落盘（不阻塞拦截线程）。
	 * <p>
	 * 段落内容为「METHOD/URL + 原样 body」，统一由 {@link ExtraLogExecutor} 追加时间戳与来源标记
	 * （{@code LlmHttpTrafficLogger#<label>}）后写入 {@code logs/llm-http/llm-http-<日期>.log}。
	 * </p>
	 */
	private void logHttpSection(String label, String method, URI url, String body) {
		// request/response 各自独立开关控制是否落盘（总开关在 request/response 判定中已并入）
		boolean record = "REQUEST".equals(label) ? isRequestEnabled() : isResponseEnabled();
		if (!record || body == null || body.isEmpty()) {
			return;
		}
		String line = (method != null) ? "METHOD=" + method + " URL=" + url : "URL=" + url;
		// body 原样输出，不做 JSON 美化（保持原始格式，便于直接查看/对比）
		String content = line + LINE_SEPARATOR + body;
		extraLogExecutor.record(WorkspaceLayout.LogTarget.LLM_HTTP, LlmHttpTrafficLogger.class, label, content);
	}

}
