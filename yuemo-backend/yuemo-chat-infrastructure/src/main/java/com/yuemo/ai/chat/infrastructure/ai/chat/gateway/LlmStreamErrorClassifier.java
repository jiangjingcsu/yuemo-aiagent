package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import java.util.HashMap;
import java.util.Map;

import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;

/**
 * LLM 流式错误归因分类器：从异常链根因提取并归一化为用户可读的 {@link ErrorInfo}。
 *
 * <p>
 * 设计要点：
 * </p>
 * <ul>
 * <li>通过异常类名字符串匹配，避免直接 import OkHttp/OpenAI SDK 内部类（如
 * {@code okhttp3.internal.http2.StreamResetException}）。OkHttp 的 internal 包是内部实现细节， import
 * 会让本项目与 OkHttp 内部结构强耦合，且未来 OkHttp 升级可能移位。</li>
 * <li>异常链根因（root cause）才是问题的真正来源，表层异常（如 {@code OpenAIIoException}）多为 SDK
 * 包装，对用户没有诊断价值。</li>
 * <li>错误码、消息、retryable 全部从 {@link AppError} 派生，本类不再持有任何字符串字面量常量。</li>
 * </ul>
 *
 * <p>
 * 已知根因分类（错误码 / 可重试 / 用户可读消息详见 {@link AppError} 的 LLM 流式错误分组）：
 * </p>
 * <table>
 * <tr>
 * <th>根因</th>
 * <th>AppError</th>
 * <th>可重试</th>
 * </tr>
 * <tr>
 * <td>HTTP/2 stream reset (CANCEL)</td>
 * <td>{@link AppError#LLM_STREAM_RESET}</td>
 * <td>是</td>
 * </tr>
 * <tr>
 * <td>OkHttp InterruptedIOException(timeout) / SocketTimeoutException / Reactor
 * TimeoutException</td>
 * <td>{@link AppError#LLM_TIMEOUT}</td>
 * <td>是</td>
 * </tr>
 * <tr>
 * <td>ConnectException / UnknownHostException / SSLException</td>
 * <td>{@link AppError#LLM_NETWORK_ERROR}</td>
 * <td>是</td>
 * </tr>
 * <tr>
 * <td>OpenAI SDK 5xx InternalServerException / InternalServerErrorException</td>
 * <td>{@link AppError#LLM_SERVER_ERROR}</td>
 * <td>是</td>
 * </tr>
 * <tr>
 * <td>OpenAI SDK 429 RateLimitException + rate_limit_exceeded</td>
 * <td>{@link AppError#LLM_RATE_LIMIT}</td>
 * <td>是</td>
 * </tr>
 * <tr>
 * <td>OpenAI SDK 429 + insufficient_quota</td>
 * <td>{@link AppError#LLM_INSUFFICIENT_QUOTA}</td>
 * <td>否</td>
 * </tr>
 * <tr>
 * <td>OpenAI SDK 401 UnauthorizedException</td>
 * <td>{@link AppError#LLM_AUTH_ERROR}</td>
 * <td>否</td>
 * </tr>
 * <tr>
 * <td>OpenAI SDK 403 PermissionDeniedException</td>
 * <td>{@link AppError#LLM_PERMISSION_DENIED}</td>
 * <td>否</td>
 * </tr>
 * <tr>
 * <td>OpenAI SDK 400 BadRequestException</td>
 * <td>{@link AppError#LLM_BAD_REQUEST}</td>
 * <td>否</td>
 * </tr>
 * <tr>
 * <td>OpenAI SDK 404 NotFoundException</td>
 * <td>{@link AppError#LLM_NOT_FOUND}</td>
 * <td>否</td>
 * </tr>
 * <tr>
 * <td>Jackson JSON 解析异常</td>
 * <td>{@link AppError#LLM_PARSE_ERROR}</td>
 * <td>否</td>
 * </tr>
 * <tr>
 * <td>其他</td>
 * <td>{@link AppError#LLM_UNKNOWN}</td>
 * <td>是</td>
 * </tr>
 * </table>
 */
public final class LlmStreamErrorClassifier {

	/** details map 的 key 常量 */
	private static final String KEY_ROOT_CAUSE_CLASS = "rootCauseClass";

	private static final String KEY_ROOT_CAUSE_MESSAGE = "rootCauseMessage";

	private LlmStreamErrorClassifier() {
	}

	/**
	 * 从异常链根因分类，返回用户可读的 {@link ErrorInfo}。
	 * <p>
	 * 错误码、消息、retryable 全部从 {@link AppError} 派生；details 携带根因类名和根因消息供日志诊断。
	 * </p>
	 * @param t LLM 流式调用抛出的异常（可能是包装异常，根因通过 getCause 链向下追溯）
	 * @return 包含友好消息、错误码、根因详情、可重试标记的 ErrorInfo
	 */
	public static ErrorInfo classify(Throwable t) {
		AppError ec = classifyErrorCode(t);
		Throwable root = rootCause(t);
		Map<String, Object> details = new HashMap<>();
		details.put(KEY_ROOT_CAUSE_CLASS, root.getClass().getName());
		details.put(KEY_ROOT_CAUSE_MESSAGE, root.getMessage() == null ? "" : root.getMessage());
		return ErrorInfo.from(ec, details);
	}

	/**
	 * 判断异常是否可重试。 供 advisor 在 onErrorResume 中调用，决定是否触发自动重试。
	 * <p>
	 * 通过 {@link AppError#retryable()} 判断错误码是否属于可重试错误。
	 * </p>
	 * @param t 异常
	 * @return true 表示值得重试（瞬时错误），false 表示不应重试（永久错误）
	 */
	public static boolean isRetryable(Throwable t) {
		return classifyErrorCode(t).retryable();
	}

	/**
	 * 从异常链根因归因到 {@link AppError}。
	 * <p>
	 * 内部方法，classify/isRetryable 复用。通过异常类名字符串匹配避免与 OkHttp/OpenAI SDK 内部类强耦合。
	 * </p>
	 * @param t 异常
	 * @return 归因后的 AppError（兜底返回 {@link AppError#LLM_UNKNOWN}）
	 */
	private static AppError classifyErrorCode(Throwable t) {
		Throwable root = rootCause(t);
		String className = root.getClass().getName();
		String rootMsg = root.getMessage() == null ? "" : root.getMessage();

		// HTTP/2 流被对端主动重置（服务端发送 RST_STREAM CANCEL 帧）
		// 典型场景：服务端合规审查中断生成 / 上游网关超时 / 模型推理异常
		if (className.endsWith("StreamResetException")) {
			return AppError.LLM_STREAM_RESET;
		}
		// OkHttp readTimeout 触发（InterruptedIOException 含 "timeout"）或 Socket 超时
		// 或 Reactor Flux.timeout() 触发（java.util.concurrent.TimeoutException）
		// ponytail: Reactor 的 TimeoutException 用于 advisor 层 chunkTimeout 检测，
		// 与 OkHttp 的 SocketTimeoutException 语义一致（都是「无数据到达」），统一归到 timeout。
		if ((className.endsWith("InterruptedIOException") && rootMsg.contains("timeout"))
				|| className.endsWith("SocketTimeoutException") || className.endsWith("TimeoutException")) {
			return AppError.LLM_TIMEOUT;
		}
		// 网络层异常：连接被拒绝 / DNS 解析失败 / SSL 握手失败
		if (className.endsWith("ConnectException") || className.endsWith("UnknownHostException")
				|| className.endsWith("SSLException")) {
			return AppError.LLM_NETWORK_ERROR;
		}
		// OpenAI SDK 5xx 内部服务错误
		// ponytail: OpenAI Java SDK 实际抛出的 5xx 异常类为
		// com.openai.errors.InternalServerException（无 "Error" 后缀），
		// 部分历史版本/衍生 SDK 可能使用 InternalServerErrorException，两种命名都需匹配，否则会落入 unknown 兜底分支，
		// 导致 retryable=false，与"5xx 可重试"的设计意图矛盾。
		if (className.endsWith("InternalServerErrorException") || className.endsWith("InternalServerException")) {
			return AppError.LLM_SERVER_ERROR;
		}
		// OpenAI SDK 429 限流：需要区分 rate_limit_exceeded（可重试）和 insufficient_quota（不可重试）
		// OpenAI 不用 402，余额不足也返回 429，通过 error.code 区分
		if (className.endsWith("RateLimitException")) {
			if (rootMsg.contains("insufficient_quota") || rootMsg.contains("billing details")) {
				return AppError.LLM_INSUFFICIENT_QUOTA;
			}
			return AppError.LLM_RATE_LIMIT;
		}
		// OpenAI SDK 401 鉴权失败
		if (className.endsWith("UnauthorizedException")) {
			return AppError.LLM_AUTH_ERROR;
		}
		// OpenAI SDK 403 权限不足
		if (className.endsWith("PermissionDeniedException")) {
			return AppError.LLM_PERMISSION_DENIED;
		}
		// OpenAI SDK 400 请求参数错误
		if (className.endsWith("BadRequestException")) {
			return AppError.LLM_BAD_REQUEST;
		}
		// OpenAI SDK 404 资源不存在
		if (className.endsWith("NotFoundException")) {
			return AppError.LLM_NOT_FOUND;
		}
		// JSON 解析异常：LLM 返回的数据不是合法 JSON / JSON 不完整
		if (className.contains("JsonProcessingException") || className.endsWith("JsonParseException")
				|| className.endsWith("JsonMappingException")) {
			return AppError.LLM_PARSE_ERROR;
		}
		// 兜底
		return AppError.LLM_UNKNOWN;
	}

	/**
	 * 提取异常链根因（防止自循环）。
	 * @param t 异常
	 * @return 异常链最底层的原因
	 */
	private static Throwable rootCause(Throwable t) {
		Throwable current = t;
		Throwable next;
		while ((next = current.getCause()) != null && next != current) {
			current = next;
		}
		return current;
	}

}
