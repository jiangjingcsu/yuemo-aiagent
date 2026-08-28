package com.yuemo.ai.chat.infrastructure.util;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;

import com.yuemo.ai.chat.domain.model.audio.AudioRef;
import com.yuemo.ai.chat.domain.model.configuration.TtsModelDefinition;
import com.yuemo.ai.chat.domain.model.storage.StorageRef;
import com.yuemo.ai.chat.domain.port.asr.AsrRequest;
import com.yuemo.ai.chat.domain.port.storage.ObjectStoragePort;

import tools.jackson.databind.ObjectMapper;

/**
 * TTS/ASR Provider 通用参数解析工具。
 * <p>
 * 从 provider/model 的 {@code params} Map 中按 key 读取字符串/数值配置，并统一做 JSON 序列化。 抽取自
 * {@code VolcengineTtsProvider} 与 {@code VolcengineAsrProvider} 中重复的 getParam* 与
 * toJsonBytes 逻辑，避免两处复制粘贴。
 * </p>
 */
public final class ProviderParamUtils {

	private ProviderParamUtils() {
	}

	/**
	 * 从 params Map 取字符串值，null/空时返回默认值。
	 * @param params 参数 Map
	 * @param key 参数 key
	 * @param defaultValue 默认值
	 * @return 参数值；key 不存在或值为 null/空白时返回默认值
	 */
	public static String getParamString(Map<String, Object> params, String key, String defaultValue) {
		Object val = params.get(key);
		if (val == null) {
			return defaultValue;
		}
		String s = val.toString();
		return s.isBlank() ? defaultValue : s;
	}

	/**
	 * 从 params Map 取 int 值，null 时返回默认值。
	 * @param params 参数 Map
	 * @param key 参数 key
	 * @param defaultValue 默认值
	 * @return 参数值；key 不存在或值非法时返回默认值
	 */
	public static int getParamInt(Map<String, Object> params, String key, int defaultValue) {
		Object val = params.get(key);
		if (val instanceof Number n) {
			return n.intValue();
		}
		if (val instanceof String s && !s.isBlank()) {
			try {
				return Integer.parseInt(s);
			}
			catch (NumberFormatException ignored) {
			}
		}
		return defaultValue;
	}

	/**
	 * 从 params Map 取 double 值，null 时返回默认值。
	 * @param params 参数 Map
	 * @param key 参数 key
	 * @param defaultValue 默认值
	 * @return 参数值；key 不存在或值非法时返回默认值
	 */
	public static double getParamDouble(Map<String, Object> params, String key, double defaultValue) {
		Object val = params.get(key);
		if (val instanceof Number n) {
			return n.doubleValue();
		}
		if (val instanceof String s && !s.isBlank()) {
			try {
				return Double.parseDouble(s);
			}
			catch (NumberFormatException ignored) {
			}
		}
		return defaultValue;
	}

	/**
	 * 从 params Map 取 Integer 值，不存在时返回默认值（可为 null）。
	 * @param params 参数 Map
	 * @param key 参数 key
	 * @param defaultValue 默认值
	 * @return 参数值；key 不存在或值非法时返回默认值
	 */
	public static Integer getParamInteger(Map<String, Object> params, String key, Integer defaultValue) {
		Object val = params.get(key);
		if (val instanceof Number n) {
			return n.intValue();
		}
		if (val instanceof String s && !s.isBlank()) {
			try {
				return Integer.parseInt(s);
			}
			catch (NumberFormatException ignored) {
			}
		}
		return defaultValue;
	}

	/**
	 * 解析模型定义：优先按 modelKey 查找，为 null/空白时取第一个模型兜底。
	 * @param models 模型表（provider 定义中的 models）
	 * @param modelKey 模型 key（可为 null/空白）
	 * @return 匹配的模型定义；models 为空时返回 null
	 */
	public static TtsModelDefinition resolveModel(Map<String, TtsModelDefinition> models, String modelKey) {
		if (models.isEmpty()) {
			return null;
		}
		if (modelKey != null && !modelKey.isBlank()) {
			return models.get(modelKey);
		}
		return models.values().iterator().next();
	}

	/**
	 * 按模型投递方式取音频字节（ASR provider 统一入口）。
	 * <p>
	 * <b>delivery 真正驱动业务</b>：base64 投递时要求请求携带 {@code audioBase64}（不经对象存储直接解码）， url
	 * 投递时要求请求携带 {@code audioRef}（走对象存储进程内取字节）。请求数据与模型配置不符时快速失败， 避免静默用错音频来源。
	 * </p>
	 * @param storage 对象存储端口（url 投递时取字节）
	 * @param request ASR 转写请求（携带 audioRef 或 audioBase64 之一）
	 * @param base64Delivery 模型交付方式是否为 base64（取值 {@code TtsModelDefinition.isBase64()}）
	 * @return 解出的音频字节数组
	 * @throws IllegalStateException 请求携带的音频来源与模型投递方式不匹配时抛出
	 */
	public static byte[] loadAudioBytes(ObjectStoragePort storage, AsrRequest request, boolean base64Delivery) {
		if (base64Delivery) {
			if (request.audioBase64() == null || request.audioBase64().isBlank()) {
				throw new IllegalStateException("模型配置为 base64 投递，但请求未携带 audioBase64");
			}
			return Base64.getDecoder().decode(request.audioBase64());
		}
		if (request.audioRef() == null) {
			throw new IllegalStateException("模型配置为 url 投递，但请求未携带 audioRef");
		}
		AudioRef ref = request.audioRef();
		return storage.loadBytes(new StorageRef(ref.objectKey(), ref.publicUrl()));
	}

	/**
	 * 下载 OSS 预签名音频 URL 为字节数组。
	 * <p>
	 * 供 TTS Provider 复用（ASR provider 已改用 ObjectStoragePort.loadBytes 进程内取字节）。
	 * </p>
	 * @param client JDK HttpClient（各 provider 自持，负责连接池生命周期）
	 * @param timeout 下载超时
	 * @param audioUrl 音频 URL
	 * @return 音频字节数组
	 * @throws IllegalStateException 下载失败、非 200、或响应体为空时抛出
	 */
	public static byte[] downloadAudio(HttpClient client, Duration timeout, String audioUrl) {
		try {
			HttpResponse<byte[]> resp = client.send(
					HttpRequest.newBuilder().uri(URI.create(audioUrl)).timeout(timeout).GET().build(),
					HttpResponse.BodyHandlers.ofByteArray());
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

	/**
	 * 将 Map 序列化为 JSON 字节数组。
	 * @param objectMapper Jackson ObjectMapper
	 * @param body 请求体 Map
	 * @return JSON 字节数组
	 */
	public static byte[] toJsonBytes(ObjectMapper objectMapper, Map<String, Object> body) {
		try {
			return objectMapper.writeValueAsBytes(body);
		}
		catch (Exception e) {
			throw new IllegalStateException("序列化 JSON 失败", e);
		}
	}

}