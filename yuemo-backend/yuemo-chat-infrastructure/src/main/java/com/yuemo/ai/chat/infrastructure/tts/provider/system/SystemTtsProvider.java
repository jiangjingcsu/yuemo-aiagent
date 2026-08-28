package com.yuemo.ai.chat.infrastructure.tts.provider.system;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.yuemo.ai.chat.domain.model.configuration.TtsModelDefinition;
import com.yuemo.ai.chat.domain.model.configuration.TtsProviderDefinition;
import com.yuemo.ai.chat.domain.port.tts.TtsAudioConsumer;
import com.yuemo.ai.chat.domain.port.tts.TtsProvider;
import com.yuemo.ai.chat.domain.port.tts.TtsSynthesisRequest;
import com.yuemo.ai.chat.infrastructure.util.ProviderParamUtils;
import com.yuemo.ai.chat.infrastructure.util.SystemUtils;

import lombok.extern.slf4j.Slf4j;

/**
 * 系统播报 TTS Provider —— 调用操作系统自带的文字转语音能力（严格离线，零安装）。
 * <p>
 * <b>内部按系统类型分发</b>（复用 {@link SystemUtils} 的系统判断）：
 * </p>
 * <ul>
 * <li><b>Windows</b>：调 PowerShell + SAPI5（{@code System.Speech.Synthesis.SpeechSynthesizer}），
 * 把文本合成保存为 {@code wav} 文件。中文音色（晓晓/云希/云扬/晓伊 等）由 Windows 系统语音包提供。</li>
 * <li><b>macOS</b>：调系统 {@code say} 命令（{@code say -o out.aiff "文本"}），输出 {@code aiff} 文件。
 * 中文音色可用 Ting-Ting（婷婷）。</li>
 * </ul>
 * <p>
 * <b>格式</b>：Windows 输出 wav、macOS 输出 aiff，覆盖 {@link #audioFormat} 告知调用方落盘扩展名与时长估算方式。
 * </p>
 * <p>
 * <b>文本传递</b>：PowerShell 文本经 Base64(UTF-16LE) 编码走 {@code -EncodedCommand}，绕过 Java
 * ProcessBuilder 的 {@code \"} 转义与 PowerShell 引号配对问题（对齐
 * {@code com.yuemo.ai.chat.infrastructure.ai.tool.executor.powershell.PowerShellToolExecutor} 的编码方案）。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["synthesize(request)"] --> B{"SystemUtils 判断"}
 *     B -- Windows --> C["PowerShell + SAPI5 → wav"]
 *     B -- macOS --> D["say → aiff"]
 *     B -- 其他 --> E["onError：不支持的系统"]
 *     C --> F["读文件字节 → onChunk → onComplete"]
 *     D --> F
 * ```
 * @formatter:on
 */
@Slf4j
public class SystemTtsProvider implements TtsProvider {

	/** 合成进程超时（毫秒）。系统播报通常 <5s，留足余量 */
	private static final long PROCESS_TIMEOUT_MS = 30_000;

	/** params Map 中系统播报参数的 key */
	private static final String PARAM_VOICE = "voice";

	private static final String PARAM_RATE = "rate";

	private static final String PARAM_VOLUME = "volume";

	private final TtsProviderDefinition def;

	public SystemTtsProvider(TtsProviderDefinition def) {
		this.def = def;
	}

	@Override
	public void synthesize(TtsSynthesisRequest request, String modelKey, TtsAudioConsumer consumer) {
		try {
			// 模型=音色方案：按 modelKey 取对应模型的 voice/rate/volume 参数，未配置时用系统默认
			TtsModelDefinition modelDef = ProviderParamUtils.resolveModel(def.models(), modelKey);
			Map<String, Object> params = modelDef == null ? Map.of() : modelDef.params();

			if (SystemUtils.isWindows()) {
				Path wav = synthesizeWindows(request.text(), params);
				pushAudio(wav, consumer);
			}
			else if (SystemUtils.isMac()) {
				Path aiff = synthesizeMac(request.text(), params);
				pushAudio(aiff, consumer);
			}
			else {
				consumer.onError(new IllegalStateException("系统播报不支持当前系统，仅支持 Windows / macOS"));
			}
		}
		catch (Exception e) {
			log.error("[TTS] 系统播报合成失败: {}", e.getMessage(), e);
			consumer.onError(e);
		}
	}

	@Override
	public String audioFormat(String modelKey) {
		// Windows→wav，macOS→aiff（与 synthesize 的实际输出一致）
		return SystemUtils.isWindows() ? "wav" : "aiff";
	}

	/**
	 * Windows 下用 PowerShell + SAPI5 合成 wav，应用音色/语速/音量。
	 * <p>
	 * 脚本：加载 System.Speech 程序集，创建 SpeechSynthesizer，按需 SelectVoice 音色、设置 Rate/Volume，
	 * 把文本写入指定 wav 文件。文本经 Base64(UTF-8) 编码传入（含中文/特殊字符无需转义），PowerShell 内
	 * {UTF8.GetString(FromBase64String(...))} 还原。
	 * </p>
	 * <p>
	 * 音色容错：先枚举已安装音色，仅当用户填写的音色名存在才 SelectVoice，否则静默回退系统默认， 避免音色名填写错误导致整个合成失败。
	 * </p>
	 */
	private Path synthesizeWindows(String text, Map<String, Object> params) throws Exception {
		Path tempWav = Files.createTempFile("yuemo_tts_", ".wav");
		String voice = ProviderParamUtils.getParamString(params, PARAM_VOICE, "");
		int rate = clamp(ProviderParamUtils.getParamInt(params, PARAM_RATE, 0), -10, 10);
		int volume = clamp(ProviderParamUtils.getParamInt(params, PARAM_VOLUME, 100), 0, 100);

		StringBuilder script = new StringBuilder();
		script.append("Add-Type -AssemblyName System.Speech; ");
		script.append("$synth = New-Object System.Speech.Synthesis.SpeechSynthesizer; ");
		if (!voice.isBlank()) {
			script.append("$v = '").append(escapeSingleQuote(voice)).append("'; ");
			script.append("$names = $synth.GetInstalledVoices() | ForEach-Object { $_.VoiceInfo.Name }; ");
			script.append("if ($names -contains $v) { $synth.SelectVoice($v) }; ");
		}
		script.append("$synth.Rate = ").append(rate).append("; ");
		script.append("$synth.Volume = ").append(volume).append("; ");
		script.append("$synth.SetOutputToWaveFile('")
			.append(escapeSingleQuote(tempWav.toAbsolutePath().toString()))
			.append("'); ");
		script.append("$synth.Speak([System.Text.Encoding]::UTF8.GetString(")
			.append("[Convert]::FromBase64String('")
			.append(base64Utf8(text))
			.append("'))); ");
		script.append("$synth.Dispose()");
		executeProcess(script.toString());
		return tempWav;
	}

	/**
	 * macOS 下用系统 {@code say} 命令合成 aiff，应用音色/语速。
	 * <p>
	 * {@code say} 不支持音量参数，故只透传 {@code -v}（音色）与 {@code -r}（每分钟字数）。
	 * </p>
	 */
	private Path synthesizeMac(String text, Map<String, Object> params) throws Exception {
		Path tempAiff = Files.createTempFile("yuemo_tts_", ".aiff");
		String voice = ProviderParamUtils.getParamString(params, PARAM_VOICE, "");
		int rate = ProviderParamUtils.getParamInt(params, PARAM_RATE, 0);

		List<String> cmd = new ArrayList<>(6);
		cmd.add("say");
		cmd.add("-o");
		cmd.add(tempAiff.toAbsolutePath().toString());
		if (!voice.isBlank()) {
			cmd.add("-v");
			cmd.add(voice);
		}
		if (rate > 0) {
			cmd.add("-r");
			cmd.add(String.valueOf(rate));
		}
		cmd.add(text);

		Process process = new ProcessBuilder(cmd).start();
		boolean finished = process.waitFor(PROCESS_TIMEOUT_MS, TimeUnit.MILLISECONDS);
		if (!finished) {
			process.destroyForcibly();
			throw new IllegalStateException("macOS say 合成超时（" + PROCESS_TIMEOUT_MS + "ms）");
		}
		if (process.exitValue() != 0) {
			throw new IllegalStateException("macOS say 合成失败，退出码: " + process.exitValue());
		}
		return tempAiff;
	}

	/** 数值钳制到 [min, max] 区间 */
	private static int clamp(int value, int min, int max) {
		return Math.max(min, Math.min(max, value));
	}

	/**
	 * 执行 PowerShell 脚本（Base64(UTF-16LE) 编码走 -EncodedCommand），并校验退出码。
	 */
	private void executeProcess(String script) throws Exception {
		String encoded = Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
		ProcessBuilder pb = new ProcessBuilder(List.of("powershell", "-NoProfile", "-EncodedCommand", encoded));
		Process process = pb.start();
		boolean finished = process.waitFor(PROCESS_TIMEOUT_MS, TimeUnit.MILLISECONDS);
		if (!finished) {
			process.destroyForcibly();
			throw new IllegalStateException("PowerShell SAPI 合成超时（" + PROCESS_TIMEOUT_MS + "ms）");
		}
		if (process.exitValue() != 0) {
			throw new IllegalStateException("PowerShell SAPI 合成失败，退出码: " + process.exitValue());
		}
	}

	/** 读取音频文件字节，经 consumer 推送后关闭合成链路 */
	private void pushAudio(Path audioFile, TtsAudioConsumer consumer) throws IOException {
		byte[] audioData = Files.readAllBytes(audioFile);
		try {
			consumer.onChunk(audioData);
			consumer.onComplete();
		}
		finally {
			Files.deleteIfExists(audioFile);
		}
	}

	/** PowerShell 单引号字符串内的单引号需转义为两个单引号 */
	private static String escapeSingleQuote(String s) {
		return s.replace("'", "''");
	}

	/** 文本 Base64(UTF-8) 编码（供 PowerShell 解码还原原始文本） */
	private static String base64Utf8(String text) {
		return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
	}

}