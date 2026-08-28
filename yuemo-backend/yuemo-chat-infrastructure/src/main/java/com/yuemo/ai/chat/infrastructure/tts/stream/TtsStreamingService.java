package com.yuemo.ai.chat.infrastructure.tts.stream;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.yuemo.ai.chat.domain.port.tts.TtsAudioConsumer;
import com.yuemo.ai.chat.domain.port.tts.TtsProvider;
import com.yuemo.ai.chat.domain.port.tts.TtsProviderSupport;
import com.yuemo.ai.chat.domain.port.tts.TtsSynthesisRequest;
import com.yuemo.ai.chat.domain.port.tts.TtsTextSink;
import com.yuemo.ai.chat.infrastructure.tts.registry.TtsProviderRegistry;

import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * TTS 同步合成服务 -- 实现 {@link TtsTextSink} 端口，供设置页「测试播放」与 provider 环境自检使用。
 * <p>
 * <b>体系定位</b>：生产路径的 TTS 推送统一收敛到 {@code ProviderBackedTtsRequester}（流式合成 + 回调事件），
 * 本服务仅承担<b>同步合成</b>与<b>环境自检</b>，不再承担生产流式推动作（原 {@code start}/{@code StreamingTtsStream}
 * 流式路径已删除，避免双路径混乱）。
 * </p>
 * <p>
 * {@link #synthesize} 逐句合成并拼接为完整音频字节返回，与生产路径共用相同的句子切分逻辑（{@link #splitSentences}），
 * 确保测试路径与生产路径一致。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Svc as AdminApplicationService
 *     participant Sink as TtsStreamingService
 *     participant Provider as TtsProvider
 *     participant FS as ByteArrayOutputStream
 *
 *     Svc->>Sink: synthesize(text, providerKey, modelKey)
 *     Sink->>Sink: splitSentences(切句)
 *     loop 每个句子
 *         Sink->>Provider: synthesize(sentence, consumer)
 *         Provider-->>Sink: onChunk(audioData)
 *         Sink->>FS: 累加字节
 *     end
 *     Sink-->>Svc: 完整音频字节
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class TtsStreamingService implements TtsTextSink {

	/** 句子切分标点 */
	static final String SENTENCE_DELIMITERS = "。！？；!?;\n";

	private final TtsProviderRegistry providerRegistry;

	public TtsStreamingService(TtsProviderRegistry providerRegistry) {
		this.providerRegistry = providerRegistry;
	}

	@Override
	public Map<String, TtsProviderSupport> checkAllSupport() {
		return providerRegistry.checkAllSupport();
	}

	@Override
	public byte[] synthesize(String text, String providerKey, String modelKey) {
		TtsProvider provider = providerRegistry.resolveProvider(providerKey);
		String resolvedModelKey = providerRegistry.resolveModelKey(providerKey, modelKey);

		// 合成前环境自检：provider 不支持时提前给出明确原因 + 引导，而非等到合成失败抛底层 IOException
		TtsProviderSupport support = provider.checkSupport();
		if (!support.supported()) {
			throw new IllegalStateException(support.reason() + "；" + support.guidance());
		}

		// ponytail: 复用与生产路径相同的句子切分逻辑，确保测试路径与生产路径一致
		// 同步逐句合成，收集所有音频字节
		List<String> sentences = splitSentences(text);
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		Exception[] error = new Exception[1];

		for (String sentence : sentences) {
			if (sentence.isBlank()) {
				continue;
			}
			log.debug("[TTS] 测试合成句子: sentence=[{}]", sentence);

			provider.synthesize(new TtsSynthesisRequest(sentence), resolvedModelKey, new TtsAudioConsumer() {
				@Override
				public void onChunk(byte[] audioData) {
					out.writeBytes(audioData);
				}

				@Override
				public void onComplete() {
					// no-op：chunk 已收集完毕
				}

				@Override
				public void onError(Throwable e) {
					if (e instanceof Exception ex) {
						error[0] = ex;
					}
					else {
						error[0] = new IllegalStateException(e);
					}
				}
			});

			if (error[0] != null) {
				throw new IllegalStateException("TTS 合成失败: " + error[0].getMessage(), error[0]);
			}
		}

		byte[] audio = out.toByteArray();
		if (audio.length == 0) {
			throw new IllegalStateException("TTS 合成返回空音频");
		}
		return audio;
	}

	/**
	 * 按标点切分文本为句子列表（与生产路径 {@code MessageStreamHandler} 的 TTS 分段策略共用切句标点）。
	 * <p>
	 * ponytail: 提取为静态方法，供同步路径复用。
	 * </p>
	 */
	static List<String> splitSentences(String text) {
		List<String> sentences = new ArrayList<>();
		StringBuilder buffer = new StringBuilder(text);
		while (buffer.length() > 0) {
			int delim = -1;
			for (int i = 0; i < buffer.length(); i++) {
				if (SENTENCE_DELIMITERS.indexOf(buffer.charAt(i)) >= 0) {
					delim = i;
					break;
				}
			}
			if (delim >= 0) {
				sentences.add(buffer.substring(0, delim + 1));
				buffer.delete(0, delim + 1);
			}
			else {
				// 剩余无标点文本整句提交
				sentences.add(buffer.toString());
				buffer.setLength(0);
			}
		}
		return sentences;
	}

}