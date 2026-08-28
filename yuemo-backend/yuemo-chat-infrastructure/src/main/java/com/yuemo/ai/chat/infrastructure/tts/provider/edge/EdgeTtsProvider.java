package com.yuemo.ai.chat.infrastructure.tts.provider.edge;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.yuemo.ai.chat.domain.model.configuration.TtsModelDefinition;
import com.yuemo.ai.chat.domain.model.configuration.TtsProviderDefinition;
import com.yuemo.ai.chat.domain.port.tts.TtsAudioConsumer;
import com.yuemo.ai.chat.domain.port.tts.TtsProvider;
import com.yuemo.ai.chat.domain.port.tts.TtsProviderSupport;
import com.yuemo.ai.chat.domain.port.tts.TtsSynthesisRequest;
import com.yuemo.ai.chat.infrastructure.util.ProviderParamUtils;

import lombok.extern.slf4j.Slf4j;

/**
 * Edge-TTS Provider —— 调用微软免费在线接口（{@code edge-tts} 命令行），中文音质极佳，无需 API Key。
 * <p>
 * <b>前置依赖</b>：环境需已安装 {@code edge-tts}（{@code pip install edge-tts}），属部署侧依赖。 通过
 * {@link ProcessBuilder} 执行 {@code edge-tts --voice ... --text ... --write-media out.mp3}， 读取生成的 mp3
 * 音频字节经 {@link TtsAudioConsumer} 推送。
 * </p>
 * <p>
 * <b>参数解析</b>：从 {@code TtsProviderDefinition.models} 对应模型的 {@code params} 读取
 * {@code voice}（音色 ID）、{@code rate}（语速，如 +0%）、{@code volume}（音量）、{@code pitch}（音调）。
 * modelKey 为 null 时取第一个模型兜底。
 * </p>
 * <p>
 * <b>中文音色</b>：{@code zh-CN} 系列 —— XiaoxiaoNeural（晓晓）、XiaoyiNeural（晓伊）、
 * YunjianNeural（云健）、YunxiNeural（云希）、YunyangNeural（云扬）等。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["synthesize(request)"] --> B["resolveModel(modelKey)"]
 *     B --> C["组装 edge-tts 命令参数"]
 *     C --> D["ProcessBuilder 执行 → out.mp3"]
 *     D --> E["读文件字节 → onChunk → onComplete"]
 * ```
 * @formatter:on
 */
@Slf4j
public class EdgeTtsProvider implements TtsProvider {

	/** 合成进程超时（毫秒）。edge-tts 单句合成通常 <10s，留足余量 */
	private static final long PROCESS_TIMEOUT_MS = 30_000;

	/** params Map 中 edge-tts 参数的 key */
	private static final String PARAM_VOICE = "voice";

	private static final String PARAM_RATE = "rate";

	private static final String PARAM_VOLUME = "volume";

	private static final String PARAM_PITCH = "pitch";

	private final TtsProviderDefinition def;

	public EdgeTtsProvider(TtsProviderDefinition def) {
		this.def = def;
	}

	@Override
	public TtsProviderSupport checkSupport() {
		Process process = null;
		try {
			// 探活：运行 edge-tts --version，能正常启动即认为命令可用
			process = new ProcessBuilder("edge-tts", "--version").redirectErrorStream(true).start();
			process.waitFor(5, TimeUnit.SECONDS);
			return TtsProviderSupport.ok();
		}
		catch (Exception e) {
			log.warn("[TTS] Edge-TTS 自检失败: {}", e.getMessage());
			return TtsProviderSupport.fail("未检测到 edge-tts 命令，Edge-TTS 需要 Python 环境安装 edge-tts 才能使用",
					"请先安装：pip install edge-tts，安装完成后重启应用。macOS 可能还需 pip install --upgrade certifi");
		}
		finally {
			if (process != null) {
				process.destroy();
			}
		}
	}

	@Override
	public void synthesize(TtsSynthesisRequest request, String modelKey, TtsAudioConsumer consumer) {
		Path tempAudio = null;
		try {
			TtsModelDefinition modelDef = ProviderParamUtils.resolveModel(def.models(), modelKey);
			if (modelDef == null) {
				consumer.onError(new IllegalStateException("未找到 TTS 模型: " + modelKey + "，请先在 provider 下添加模型"));
				return;
			}

			tempAudio = Files.createTempFile("yuemo_tts_", ".mp3");
			List<String> command = buildCommand(request.text(), modelDef.params(), tempAudio);
			runProcess(command);

			byte[] audioData = Files.readAllBytes(tempAudio);
			consumer.onChunk(audioData);
			consumer.onComplete();
		}
		catch (Exception e) {
			log.error("[TTS] Edge-TTS 合成失败: {}", e.getMessage(), e);
			consumer.onError(e);
		}
		finally {
			if (tempAudio != null) {
				try {
					Files.deleteIfExists(tempAudio);
				}
				catch (Exception ignored) {
					// 临时文件清理失败不影响合成结果
				}
			}
		}
	}

	/** 组装 edge-tts 命令行参数 */
	private List<String> buildCommand(String text, java.util.Map<String, Object> params, Path outFile) {
		String voice = ProviderParamUtils.getParamString(params, PARAM_VOICE, "zh-CN-XiaoxiaoNeural");
		String rate = ProviderParamUtils.getParamString(params, PARAM_RATE, "+0%");
		String volume = ProviderParamUtils.getParamString(params, PARAM_VOLUME, "+0%");
		String pitch = ProviderParamUtils.getParamString(params, PARAM_PITCH, "+0Hz");

		List<String> cmd = new ArrayList<>(10);
		cmd.add("edge-tts");
		cmd.add("--voice");
		cmd.add(voice);
		cmd.add("--rate=" + rate);
		cmd.add("--volume=" + volume);
		cmd.add("--pitch=" + pitch);
		cmd.add("--text");
		cmd.add(text);
		cmd.add("--write-media");
		cmd.add(outFile.toAbsolutePath().toString());
		return cmd;
	}

	/** 执行 edge-tts 进程并校验退出码 */
	private void runProcess(List<String> command) throws Exception {
		ProcessBuilder pb = new ProcessBuilder(command);
		Process process = pb.start();
		boolean finished = process.waitFor(PROCESS_TIMEOUT_MS, TimeUnit.MILLISECONDS);
		if (!finished) {
			process.destroyForcibly();
			throw new IllegalStateException("edge-tts 合成超时（" + PROCESS_TIMEOUT_MS + "ms）");
		}
		if (process.exitValue() != 0) {
			throw new IllegalStateException("edge-tts 合成失败，退出码: " + process.exitValue());
		}
	}

}