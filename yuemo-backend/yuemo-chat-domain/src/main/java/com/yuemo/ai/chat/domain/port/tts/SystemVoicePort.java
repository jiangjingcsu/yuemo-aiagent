package com.yuemo.ai.chat.domain.port.tts;

import java.util.List;

/**
 * 系统音色枚举端口 —— 列出当前操作系统可用的 TTS 音色名。
 * <p>
 * 对应「系统播报」TTS provider，供设置页该模型的音色字段下拉枚举， 避免用户手填的音色名与操作系统已安装语音包不匹配导致音色不生效。 由
 * infrastructure 层实现（Windows→SAPI5、macOS→say、其他→空列表）。
 * </p>
 */
public interface SystemVoicePort {

	/**
	 * 列出当前系统可用的 TTS 音色名。
	 * @return 音色名列表；不支持的系统或系统无音色时返回空列表
	 */
	List<String> listVoices();

}