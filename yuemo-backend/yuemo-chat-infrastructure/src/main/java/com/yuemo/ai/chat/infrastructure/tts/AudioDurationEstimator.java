package com.yuemo.ai.chat.infrastructure.tts;

/**
 * 音频时长估算器 —— 集中管理 wav/aiff/mp3 的时长计算，供 TTS 相关模块统一复用。
 * <p>
 * <b>体系定位</b>：TTS 落盘完成后需要给前端一个预估时长（进度条占位）。不同音频格式的估算方式不同：
 * </p>
 * <ul>
 * <li><b>wav / aiff</b>：未压缩 PCM，可从文件头精确解析采样率 / 声道 / 位深，换算真实时长。</li>
 * <li><b>mp3</b>：有损压缩，无法从容器头直接得到时长，只能按码率粗略估算（{@code ponytail:} 天花板——精确时长需解析帧头，前端播放时亦可从
 * {@code HTMLAudioElement.duration} 读取修正）。</li>
 * </ul>
 * <p>
 * 统一入口 {@link #estimateDurationMs} 按 {@code format} 分派，避免各调用方重复实现、各自解析出错。
 * </p>
 */
public final class AudioDurationEstimator {

	/** mp3 估算时假设的码率（16384 字节/秒 ≈ 128 kbps），仅用于进度条占位 */
	private static final double MP3_BYTES_PER_SECOND = 16384.0;

	private AudioDurationEstimator() {
		// 工具类，禁止实例化
	}

	/**
	 * 估算音频时长（毫秒），按音频格式分派。
	 * @param audioBytes 音频字节
	 * @param format 音频格式（扩展名，如 mp3/wav/aiff，不含点前缀；null 按 mp3 处理）
	 * @return 时长（毫秒，≥ 0）
	 */
	public static long estimateDurationMs(byte[] audioBytes, String format) {
		return switch (format == null ? "mp3" : format.toLowerCase()) {
			case "wav", "wave" -> estimateWavDurationMs(audioBytes);
			case "aiff", "aif" -> estimateAiffDurationMs(audioBytes);
			default -> estimateMp3DurationMs(audioBytes.length);
		};
	}

	/**
	 * 从 WAV 文件头解析时长（毫秒）。WAV 为 PCM 未压缩，时长 = data 字节数 / 字节率。
	 * <p>
	 * <b>解析方式</b>：从 offset 12 起按 RIFF chunk 结构扫描（每个 chunk = 4 字节 ID + 4 字节小端长度 + 数据，
	 * 数据长度奇数时补 1 字节对齐），定位 {@code "data"} chunk 取其长度；字节率（{@code byteRate}）位于
	 * {@code "fmt "} 块内固定偏移 28-31（小端，WAVEFORMATEX 结构字段位置固定，与 fmt 块长度无关）。
	 * </p>
	 * <p>
	 * 相比"硬编码假设 fmt 块 16 字节、data 固定位于 offset 36"的旧实现，本方式能正确处理 fmt 块长度可变的 文件（如 Windows SAPI
	 * 输出的 fmt 块为 18 字节，data 块整体后移），避免读到错位字节而算出离谱时长。
	 * </p>
	 * @param wav WAV 文件字节
	 * @return 时长（毫秒，≥ 0）；头不合法时回退按 16KB/s 估算
	 */
	private static long estimateWavDurationMs(byte[] wav) {
		try {
			if (wav.length < 36 || !isAscii(wav, 0, "RIFF") || !isAscii(wav, 8, "WAVE")) {
				return estimateMp3DurationMs(wav.length);
			}
			// 字节率在 fmt 块内固定偏移 28-31（小端）
			long byteRate = leU32(wav, 28);
			if (byteRate <= 0) {
				return estimateMp3DurationMs(wav.length);
			}
			// 从 offset 12 起扫描 chunk，定位 data 块
			int offset = 12;
			while (offset + 8 <= wav.length) {
				int chunkSize = (int) leU32(wav, offset + 4);
				if (isAscii(wav, offset, "data")) {
					long durationMs = chunkSize * 1000L / byteRate;
					return Math.max(0L, durationMs);
				}
				if (chunkSize < 0) {
					return estimateMp3DurationMs(wav.length);
				}
				// chunk 长度奇数时补 1 字节对齐（RIFF 规范）
				offset += 8 + chunkSize + (chunkSize & 1);
			}
			return estimateMp3DurationMs(wav.length);
		}
		catch (Exception e) {
			return estimateMp3DurationMs(wav.length);
		}
	}

	/**
	 * 从 AIFF 文件头解析时长（毫秒）。AIFF 为未压缩 PCM，时长 = 采样帧数 / 采样率。
	 * <p>
	 * AIFF 头布局（大端）：0-3 "FORM"，4-7 大小，8-11 "AIFF"，12-15 "COMM"，16-19 块大小，20-21 声道数， 22-25
	 * 采样帧数，26-29 采样率（80 位扩展浮点，取前 4 字节按 IEEE754 float 解释），30-31 位深。
	 * </p>
	 * @param aiff AIFF 文件字节
	 * @return 时长（毫秒，≥ 0）；头不合法时回退按 16KB/s 估算
	 */
	private static long estimateAiffDurationMs(byte[] aiff) {
		try {
			if (aiff.length < 30 || !isAscii(aiff, 0, "FORM") || !isAscii(aiff, 8, "AIFF")) {
				return estimateMp3DurationMs(aiff.length);
			}
			int channels = beU16(aiff, 20);
			long numFrames = beU32(aiff, 22);
			float sampleRate = Float.intBitsToFloat((int) beU32(aiff, 26));
			if (channels <= 0 || numFrames <= 0 || sampleRate <= 0) {
				return estimateMp3DurationMs(aiff.length);
			}
			long durationMs = Math.round(numFrames * 1000.0 / sampleRate);
			return Math.max(0L, durationMs);
		}
		catch (Exception e) {
			return estimateMp3DurationMs(aiff.length);
		}
	}

	/**
	 * 粗略估算 mp3 音频时长（毫秒）。mp3 为有损压缩，无法从容器头直接解析时长，按码率估算。
	 * <p>
	 * {@code ponytail:} 天花板——假设 128 kbps 码率，真实码率不同会有 ±20% 误差；前端播放时从
	 * {@code HTMLAudioElement.duration} 读取修正，本值仅用于进度条占位。
	 * </p>
	 * @param byteLen 音频字节数
	 * @return 时长（毫秒，≥ 0）
	 */
	private static long estimateMp3DurationMs(int byteLen) {
		double seconds = byteLen / MP3_BYTES_PER_SECOND;
		return Math.max(0L, (long) (seconds * 1000));
	}

	/** 判断偏移 off 起 4 字节是否与指定 ASCII 标识一致 */
	private static boolean isAscii(byte[] b, int off, String id) {
		return b[off] == (byte) id.charAt(0) && b[off + 1] == (byte) id.charAt(1) && b[off + 2] == (byte) id.charAt(2)
				&& b[off + 3] == (byte) id.charAt(3);
	}

	/** 读取小端无符号 32 位整数（偏移 off 起 4 字节） */
	private static long leU32(byte[] b, int off) {
		return (b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8) | ((b[off + 2] & 0xFFL) << 16)
				| ((b[off + 3] & 0xFFL) << 24);
	}

	/** 读取大端无符号 16 位整数（偏移 off 起 2 字节） */
	private static int beU16(byte[] b, int off) {
		return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
	}

	/** 读取大端无符号 32 位整数（偏移 off 起 4 字节） */
	private static long beU32(byte[] b, int off) {
		return ((b[off] & 0xFFL) << 24) | ((b[off + 1] & 0xFFL) << 16) | ((b[off + 2] & 0xFFL) << 8)
				| (b[off + 3] & 0xFFL);
	}

}