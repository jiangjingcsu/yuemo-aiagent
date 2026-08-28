package com.yuemo.ai.chat.domain.model.memory;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link MemoryMetadata} 元数据序列化往返单元测试。
 * <p>
 * 验证 Memory ↔ VectorStore Document.metadata 双向转换（设计文档 §5.5）： tags
 * 序列化为逗号分隔字符串、workspaceId/sessionId/source/extra 字段完整保留。
 * </p>
 */
@DisplayName("MemoryMetadata 元数据序列化")
class MemoryMetadataTest {

	@Test
	void create为null字段提供默认值() {
		MemoryMetadata meta = MemoryMetadata.create(null, null, null, null, null);
		assertThat(meta.tags()).isEmpty();
		assertThat(meta.source()).isEqualTo("MANUAL");
		assertThat(meta.workspaceId()).isNull();
		assertThat(meta.sessionId()).isNull();
		assertThat(meta.extra()).isEmpty();
	}

	@Test
	void toDocumentMetadata保留核心字段() {
		MemoryMetadata meta = MemoryMetadata.create(Map.of("pref", "pref"), "AGENT", "ws-1", "ses_1", Map.of());
		var doc = meta.toDocumentMetadata();

		assertThat(doc).containsEntry("source", "AGENT");
		assertThat(doc).containsEntry("workspaceId", "ws-1");
		assertThat(doc).containsEntry("sessionId", "ses_1");
		// tags 序列化为逗号分隔字符串
		assertThat(doc.get("tags")).isEqualTo("pref");
	}

	@Test
	void fromDocumentMetadata完整还原字段() {
		Map<String, Object> doc = new HashMap<>();
		doc.put("source", "AGENT");
		doc.put("workspaceId", "ws-1");
		doc.put("sessionId", "ses_1");
		doc.put("tags", "a,b");

		MemoryMetadata meta = MemoryMetadata.fromDocumentMetadata(doc);

		assertThat(meta.source()).isEqualTo("AGENT");
		assertThat(meta.workspaceId()).isEqualTo("ws-1");
		assertThat(meta.sessionId()).isEqualTo("ses_1");
		assertThat(meta.tags()).containsKeys("a", "b");
	}

	@Test
	void toDocument和fromDocument往返一致() {
		MemoryMetadata meta = MemoryMetadata.create(Map.of("x", "x"), "TURN_EXTRACTION", "ws-1", "ses_2",
				Map.of("extraKey", "extraVal"));

		MemoryMetadata round = MemoryMetadata.fromDocumentMetadata(meta.toDocumentMetadata());

		assertThat(round.source()).isEqualTo(meta.source());
		assertThat(round.workspaceId()).isEqualTo(meta.workspaceId());
		assertThat(round.sessionId()).isEqualTo(meta.sessionId());
		assertThat(round.tags()).isEqualTo(meta.tags());
		assertThat(round.extra()).containsEntry("extraKey", "extraVal");
	}

	@Test
	void fromDocumentMetadata对null安全() {
		MemoryMetadata meta = MemoryMetadata.fromDocumentMetadata(null);
		assertThat(meta.source()).isEqualTo("MANUAL");
		assertThat(meta.tags()).isEmpty();
	}

}
