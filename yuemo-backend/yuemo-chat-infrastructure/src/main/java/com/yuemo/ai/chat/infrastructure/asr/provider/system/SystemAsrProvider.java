package com.yuemo.ai.chat.infrastructure.asr.provider.system;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.yuemo.ai.chat.domain.model.configuration.AsrProviderDefinition;
import com.yuemo.ai.chat.domain.model.configuration.TtsModelDefinition;
import com.yuemo.ai.chat.domain.port.asr.AsrProvider;
import com.yuemo.ai.chat.domain.port.asr.AsrRequest;
import com.yuemo.ai.chat.domain.port.storage.ObjectStoragePort;
import com.yuemo.ai.chat.infrastructure.util.ProviderParamUtils;
import com.yuemo.ai.chat.infrastructure.util.SystemUtils;

import lombok.extern.slf4j.Slf4j;

/**
 * Windows 系统自带语音识别 ASR Provider —— 调用操作系统内置的语音识别能力（严格离线，零外部依赖）。
 * <p>
 * 通过 PowerShell + {@code System.Speech.Recognition.SpeechRecognitionEngine} 把 wav 音频转写为文字。
 * 流程：下载音频 → 落到临时 wav → PowerShell 加载 System.Speech 识别 → 结果写临时文本文件 → 读取返回。
 * </p>
 * <p>
 * <b>系统限制</b>：仅支持 Windows；识别依赖已安装的语音识别语言包（如 zh-CN/en-US，Windows 10/11 需在
 * 「设置 → 时间和语言 → 语言」中安装对应语音功能）。未安装对应语言包时 {@code New-Object
 * SpeechRecognitionEngine} 会抛异常，此时识别失败并给出明确报错。
 * </p>
 * <p>
 * <b>音频约束</b>：识别引擎仅支持 wav 音频（{@code SetInputToWaveFile}），音频需为有效的 wav 文件。
 * </p>
 * <p>
 * <b>多模型支持</b>：一个 provider 实例对应一个 {@link AsrProviderDefinition}（含多个
 * {@link TtsModelDefinition}）。{@link #transcribe} 时传入 modelKey，从模型 params 取识别语言
 * （{@code language}，如 zh-CN/en-US）；modelKey 为 null 或未配置语言时使用系统默认识别器。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["transcribe(request, modelKey)"] --> B{"SystemUtils.isWindows?"}
 *     B -- 否 --> C["throw：仅支持 Windows"]
 *     B -- 是 --> D["下载音频 → 临时 wav"]
 *     D --> E["构建 PowerShell 脚本（含可选 culture）"]
 *     E --> F["powershell -EncodedCommand 执行识别"]
 *     F --> G{"退出码 0?"}
 *     G -- 否 --> H["throw：识别失败"]
 *     G -- 是 --> I["读取结果文本文件"]
 *     I --> J{"结果空?"}
 *     J -- 是 --> K["throw：无有效语音/语言包缺失"]
 *     J -- 否 --> L["返回转录文本"]
 * ```
 * @formatter:on
 */
@Slf4j
public class SystemAsrProvider implements AsrProvider {

	/** PowerShell 识别进程超时（毫秒）。系统识别较慢，留足余量 */
	private static final long PROCESS_TIMEOUT_MS = 60_000;

	/** params Map 中识别语言（culture）参数的 key */
	private static final String PARAM_LANGUAGE = "language";

	/** 结果文件中错误前缀（脚本 catch 时写入，供 Java 识别） */
	private static final String RESULT_ERROR_PREFIX = "ERROR: ";

	private final AsrProviderDefinition def;

	private final ObjectStoragePort storage;

	public SystemAsrProvider(AsrProviderDefinition def, ObjectStoragePort storage) {
		this.def = def;
		this.storage = storage;
	}

	@Override
	public String transcribe(AsrRequest request, String modelKey) {
		if (!SystemUtils.isWindows()) {
			throw new IllegalStateException("Windows 系统自带语音识别仅支持 Windows 系统");
		}

		TtsModelDefinition modelDef = ProviderParamUtils.resolveModel(def.models(), modelKey);
		Map<String, Object> params = modelDef == null ? Map.of() : modelDef.params();
		String language = ProviderParamUtils.getParamString(params, PARAM_LANGUAGE, "");

		Path wav = null;
		Path out = null;
		try {
			// 1. 取音频字节：按模型 delivery 决定 base64 直接解码或 url 走对象存储
			// modelDef 可能为 null（未配置模型时 params 兜底为空 Map），此时按 url 投递处理
			boolean base64Delivery = modelDef != null && modelDef.isBase64();
			byte[] audio = ProviderParamUtils.loadAudioBytes(storage, request, base64Delivery);
			// 落到临时 wav
			wav = Files.createTempFile("yuemo_asr_", ".wav");
			Files.write(wav, audio);

			// 2. 转录结果写临时文本文件（避免 PowerShell 控制台编码问题）
			out = Files.createTempFile("yuemo_asr_out_", ".txt");

			// 3. 执行 PowerShell 识别
			executeProcess(buildScript(wav, out, language));

			// 4. 读取识别结果
			String text = readResult(out);
			if (text.isBlank()) {
				throw new IllegalStateException("ASR 转录结果为空，音频可能无有效语音内容或未安装对应识别语言包");
			}
			log.info("[ASR] Windows 系统识别完成: {} 字符", text.length());
			return text;
		}
		catch (IllegalStateException e) {
			throw e;
		}
		catch (Exception e) {
			throw new IllegalStateException("Windows 系统语音识别转录失败: " + e.getMessage(), e);
		}
		finally {
			deleteTemp(wav);
			deleteTemp(out);
		}
	}

	/**
	 * 构建 PowerShell 识别脚本。
	 * <p>
	 * 加载 System.Speech 程序集，按需指定识别语言（culture），把 {@code SetInputToWaveFile} 指向临时 wav，
	 * {@code Recognize()} 后把识别文本以 UTF-8 写入临时文本文件。异常时写入 ERROR 前缀并退出码 1。
	 * </p>
	 */
	private String buildScript(Path wav, Path out, String language) {
		StringBuilder sb = new StringBuilder();
		sb.append("Add-Type -AssemblyName System.Speech; ");
		sb.append("$wav = '").append(escapeSingleQuote(wav.toAbsolutePath().toString())).append("'; ");
		sb.append("$out = '").append(escapeSingleQuote(out.toAbsolutePath().toString())).append("'; ");
		sb.append("$lang = '").append(escapeSingleQuote(language)).append("'; ");
		sb.append("try { ");
		if (!language.isBlank()) {
			sb.append(
					"$engine = New-Object -TypeName System.Speech.Recognition.SpeechRecognitionEngine -ArgumentList ([System.Globalization.CultureInfo]::GetCultureInfo($lang)); ");
		}
		else {
			sb.append("$engine = New-Object -TypeName System.Speech.Recognition.SpeechRecognitionEngine; ");
		}
		// 加载 DictationGrammar（听写语法），否则 SpeechRecognitionEngine 是命令式识别器，
		// 无 grammar 时 Recognize() 只返回空或单字符噪音（中文识别不出来的根因）
		sb.append("$engine.LoadGrammar((New-Object -TypeName System.Speech.Recognition.DictationGrammar)); ");
		sb.append("$engine.SetInputToWaveFile($wav); ");
		sb.append("$result = $engine.Recognize(); ");
		sb.append("$text = ''; ");
		sb.append("if ($null -ne $result) { $text = [string]$result.Text } ");
		sb.append("[System.IO.File]::WriteAllText($out, $text, [System.Text.Encoding]::UTF8); ");
		sb.append("$engine.Dispose() } ");
		sb.append("catch { [System.IO.File]::WriteAllText($out, '")
			.append(RESULT_ERROR_PREFIX)
			.append("' + $_.Exception.Message, [System.Text.Encoding]::UTF8); [Console]::Error.WriteLine('")
			.append(RESULT_ERROR_PREFIX)
			.append("' + $_.Exception.Message); exit 1 }");
		return sb.toString();
	}

	/**
	 * 执行 PowerShell 脚本（Base64(UTF-16LE) 编码走 -EncodedCommand），校验退出码并返回 stderr。
	 * <p>
	 * 对齐 {@code SystemTtsProvider} 的编码方案，绕过 Java ProcessBuilder 的引号转义问题。
	 * </p>
	 */
	private String executeProcess(String script) throws Exception {
		String encoded = Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
		Process process = new ProcessBuilder(
				List.of("powershell", "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded))
			.start();
		boolean finished = process.waitFor(PROCESS_TIMEOUT_MS, TimeUnit.MILLISECONDS);
		if (!finished) {
			process.destroyForcibly();
			throw new IllegalStateException("Windows 系统语音识别超时（" + PROCESS_TIMEOUT_MS + "ms）");
		}
		String stderr = readStream(process.getErrorStream());
		if (process.exitValue() != 0) {
			throw new IllegalStateException(
					"Windows 系统语音识别失败，退出码: " + process.exitValue() + (stderr.isBlank() ? "" : " - " + stderr));
		}
		return stderr;
	}

	/**
	 * 读取识别结果文本文件；若脚本异常写入 ERROR 前缀则抛出对应错误。
	 */
	private String readResult(Path out) throws IOException {
		if (!Files.exists(out)) {
			throw new IllegalStateException("Windows ASR 结果文件不存在");
		}
		String content = Files.readString(out, StandardCharsets.UTF_8);
		if (content.startsWith(RESULT_ERROR_PREFIX)) {
			throw new IllegalStateException(content.substring(RESULT_ERROR_PREFIX.length()));
		}
		return content;
	}

	/** 读取进程流为 UTF-8 字符串（脚本量小，waitFor 后读取不会死锁） */
	private static String readStream(InputStream in) throws IOException {
		byte[] bytes = in.readAllBytes();
		return new String(bytes, StandardCharsets.UTF_8);
	}

	/** 删除临时文件（忽略删除失败） */
	private static void deleteTemp(Path p) {
		if (p != null) {
			try {
				Files.deleteIfExists(p);
			}
			catch (IOException ignored) {
			}
		}
	}

	/** PowerShell 单引号字符串内的单引号需转义为两个单引号 */
	private static String escapeSingleQuote(String s) {
		return s.replace("'", "''");
	}

}