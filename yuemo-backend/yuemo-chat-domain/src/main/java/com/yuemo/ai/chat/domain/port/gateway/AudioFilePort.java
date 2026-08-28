package com.yuemo.ai.chat.domain.port.gateway;

import java.nio.file.Path;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

/**
 * 音频文件端口（被驱动端口）。
 * <p>
 * 定义历史音频回放所需的音频文件路径解析与校验。 由 infrastructure 层实现（{@code TtsAudioFileService}），供 application
 * 层调用。 音频文件本体（audioRef）由各 TTS provider 在合成完成时写入会话独立音频目录（{@code <sessionDir>/tts-audio}）。
 * </p>
 * <p>
 * 职责边界：只负责<b>路径解析与校验</b>，返回受控的 {@link Path}；读取字节、设置 Content-Type 等 Web 关注点由 interface
 * 层控制器负责，保持端口纯净。
 * </p>
 */
public interface AudioFilePort {

	/**
	 * 解析并校验音频文件绝对路径（含路径穿越防护）。
	 * <p>
	 * {@code audioRef} 是相对该会话音频根目录（{@code <sessionDir>/tts-audio}）的相对路径（如
	 * {@code {turnId}/{stepId}/seg_N.mp3}）。 解析后的绝对路径必须位于该会话音频根目录之内， 防止外部传入 {@code ../}
	 * 等越界路径读取任意文件。
	 * </p>
	 * @param workspaceId 工作区 ID（定位工作区 cwd）
	 * @param sessionId 会话 ID（定位会话音频目录）
	 * @param audioRef 音频文件相对路径（相对会话音频根目录）
	 * @return 解析并校验后的音频文件绝对路径
	 * @throws IllegalArgumentException audioRef 非法、越界或文件不存在
	 */
	Path resolveAudioFile(WorkspaceId workspaceId, SessionId sessionId, String audioRef);

}