package com.yuemo.ai.chat.domain.port.tts;

/**
 * TTS 合成请求值对象（provider 层）。
 *
 * @param text 要合成的文本（一个句子或段落）
 */
public record TtsSynthesisRequest(String text) {
}