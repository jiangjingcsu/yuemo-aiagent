package com.yuemo.ai.chat.infrastructure.tts.provider.system;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.yuemo.ai.chat.domain.port.tts.SystemVoicePort;
import com.yuemo.ai.chat.infrastructure.util.SystemUtils;

import org.springframework.stereotype.Component;

/**
 * 系统音色枚举实现 —— 列出当前操作系统已安装的 TTS 音色名。
 * <p>
 * 对应「系统播报」TTS provider，按系统类型分发（复用 {@link SystemUtils}）：
 * </p>
 * <ul>
 * <li><b>Windows</b>：PowerShell + SAPI5 枚举 {@code GetInstalledVoices()} 的
 * {@code VoiceInfo.Name}，每行一个音色名。</li>
 * <li><b>macOS</b>：执行 {@code say -v '?'}，解析每行第一个 TAB 前的音色名。</li>
 * <li><b>其他</b>：返回空列表（系统播报本身不支持）。</li>
 * </ul>
 * <p>
 * ponytail: 枚举失败时静默返回空列表（前端下拉显示空态），不阻塞配置页打开。
 * </p>
 */
@Component
public class SystemVoiceLister implements SystemVoicePort {

	/** 进程超时（毫秒）。系统查询通常 <2s，留足余量 */
	private static final long PROCESS_TIMEOUT_MS = 10_000;

	@Override
	public List<String> listVoices() {
		try {
			if (SystemUtils.isWindows()) {
				return listWindowsVoices();
			}
			else if (SystemUtils.isMac()) {
				return listMacVoices();
			}
			return List.of();
		}
		catch (Exception e) {
			return List.of();
		}
	}

	/**
	 * Windows 下用 PowerShell + SAPI5 枚举已安装音色名。
	 * <p>
	 * 脚本经 Base64(UTF-16LE) 编码走 {@code -EncodedCommand}（对齐 {@code SystemTtsProvider}
	 * 的编码方案），并先把控制台输出编码设为 UTF-8，避免中文音色名乱码。
	 * </p>
	 */
	private List<String> listWindowsVoices() throws Exception {
		String script = "[Console]::OutputEncoding = [System.Text.Encoding]::UTF8; "
				+ "Add-Type -AssemblyName System.Speech; "
				+ "[System.Speech.Synthesis.SpeechSynthesizer]::new().GetInstalledVoices() "
				+ "| ForEach-Object { $_.VoiceInfo.Name }";
		String encoded = java.util.Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
		Process process = new ProcessBuilder(List.of("powershell", "-NoProfile", "-EncodedCommand", encoded)).start();
		return readLines(process);
	}

	/**
	 * macOS 下用 {@code say -v '?'} 枚举音色，解析每行第一个 TAB 前的音色名。
	 */
	private List<String> listMacVoices() throws Exception {
		Process process = new ProcessBuilder(List.of("say", "-v", "?")).start();
		List<String> lines = readLines(process);
		List<String> voices = new ArrayList<>(lines.size());
		for (String line : lines) {
			int tab = line.indexOf('\t');
			if (tab > 0) {
				voices.add(line.substring(0, tab).trim());
			}
		}
		return voices;
	}

	/** 读取进程 stdout（UTF-8），等待退出并校验退出码；失败抛异常由上层吞掉 */
	private List<String> readLines(Process process) throws Exception {
		boolean finished = process.waitFor(PROCESS_TIMEOUT_MS, TimeUnit.MILLISECONDS);
		if (!finished) {
			process.destroyForcibly();
			throw new IllegalStateException("系统音色枚举超时");
		}
		if (process.exitValue() != 0) {
			throw new IllegalStateException("系统音色枚举失败，退出码: " + process.exitValue());
		}
		List<String> lines = new ArrayList<>();
		try (BufferedReader reader = new BufferedReader(
				new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
			String line;
			while ((line = reader.readLine()) != null) {
				if (!line.isBlank()) {
					lines.add(line);
				}
			}
		}
		catch (IOException ignored) {
			// 读取中断时返回已收集的部分
		}
		return lines;
	}

}