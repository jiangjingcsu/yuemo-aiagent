package com.yuemo.ai.chat.infrastructure.tts;

import java.nio.file.Files;
import java.nio.file.Path;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.gateway.AudioFilePort;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;
import com.yuemo.ai.chat.infrastructure.persistence.SessionPathCache;
import com.yuemo.ai.chat.infrastructure.persistence.WorkspaceCwdResolver;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * TTS 音频文件服务 —— 解析并校验会话音频文件路径（历史回放用）。
 * <p>
 * 历史音频回放时，前端按 {@code AudioEnded.meta.audioRef} 拉取实际音频字节。 {@code audioRef} 是相对
 * {@code WorkspaceLayout.ttsAudioDir(cwd, sessionId, parentSessionId)}（即会话独立目录下的
 * {@code <sessionDir>/tts-audio}）的相对路径（如 {@code {turnId}/{stepId}/seg_N.mp3}），由各 TTS
 * provider 在合成完成时写入。
 * </p>
 * <p>
 * 音频按 session 物理隔离：解析时经 {@link SessionPathCache} 反查该会话的父会话 ID，定位到正确的会话目录 （主/子 session
 * 各自独立）。解析后的文件必须位于该会话音频根目录之内，防止外部传入 {@code ../} 等越界路径读取任意文件。
 * </p>
 * <p>
 * 职责边界：只负责<b>路径解析与校验</b>，返回受控的 {@link Path}；读取字节、设置 Content-Type 等 Web 关注点由
 * 控制器负责，保持本服务纯净。
 * </p>
 */
@Slf4j
@Service
public class TtsAudioFileService implements AudioFilePort {

	private final WorkspaceCwdResolver cwdResolver;

	private final SessionPathCache sessionPathCache;

	public TtsAudioFileService(WorkspaceCwdResolver cwdResolver, SessionPathCache sessionPathCache) {
		this.cwdResolver = cwdResolver;
		this.sessionPathCache = sessionPathCache;
	}

	/**
	 * 解析会话音频文件路径（含路径穿越防护）。
	 * <p>
	 * 校验规则：{@code audioRef} 非空；解析后的绝对路径必须位于该会话音频根目录（{@code <sessionDir>/tts-audio}）
	 * 之内，且必须为普通文件。越界或不存在时抛 {@link IllegalArgumentException}，由全局异常处理器转为 400。
	 * </p>
	 * @param workspaceId 工作区 ID（定位工作区 cwd）
	 * @param sessionId 会话 ID（定位会话音频根目录）
	 * @param audioRef 音频文件相对路径（相对会话音频根目录，如 {@code {turnId}/{stepId}/seg_1.mp3}）
	 * @return 解析并校验后的音频文件绝对路径
	 * @throws IllegalArgumentException audioRef 非法、越界或文件不存在
	 */
	@Override
	public Path resolveAudioFile(WorkspaceId workspaceId, SessionId sessionId, String audioRef) {
		if (audioRef == null || audioRef.isBlank()) {
			throw new IllegalArgumentException("音频文件引用 audioRef 不能为空");
		}
		Path cwd = cwdResolver.cwdOf(workspaceId);
		SessionId parentSid = sessionPathCache.lookupParentSessionId(sessionId);
		Path audioRoot = WorkspaceLayout.ttsAudioDir(cwd, sessionId, parentSid).normalize();
		Path audioFile = audioRoot.resolve(audioRef).normalize();
		// 路径穿越防护：解析后的文件必须位于该会话音频根目录内，防止 ../ 越界读取任意文件
		if (!audioFile.startsWith(audioRoot)) {
			log.warn("[TTS-AUDIO] 音频路径越界，已拒绝 | workspaceId={} | sessionId={} | audioRef={}", workspaceId, sessionId,
					audioRef);
			throw new IllegalArgumentException("音频文件引用越界: " + audioRef);
		}
		if (!Files.isRegularFile(audioFile)) {
			log.warn("[TTS-AUDIO] 音频文件不存在 | sessionId={} | audioRef={}", sessionId, audioRef);
			throw new IllegalArgumentException("音频文件不存在: " + audioRef);
		}
		return audioFile;
	}

}