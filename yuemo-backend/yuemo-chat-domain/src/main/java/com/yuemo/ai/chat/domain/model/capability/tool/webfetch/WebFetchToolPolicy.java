package com.yuemo.ai.chat.domain.model.capability.tool.webfetch;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Set;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;

/**
 * WebFetch 工具决策策略（分离决策逻辑与聚合根状态，决策规则不依赖 Tool 实例字段）。
 * <p>
 * 封装 WebFetch 的领域决策规则：url 非空检查、URL 协议校验（防 SSRF，仅允许 http/https）、format 取值校验、
 * timeout 范围校验。 返回 {@link WebFetchDecision}（携带执行参数）或 {@link Reject}（携带拒绝原因）。 真正的
 * HTTP 抓取与 HTML 解析由 infrastructure 层的 {@code WebFetchToolExecutor} 执行。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：决策层不做 IO 操作（不做 DNS 解析、不发 HTTP 请求）。 完整的 SSRF 防护（DNS 解析后检查
 * 内网/保留地址）需要 IO，由 executor 处理；决策层仅做纯逻辑的协议白名单校验（拒绝 file://、ftp:// 等）。
 * </p>
 *
 * <p>
 * 决策流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["decide(tool, req)"] --> B{"url 非空?"}
 *     B -- 否 --> R1["Reject(url 不能为空)"]
 *     B -- 是 --> C["URI 解析"]
 *     C --> D{"scheme 为 http/https?"}
 *     D -- 否 --> R2["Reject(仅支持 http/https)"]
 *     D -- 是 --> E{"host 非空?"}
 *     E -- 否 --> R3["Reject(缺少有效主机名)"]
 *     E -- 是 --> F{"format 合法?"}
 *     F -- 否 --> R4["Reject(format 非法值)"]
 *     F -- 是 --> G{"timeout 合法?"}
 *     G -- 否 --> R5["Reject(timeout 必须 > 0)"]
 *     G -- 是 --> H{"filter 合法?"}
 *     H -- 否 --> R6["Reject(filter 非法值)"]
 *     H -- 是 --> I["FetchUrl(url, format, timeout, filter, query)"]
 * ```
 * @formatter:on
 */
public class WebFetchToolPolicy implements ToolPolicy<WebFetchInput, WebFetchDecision> {

	/** 允许的 URL 协议白名单（小写，防 SSRF：拒绝 file://、ftp:// 等非 http/https 协议） */
	private static final Set<String> ALLOWED_SCHEMES = Set.of("http", "https");

	/** 允许的 format 取值（小写） */
	private static final Set<String> ALLOWED_FORMATS = Set.of("markdown", "text", "html");

	/** 允许的 filter 取值（小写；none=不过滤，pruning=启发式剪枝，bm25=相关性过滤） */
	private static final Set<String> ALLOWED_FILTERS = Set.of("none", "pruning", "bm25");

	/** timeout 下限（毫秒，与 OkHttp 语义对齐：必须为正数） */
	private static final int TIMEOUT_MIN_MS = 1;

	/**
	 * WebFetch 的权限匹配输入为 url，供 PermissionRule.matchesPattern 匹配 URL 模式（如域名白/黑名单）。
	 */
	@Override
	public String extractPermissionInput(WebFetchInput input) {
		return input == null ? null : input.url();
	}

	/**
	 * 领域决策：URL 协议校验 + 参数校验（纯逻辑，无 IO）。
	 * <p>
	 * 不做任何 IO 操作（不解析 DNS、不发 HTTP 请求）。DNS 解析后的内网地址检查（SSRF 深层防护）由 executor 处理，因
	 * InetAddress.getAllByName 是阻塞 IO。
	 * </p>
	 * @param tool 工具聚合根（当前 WebFetch 决策不读 tool 状态，保留参数为接口契约）
	 * @param req 强类型工具调用请求
	 * @return {@link WebFetchDecision}（允许执行）或 {@link Reject}（拒绝执行）
	 */
	@Override
	public Decision decide(Tool tool, ToolCallRequest<WebFetchInput> req) {
		WebFetchInput in = req.input();

		// 1. url 非空检查（inputschema.json 声明 url 为 required）
		if (in.url() == null || in.url().isBlank()) {
			return new Reject("错误: url 参数不能为空");
		}

		// 2. URL 协议白名单校验（防 SSRF：拒绝 file://、ftp:// 等非 http/https 协议）
		URI uri;
		try {
			uri = new URI(in.url());
		}
		catch (URISyntaxException e) {
			return new Reject("错误: URL 格式无效: " + e.getMessage());
		}
		String scheme = uri.getScheme();
		if (scheme == null || !ALLOWED_SCHEMES.contains(scheme.toLowerCase(Locale.ROOT))) {
			return new Reject("错误: 仅支持 http/https 协议，拒绝: " + scheme);
		}
		String host = uri.getHost();
		if (host == null || host.isBlank()) {
			return new Reject("错误: URL 缺少有效主机名");
		}

		// 3. format 取值校验（null/空白默认 markdown；有值时必须在允许集合内）
		String format = (in.format() == null || in.format().isBlank()) ? "markdown"
				: in.format().toLowerCase(Locale.ROOT);
		if (!ALLOWED_FORMATS.contains(format)) {
			return new Reject("错误: format 非法值: " + in.format() + "，允许: " + ALLOWED_FORMATS);
		}

		// 4. timeout 范围校验（null 透传，executor 用配置默认值；有值时必须 > 0）
		if (in.timeout() != null && in.timeout() < TIMEOUT_MIN_MS) {
			return new Reject("错误: timeout 必须 >= " + TIMEOUT_MIN_MS + " 毫秒: " + in.timeout());
		}

		// 5. filter 取值校验（null/空白默认 none；有值时必须在小写归一化后位于允许集合内）
		String filter = (in.filter() == null || in.filter().isBlank()) ? "none" : in.filter().toLowerCase(Locale.ROOT);
		if (!ALLOWED_FILTERS.contains(filter)) {
			return new Reject("错误: filter 非法值: " + in.filter() + "，允许: " + ALLOWED_FILTERS);
		}

		// 6. query 透传（可选不校验；bm25 策略缺失时由 executor 用页面元数据兜底）
		// 7. 透传 timeout 原值（null 由 executor 兜底），url 用原始字符串（保留 LLM 输入）
		return new WebFetchDecision.FetchUrl(in.url(), format, in.timeout(), filter, in.query());
	}

}
