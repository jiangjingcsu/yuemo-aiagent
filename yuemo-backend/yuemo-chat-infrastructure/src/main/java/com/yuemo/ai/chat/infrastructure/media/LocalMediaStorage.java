package com.yuemo.ai.chat.infrastructure.media;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Comparator;
import java.util.stream.Stream;

import com.yuemo.ai.chat.domain.model.chatcontext.MediaRef;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.shared.OrderedId;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.media.MediaStoragePort;
import com.yuemo.ai.chat.domain.port.repository.WorkspaceRepository;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;
import com.yuemo.ai.chat.infrastructure.persistence.AtomicFileWriter;
import com.yuemo.ai.chat.infrastructure.persistence.SessionPathCache;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 本地媒体存储：{@link MediaStoragePort} 的 infra 实现。
 * <p>
 * 把用户消息中的 data URL（{@code data:<mime>;base64,<payload>}）落盘到会话媒体目录
 * （{@code <sessionDir>/media/}，见 {@link WorkspaceLayout#mediaDir}），jsonl 只存
 * {@code mediaId} 引用。
 * </p>
 * <p>
 * <b>cwd 解析</b>：端口方法只有 {@link SessionId}，无 workspaceId/cwd。实现内部按
 * {@link SessionPathCache#lookupWorkspaceId} 反查 workspaceId →
 * {@link WorkspaceRepository#findById} 取 {@code cwd()}（{@code Optional.empty()} 时抛
 * {@link IllegalStateException}，信任边界快速失败）→ {@link SessionPathCache#lookupParentSessionId}
 * 取父会话（主会话为 null）→ {@link WorkspaceLayout#mediaDir} 定位媒体目录。路径拼接一律走
 * {@link WorkspaceLayout}，不自行拼字符串。
 * </p>
 * <p>
 * <b>并发</b>：后端跑虚拟线程池，禁止 {@code synchronized}。每个 {@code mediaId} 对应唯一文件名
 * （{@code media_<OrderedId>.<ext>}），写文件天然无冲突，无需额外锁；落盘复用 {@link AtomicFileWriter}
 * 的原子写（内部按路径隔离的 {@link java.util.concurrent.locks.ReentrantLock} 不触发虚拟线程 pinning），
 * 保证读取方不会读到半写文件。
 * </p>
 */
@Slf4j
@Component
public class LocalMediaStorage implements MediaStoragePort {

	/** 本地媒体文件 ID 前缀（mediaId = media_ + OrderedId.ascending()，即文件名主干） */
	private static final String MEDIA_ID_PREFIX = "media_";

	/** data URL 前缀（data:&lt;mime&gt;;base64,&lt;payload&gt;） */
	private static final String DATA_URL_PREFIX = "data:";

	/** data URL 中 base64 段与 mimeType 的分隔标记 */
	private static final String BASE64_MARKER = ";base64,";

	private final SessionPathCache cache;

	private final WorkspaceRepository workspaceRepository;

	public LocalMediaStorage(SessionPathCache cache, WorkspaceRepository workspaceRepository) {
		this.cache = cache;
		this.workspaceRepository = workspaceRepository;
	}

	@Override
	public MediaRef persistBase64(String base64Data, SessionId sessionId) {
		// 信任边界校验 + 解析 data URL：data:<mime>;base64,<payload>
		if (base64Data == null || !base64Data.startsWith(DATA_URL_PREFIX)) {
			throw new IllegalArgumentException("base64Data 必须以 data: 前缀开头");
		}
		int markerIdx = base64Data.indexOf(BASE64_MARKER);
		if (markerIdx < 0) {
			throw new IllegalArgumentException("base64Data 缺少 ;base64, 分隔符，格式应为 data:<mime>;base64,<payload>");
		}
		String mimeType = base64Data.substring(DATA_URL_PREFIX.length(), markerIdx);
		if (mimeType.isBlank()) {
			throw new IllegalArgumentException("base64Data 缺少 mimeType");
		}
		// payload 非合法 base64 时 Base64 解码抛 IllegalArgumentException（信任边界快速失败）
		byte[] payload = Base64.getDecoder().decode(base64Data.substring(markerIdx + BASE64_MARKER.length()));

		String mediaId = MEDIA_ID_PREFIX + OrderedId.ascending();
		Path mediaDir = resolveMediaDir(sessionId);
		Path target = mediaDir.resolve(mediaId + "." + extensionOf(mimeType));
		try {
			AtomicFileWriter.ensureDirectoryExists(mediaDir);
			// 复用 AtomicFileWriter 原子写惯例（tmp + ATOMIC_MOVE），读取方不会读到半写文件
			AtomicFileWriter.atomicWrite(target, payload);
		}
		catch (IOException e) {
			throw new IllegalStateException("写入媒体文件失败: " + target, e);
		}
		log.debug("[MEDIA] 已持久化媒体: sessionId={} mediaId={} ext={}", sessionId, mediaId, extensionOf(mimeType));
		return MediaRef.imageBase64(mediaId, mimeType);
	}

	@Override
	public byte[] loadBytes(MediaRef ref, SessionId sessionId) {
		// 信任边界：mediaId 为空（url 形态引用）或非 media_ 前缀直接拒绝
		if (ref == null || ref.mediaId() == null) {
			throw new IllegalArgumentException("mediaId 为空，仅支持 mediaId 形态的媒体引用");
		}
		String mediaId = ref.mediaId();
		if (!mediaId.startsWith(MEDIA_ID_PREFIX)) {
			throw new IllegalArgumentException("mediaId 必须以 media_ 前缀开头: " + mediaId);
		}
		Path mediaDir = resolveMediaDir(sessionId);
		// ponytail: 媒体目录只存本会话媒体，mediaId 即文件名主干，遍历找 startsWith(mediaId + ".") 的文件即可。
		// 天花板：目录文件数 O(n) 线性遍历；若未来单会话媒体文件极多，可升级为按 mediaId 直接拼接文件名读取。
		try (Stream<Path> entries = Files.list(mediaDir)) {
			Path file = entries.filter(Files::isRegularFile)
				.filter(p -> p.getFileName().toString().startsWith(mediaId + "."))
				.findFirst()
				.orElseThrow(() -> new IllegalStateException("媒体文件不存在: " + mediaId));
			return Files.readAllBytes(file);
		}
		catch (IOException e) {
			// 媒体目录不存在（NoSuchFileException）与读取失败统一按信任边界快速失败
			throw new IllegalStateException("读取媒体文件失败: " + mediaId + " (dir=" + mediaDir + ")", e);
		}
	}

	@Override
	public void deleteBySession(SessionId sessionId) {
		Path mediaDir = resolveMediaDir(sessionId);
		if (!Files.exists(mediaDir)) {
			return;
		}
		// 反向排序递归删除：先删文件再删目录
		try (Stream<Path> walk = Files.walk(mediaDir)) {
			walk.sorted(Comparator.reverseOrder()).forEach(p -> {
				try {
					Files.deleteIfExists(p);
				}
				catch (IOException e) {
					throw new UncheckedIOException(e);
				}
			});
		}
		catch (IOException | UncheckedIOException e) {
			throw new IllegalStateException("删除媒体目录失败: " + mediaDir, e);
		}
	}

	/**
	 * 解析会话媒体目录（端口只有 SessionId，cwd 经缓存 + workspace 仓储反查）。
	 */
	private Path resolveMediaDir(SessionId sessionId) {
		WorkspaceId workspaceId = cache.lookupWorkspaceId(sessionId);
		Workspace workspace = workspaceRepository.findById(workspaceId)
			.orElseThrow(() -> new IllegalStateException("工作区不存在: " + workspaceId));
		SessionId parentSessionId = cache.lookupParentSessionId(sessionId);
		return WorkspaceLayout.mediaDir(workspace.cwd(), sessionId, parentSessionId);
	}

	/**
	 * mimeType → 文件扩展名映射，其余未知类型默认 {@code jpg}。
	 */
	private static String extensionOf(String mimeType) {
		return switch (mimeType.toLowerCase()) {
			case "image/png" -> "png";
			case "image/jpeg", "image/jpg" -> "jpg";
			case "image/gif" -> "gif";
			case "image/webp" -> "webp";
			default -> "jpg";
		};
	}

}
