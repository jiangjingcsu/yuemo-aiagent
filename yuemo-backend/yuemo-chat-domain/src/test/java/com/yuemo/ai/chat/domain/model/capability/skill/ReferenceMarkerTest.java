package com.yuemo.ai.chat.domain.model.capability.skill;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ReferenceMarkerTest {

	@Test
	@DisplayName("renderSkill 产出统一 skill 标记")
	void renderSkill() {
		assertThat(ReferenceMarker.renderSkill("pdf-tools"))
			.isEqualTo("<yuemo_ref kind=\"skill\" name=\"pdf-tools\"/>");
	}

	@Test
	@DisplayName("renderFile 产出 file/directory 标记")
	void renderFile() {
		assertThat(ReferenceMarker.renderFile("file", "src/Main.java"))
			.isEqualTo("<yuemo_ref kind=\"file\" path=\"src/Main.java\"/>");
		assertThat(ReferenceMarker.renderFile("directory", "docs"))
			.isEqualTo("<yuemo_ref kind=\"directory\" path=\"docs\"/>");
	}

	@Test
	@DisplayName("relativize 相对化并统一 / 分隔符")
	void relativize() {
		Path cwd = Path.of("d:/workspace");
		assertThat(ReferenceMarker.relativize(cwd, "d:/workspace/src/Main.java")).isEqualTo("src/Main.java");
		assertThat(ReferenceMarker.relativize(cwd, "d:/workspace\\docs\\sub")).isEqualTo("docs/sub");
	}

	@Test
	@DisplayName("relativize 不在 cwd 内返回 null")
	void relativizeOutside() {
		assertThat(ReferenceMarker.relativize(Path.of("d:/workspace"), "e:/other/a.txt")).isNull();
	}

	@Test
	@DisplayName("replaceAll：skill 按描述映射替换，file/directory 直接替换")
	void replaceAll() {
		String text = "<yuemo_ref kind=\"skill\" name=\"pdf-tools\"/> 帮我 <yuemo_ref kind=\"file\" path=\"src/Main.java\"/> 和 <yuemo_ref kind=\"directory\" path=\"docs\"/>";
		Map<String, String> skillDescs = Map.of("pdf-tools", "合并 PDF");
		String result = ReferenceMarker.replaceAll(text, skillDescs);
		assertThat(result).isEqualTo("[技能: pdf-tools] 帮我 [文件: src/Main.java] 和 [目录: docs]");
	}

	@Test
	@DisplayName("replaceAll：兼容旧存储标记 yuemo_slash_lable 替换为短引用")
	void replaceAllLegacySlashLabel() {
		assertThat(
				ReferenceMarker.replaceAll("<yuemo_slash_lable name=\"old-skill\" /> hi", Map.of("old-skill", "desc")))
			.isEqualTo("[技能: old-skill] hi");
	}

	@Test
	@DisplayName("replaceAll：未在映射中的 skill 标记保留原样")
	void replaceAllUnknownSkillKept() {
		String text = "<yuemo_ref kind=\"skill\" name=\"unknown\"/> hi";
		assertThat(ReferenceMarker.replaceAll(text, Map.of("other", "desc")))
			.isEqualTo("<yuemo_ref kind=\"skill\" name=\"unknown\"/> hi");
	}

	@Test
	@DisplayName("strip：剥离 skill/file/directory 标记并保留引用对象名")
	void strip() {
		String text = "<yuemo_ref kind=\"skill\" name=\"pdf-tools\"/> 帮我 <yuemo_ref kind=\"file\" path=\"src/Main.java\"/> 和 <yuemo_ref kind=\"directory\" path=\"docs\"/>";
		assertThat(ReferenceMarker.strip(text)).isEqualTo("pdf-tools 帮我 src/Main.java 和 docs");
	}

	@Test
	@DisplayName("strip：兼容旧格式 yuemo_slash_lable 保留 name")
	void stripLegacySlashLabel() {
		assertThat(ReferenceMarker.strip("<yuemo_slash_lable name=\"old-skill\" /> hi")).isEqualTo("old-skill hi");
	}

	@Test
	@DisplayName("strip：无标记文本原样返回")
	void stripNoMarker() {
		assertThat(ReferenceMarker.strip("帮我处理一下")).isEqualTo("帮我处理一下");
	}

}
