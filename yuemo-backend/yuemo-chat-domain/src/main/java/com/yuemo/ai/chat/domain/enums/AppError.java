package com.yuemo.ai.chat.domain.enums;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 应用层错误码 —— HTTP API 业务错误 + SSE 业务事件错误。
 *
 * <p>
 * 消费者：前端 / 业务逻辑。场景：
 * </p>
 * <ul>
 * <li>HTTP API：参数错误、资源不存在、状态冲突等</li>
 * <li>SSE 业务事件：turn 编排失败、压缩失败、subagent 失败、LLM 流式错误等</li>
 * </ul>
 *
 * <p>
 * <b>特有字段</b>：{@code httpStatus} —— 在 HTTP API 场景下使用，SSE 场景下忽略（SSE 流已建立，无 HTTP
 * 状态码概念）。ponytail: 用 int 而非 Spring HttpStatus 保持 domain 零框架依赖，interface 层
 * GlobalExceptionHandler 通过 {@code ResponseEntity.status(int)} 重载直接消费。
 * </p>
 *
 * <p>
 * <b>分组</b>（按出口与场景）：
 * </p>
 * <ul>
 * <li>HTTP API 业务错误：参数错误/校验失败/资源不存在/状态冲突/默认模型未配置</li>
 * <li>SSE 业务事件错误：turn/compaction/subagent 编排失败</li>
 * <li>LLM 流式错误：由 {@code LlmStreamErrorClassifier} 从异常根因归因得到</li>
 * </ul>
 *
 * <p>
 * <b>唯一性校验</b>：static 块在类加载时严格校验 code 唯一，重复立即抛 {@link IllegalStateException}（快速失败）。
 * </p>
 */
public enum AppError implements ErrorDescriptor {

	// ============ HTTP API 业务错误 ============

	/** 请求参数错误（IllegalArgumentException 兜底） */
	BAD_REQUEST("app_bad_request", "请求参数错误: %s", false, 400),

	/** 参数校验失败（Bean Validation） */
	VALIDATION_ERROR("app_validation_error", "参数校验失败", false, 400),

	/** 必填参数缺失（WebFlux ServerWebInputException） */
	PARAM_MISSING("app_param_missing", "必填参数缺失: %s", false, 400),

	/** 请求体 JSON 解析失败 */
	JSON_PARSE_ERROR("app_json_parse_error", "请求体格式错误或字段类型不匹配", false, 400),

	/** 服务器内部错误（兜底，可重试） */
	INTERNAL_ERROR("app_internal_error", "服务器内部错误", true, 500),

	/** 工作区不存在 */
	WORKSPACE_NOT_FOUND("app_workspace_not_found", "工作区不存在: %s", false, 404),

	/** 会话不存在 */
	SESSION_NOT_FOUND("app_session_not_found", "会话不存在: %s", false, 404),

	/** 会话繁忙，当前 turn 未结束 */
	SESSION_BUSY("app_session_busy", "会话繁忙，当前 turn 未结束: %s", false, 409),

	/** Session 正在进行中，无法手动压缩 */
	SESSION_COMPACTING("app_session_compacting", "Session %s 正在进行中，无法手动压缩", false, 409),

	/** 会话状态不允许此操作（如已归档会话尝试 prompt/archive/切换 agent） */
	SESSION_NOT_ACTIVE("app_session_not_active", "会话状态不允许此操作，当前状态: %s", false, 409),

	/** 沙箱不可用（Docker 未启动/连接失败/容器创建失败，阻止 turn 启动或工具执行） */
	SANDBOX_UNAVAILABLE("app_sandbox_unavailable", "沙箱不可用: %s", false, 409),

	/** 未配置默认模型（软件配置错误，需用户在设置中配置 defaultModel） */
	DEFAULT_MODEL_NOT_CONFIGURED("app_default_model_not_configured", "未配置默认模型(defaultModel)，请在设置中配置后再创建会话", false, 500),

	/** 未配置默认 Agent（软件配置错误，需用户在设置中配置 defaultAgent） */
	DEFAULT_AGENT_NOT_CONFIGURED("app_default_agent_not_configured", "未配置默认 Agent(defaultAgent)，请在设置中配置后再创建会话", false,
			500),

	/** 飞书凭证校验失败（PATCH 开启通道/启用中变更凭证时原子验证不通过，拒绝落盘） */
	LARK_CREDENTIAL_INVALID("app_lark_credential_invalid", "飞书凭证校验失败: %s", false, 422),

	// ============ SSE 业务事件错误（turn/compact/subagent 编排失败）============

	/** 手动压缩被跳过（无内容可压缩） */
	COMPACT_SKIPPED("app_compact_skipped", "无内容可压缩", false, 409),

	/** 手动压缩失败（压缩内核异常，可重试） */
	COMPACT_FAILED("app_compact_failed", "上下文压缩失败，请稍后重试", true, 500),

	/** chatStream 启动阶段异常（promote/buildContext/gateway 构造失败，可重试） */
	TURN_STARTUP_FAILED("app_turn_startup_failed", "会话启动失败，请稍后重试", true, 500),

	/** turn 内存在失败的 step（endTurn 时根据 turnFailed 标记产出，可重试） */
	TURN_PARTIAL_FAILURE("app_turn_partial_failure", "turn 内存在失败的 step", true, 500),

	/** turn 因进程中断/崩溃未正常终结（listTurns 兜底 finalize） */
	TURN_TRUNCATED_BY_INCOMPLETE("app_turn_truncated_by_incomplete", "会话因服务中断未正常结束", false, 500),

	/** 子 Agent 执行超时（可重试） */
	SUBAGENT_TIMEOUT("app_subagent_timeout", "Agent 执行超时（%s 分钟）", true, 500),

	/** 子 Agent 执行失败（非超时，可重试） */
	SUBAGENT_FAILED("app_subagent_failed", "subagent 执行失败", true, 500),

	/** chatStream completion 异常兜底（gateway 已推 StepFailed，这里是 completion 兜底，可重试） */
	LLM_CALL_FAILED("app_llm_call_failed", "模型调用失败，请稍后重试", true, 500),

	// ============ LLM 流式错误（由 LlmStreamErrorClassifier 归因）============

	/** HTTP/2 流被对端重置（服务端 CANCEL，可重试） */
	LLM_STREAM_RESET("app_llm_stream_reset", "模型服务中断了响应，可能是生成被安全审查拦截或服务端异常，请稍后重试", true, 502),

	/** 模型响应超时（OkHttp readTimeout 或 Reactor Flux.timeout，可重试） */
	LLM_TIMEOUT("app_llm_timeout", "模型响应超时，请稍后重试或简化请求", true, 504),

	/** 网络层异常（连接拒绝/DNS 失败/SSL 握手失败，可重试） */
	LLM_NETWORK_ERROR("app_llm_network_error", "网络连接异常，请检查网络后重试", true, 502),

	/** OpenAI SDK 5xx 内部服务错误（可重试） */
	LLM_SERVER_ERROR("app_llm_server_error", "服务端错误，请稍后重试", true, 502),

	/** OpenAI SDK 429 限流（rate_limit_exceeded，可重试） */
	LLM_RATE_LIMIT("app_llm_rate_limit", "请求频率超限，请稍后重试", true, 429),

	/** OpenAI SDK 401 鉴权失败 */
	LLM_AUTH_ERROR("app_llm_auth_error", "API Key 无效，请检查配置", false, 401),

	/** OpenAI SDK 403 权限不足 */
	LLM_PERMISSION_DENIED("app_llm_permission_denied", "无访问权限，请检查账户配置", false, 403),

	/** OpenAI SDK 429 + insufficient_quota 账户余额不足 */
	LLM_INSUFFICIENT_QUOTA("app_llm_insufficient_quota", "账户余额不足，请充值后重试", false, 402),

	/** OpenAI SDK 400 请求参数错误 */
	LLM_BAD_REQUEST("app_llm_bad_request", "请求参数错误，请检查输入或模型配置", false, 400),

	/** OpenAI SDK 404 模型或资源不存在 */
	LLM_NOT_FOUND("app_llm_not_found", "模型或资源不存在，请检查模型名是否正确", false, 404),

	/** MCP Server 不存在 */
	MCP_SERVER_NOT_FOUND("app_mcp_server_not_found", "MCP server 不存在: %s", false, 404),

	/** LLM 响应 JSON 解析失败 */
	LLM_PARSE_ERROR("app_llm_parse_error", "LLM 返回数据格式异常，请稍后重试", false, 502),

	/** LLM 调用未知错误（兜底，可重试） */
	LLM_UNKNOWN("app_llm_unknown", "模型调用失败，请稍后重试", true, 502),

	/** 记忆存储引擎不可用（用户切换存储类型时探活失败，配置未写入，回退保留旧配置） */
	MEMORY_STORE_UNAVAILABLE("app_memory_store_unavailable", "存储引擎不可用: %s", false, 422),

	/** 记忆导入/导出与当前存储范式不匹配（document 模式不支持向量向 markdown/向量向导入导出） */
	MEMORY_IMPORT_EXPORT_MODE_INVALID("app_memory_import_export_mode_invalid", "当前存储范式不支持该导入/导出操作: %s", false, 409),

	/** 记忆内容超过单条长度上限（memory.max-content-length，防大段文本入库稀释召回质量与撑爆注入体积） */
	MEMORY_CONTENT_TOO_LONG("app_memory_content_too_long", "记忆内容超过单条长度上限（%d 字符），请精简后再保存", false, 400),

	;

	private static final Map<String, AppError> CODE_MAP;

	static {
		Map<String, AppError> map = new HashMap<>();
		for (AppError ec : values()) {
			AppError existing = map.put(ec.code(), ec);
			if (existing != null) {
				throw new IllegalStateException(
						"AppError code 重复: '" + ec.code() + "' 同时被 " + existing.name() + " 和 " + ec.name() + " 使用");
			}
		}
		CODE_MAP = Collections.unmodifiableMap(map);
	}

	private final String code;

	private final String messageTemplate;

	private final boolean retryable;

	private final int httpStatus;

	AppError(String code, String messageTemplate, boolean retryable, int httpStatus) {
		this.code = code;
		this.messageTemplate = messageTemplate;
		this.retryable = retryable;
		this.httpStatus = httpStatus;
	}

	@Override
	@JsonValue
	public String code() {
		return code;
	}

	@Override
	public String messageTemplate() {
		return messageTemplate;
	}

	@Override
	public boolean retryable() {
		return retryable;
	}

	/** 应用层特有：映射到 HTTP 状态码（供 GlobalExceptionHandler 使用，SSE 场景忽略） */
	public int httpStatus() {
		return httpStatus;
	}

	@JsonCreator
	public static AppError fromCode(String code) {
		AppError ec = CODE_MAP.get(code);
		if (ec == null) {
			throw new IllegalArgumentException("未知的 AppError 编码: " + code);
		}
		return ec;
	}

	/**
	 * 启动期自检：暴露所有已注册的 code 供测试或诊断使用。
	 * <p>
	 * ponytail: 仅用于 {@code AppErrorTest} 验证唯一性时的辅助读取，运行时无业务调用方。
	 * </p>
	 */
	public static Map<String, AppError> codeMap() {
		return CODE_MAP;
	}

}
