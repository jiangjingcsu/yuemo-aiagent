package com.yuemo.ai.chat.infrastructure.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.yuemo.ai.chat.domain.model.chatcontext.MediaRef;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.repository.WorkspaceRepository;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;
import com.yuemo.ai.chat.infrastructure.persistence.SessionPathCache;

/**
 * {@link LocalMediaStorage} 自检测试（逻辑一坏即报错）。
 * <p>
 * 隔离方案：{@code @TempDir} 注入临时目录 + {@link WorkspaceLayout#resetBaseDirForTest} 重定向全局基础目录， 与
 * infra 既有测试（如 YuemoJsonlSessionRepositorySaveMetaUsageTest）一致，不污染真实
 * {@code ~/.yuemoagent}。 {@link SessionPathCache} / {@link WorkspaceRepository} 用 Mockito
 * mock（真实 Workspace 以临时目录为 cwd）， 不启动 Spring 容器。
 * </p>
 */
@DisplayName("LocalMediaStorage 本地媒体存储")
class LocalMediaStorageTest {

	@TempDir
	Path tempDir;

	private final SessionPathCache cache = mock(SessionPathCache.class);

	private final WorkspaceRepository workspaceRepository = mock(WorkspaceRepository.class);

	private Workspace workspace;

	private SessionId sessionId;

	private LocalMediaStorage storage;

	@BeforeEach
	void setUp() {
		// 重定向基础目录到临时目录，避免污染真实 ~/.yuemoagent
		WorkspaceLayout.resetBaseDirForTest(tempDir);

		workspace = Workspace.create("项目A", tempDir.resolve("projA"));
		sessionId = SessionId.create();
		WorkspaceId workspaceId = workspace.id();
		when(cache.lookupWorkspaceId(sessionId)).thenReturn(workspaceId);
		when(cache.lookupParentSessionId(sessionId)).thenReturn(null);
		when(workspaceRepository.findById(workspaceId)).thenReturn(Optional.of(workspace));

		storage = new LocalMediaStorage(cache, workspaceRepository);
	}

	/** 当前会话媒体目录（与实现同源，由 WorkspaceLayout 解析） */
	private Path mediaDir() {
		return WorkspaceLayout.mediaDir(workspace.cwd(), sessionId, null);
	}

	private String dataUrlOf(String mimeType, byte[] payload) {
		return "data:" + mimeType + ";base64," + Base64.getEncoder().encodeToString(payload);
	}

	@Test
	@DisplayName("persist 落盘后 load 回读字节与原 base64 payload 一致")
	void persist_then_load_roundTrip() throws Exception {
		byte[] raw = "你好，图片内容".getBytes(StandardCharsets.UTF_8);
		MediaRef ref = storage.persistBase64(dataUrlOf("image/png", raw), sessionId);

		assertThat(ref.isBase64()).isTrue();
		assertThat(storage.loadBytes(ref, sessionId)).isEqualTo(raw);
		// 落盘位置：<sessionDir>/media/<mediaId>.png
		assertThat(mediaDir().resolve(ref.mediaId() + ".png")).exists();
	}

	@Test
	@DisplayName("mimeType → 扩展名映射：png/jpeg/webp/未知类型（默认 jpg）各自正确")
	void mimeType_to_ext_mapping() throws Exception {
		byte[] raw = "字节内容".getBytes(StandardCharsets.UTF_8);
		// png → .png
		MediaRef png = storage.persistBase64(dataUrlOf("image/png", raw), sessionId);
		assertThat(mediaDir().resolve(png.mediaId() + ".png")).exists();
		// jpeg → .jpg
		MediaRef jpeg = storage.persistBase64(dataUrlOf("image/jpeg", raw), sessionId);
		assertThat(mediaDir().resolve(jpeg.mediaId() + ".jpg")).exists();
		// webp → .webp
		MediaRef webp = storage.persistBase64(dataUrlOf("image/webp", raw), sessionId);
		assertThat(mediaDir().resolve(webp.mediaId() + ".webp")).exists();
		// 未知类型（image/bmp）→ 默认 .jpg
		MediaRef unknown = storage.persistBase64(dataUrlOf("image/bmp", raw), sessionId);
		assertThat(mediaDir().resolve(unknown.mediaId() + ".jpg")).exists();
	}

	@Test
	@DisplayName("data URL 非法格式（非 data: 开头 / 缺 ;base64, 分隔符）抛 IllegalArgumentException")
	void illegal_data_url_rejected() {
		assertThatThrownBy(() -> storage.persistBase64("not-a-data-url", sessionId))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> storage.persistBase64("data:image/png;base64", sessionId))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> storage.persistBase64(null, sessionId)).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	@DisplayName("生成的 mediaId 带 media_ 前缀")
	void mediaId_has_prefix() {
		MediaRef ref = storage.persistBase64(dataUrlOf("image/png", new byte[] { 1, 2, 3 }), sessionId);
		assertThat(ref.mediaId()).startsWith("media_");
	}

	@Test
	@DisplayName("deleteBySession 后媒体目录不存在")
	void deleteBySession_removes_media_dir() {
		storage.persistBase64(dataUrlOf("image/png", new byte[] { 1, 2, 3 }), sessionId);
		assertThat(mediaDir()).exists();

		storage.deleteBySession(sessionId);

		assertThat(mediaDir()).doesNotExist();
	}

	@Test
	@DisplayName("url 形态引用（mediaId 为空）调用 loadBytes 抛 IllegalArgumentException")
	void url_ref_rejected_on_load() {
		MediaRef urlRef = MediaRef.imageRef("https://example.com/a.png");
		assertThatThrownBy(() -> storage.loadBytes(urlRef, sessionId)).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	@DisplayName("loadBytes 文件缺失抛 IllegalStateException（信任边界快速失败）")
	void loadBytes_missing_file_fails_fast() {
		// 未 persist 直接按伪造 mediaId 读取，目录不存在 / 文件不存在均快速失败
		MediaRef ghost = MediaRef.imageBase64("media_" + "ghost", "image/png");
		assertThatThrownBy(() -> storage.loadBytes(ghost, sessionId)).isInstanceOf(IllegalStateException.class);
	}

}
