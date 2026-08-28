package com.yuemo.ai.chat.domain.port.asr;

/**
 * 流式 ASR 服务提供者端口 —— 语音模式专用。
 * <p>
 * 与同步 {@link AsrProvider} 平级独立（不继承不实现）。文本模式继续用 {@link AsrProvider}（同步一次性
 * 返回），语音模式用本端口（异步增量回调）。
 * </p>
 * <p>
 * 语义契约：
 * <ul>
 * <li>{@code transcribe} 启动后异步执行，立即返回 {@link AsrStreamHandle}（非阻塞）</li>
 * <li>partial 回调可能多次触发，每次携带当前累积的识别文本（全量替换语义）</li>
 * <li>final 回调仅触发一次，之后不再有回调</li>
 * <li>失败时调 failed 回调，之后不再有 partial/final 回调</li>
 * </ul>
 * </p>
 */
public interface AsrStreamProvider {

	/**
	 * 启动流式转写（异步）。
	 * @param request 转录请求（音频 URL 或 base64）
	 * @param modelKey 模型标识（匹配 {@code AsrProviderDefinition.models} Map 的 key）
	 * @param callback 转写回调（partial/final/failed）
	 * @return 流式句柄（供打断时 cancel）
	 */
	AsrStreamHandle transcribe(AsrRequest request, String modelKey, AsrStreamCallback callback);

}