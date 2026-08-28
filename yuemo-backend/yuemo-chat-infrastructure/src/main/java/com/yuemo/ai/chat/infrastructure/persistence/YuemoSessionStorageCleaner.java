package com.yuemo.ai.chat.infrastructure.persistence;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.repository.SessionStorageCleaner;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import lombok.extern.slf4j.Slf4j;

/**
 * 会话存储清理实现（基础设施层）。
 * <p>
 * 实现 {@link SessionStorageCleaner}，递归删除 session 的整个独立目录。 新目录结构下，一个 session 的全部文件
 * （events/audio/meta/todos/tool-output/snapshots/tts-audio 及 subagents/ 子树）都收敛在
 * {@code <projectDir>/<sessionDir>} 下，删除时递归删一个目录即可，零孤儿风险。
 * </p>
 * <p>
 * 路径定位：通过 {@link SessionPathCache} 反查 sessionId 对应的 workspaceId + parentSessionId， 再经
 * {@link WorkspaceCwdResolver} 反查 cwd，调用 {@link WorkspaceLayout#resolveSessionDir} 定位。
 * </p>
 */
@Slf4j
@Component
public class YuemoSessionStorageCleaner implements SessionStorageCleaner {

	private final SessionPathCache sessionPathCache;

	private final WorkspaceCwdResolver cwdResolver;

	public YuemoSessionStorageCleaner(SessionPathCache sessionPathCache, WorkspaceCwdResolver cwdResolver) {
		this.sessionPathCache = sessionPathCache;
		this.cwdResolver = cwdResolver;
	}

	@Override
	public void deleteSessionDir(SessionId sessionId) {
		WorkspaceId wsId = sessionPathCache.lookupWorkspaceId(sessionId);
		SessionId parentSid = sessionPathCache.lookupParentSessionId(sessionId);
		Path cwd = cwdResolver.cwdOf(wsId);
		Path sessionDir = WorkspaceLayout.resolveSessionDir(cwd, sessionId, parentSid);
		deleteRecursivelyIfExists(sessionDir);
		sessionPathCache.remove(sessionId);
	}

	/**
	 * 递归删除目录（如果存在）。
	 * <p>
	 * 采用反向排序后逐个删除，先删子文件/子目录再删目录本身，避免删除非空目录失败。
	 * </p>
	 * @param dir 待删除的目录路径
	 */
	private void deleteRecursivelyIfExists(Path dir) {
		if (!Files.exists(dir)) {
			return;
		}
		try (Stream<Path> walk = Files.walk(dir)) {
			walk.sorted(Comparator.reverseOrder()).forEach(p -> {
				try {
					Files.deleteIfExists(p);
				}
				catch (IOException e) {
					log.warn("删除文件失败: {}", p, e);
				}
			});
		}
		catch (IOException e) {
			log.warn("遍历会话目录删除失败: {}", dir, e);
		}
	}

}