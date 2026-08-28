package com.yuemo.ai.chat.domain.model.session.message;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.ConfigSource;
import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.capability.skill.SkillDefinition;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.registry.SkillRegistry;

class PromptPartsResolverTest {

	private final SkillRegistry skillRegistry = mock(SkillRegistry.class);

	private final Workspace workspace = mock(Workspace.class);

	@Test
	@DisplayName("text + skill + file + directory 混合按序解析为标记文本")
	void mixedPartsPreserveOrder() {
		when(workspace.cwd()).thenReturn(Path.of("d:/workspace"));
		when(skillRegistry.findByName("pdf-tools", workspace)).thenReturn(Optional.of(SkillDefinition.of("pdf-tools",
				"合并 PDF", null, ResourceScope.EMBEDDED, ConfigSource.YUEMO, List.of(), List.of(), "")));

		List<MessagePart> parts = List.of(new TextPart("帮我"), new SkillPart("pdf-tools", "project"), new TextPart("处理"),
				new FilePart("file", "d:/workspace/src/Main.java"), new TextPart("和目录"),
				new FilePart("directory", "d:/workspace/docs"));

		PromptPartsResolver.Resolved resolved = PromptPartsResolver.resolve(parts, workspace, skillRegistry, p -> true);

		assertThat(resolved.prompt()).isEqualTo("帮我<yuemo_ref kind=\"skill\" name=\"pdf-tools\"/>处理"
				+ "<yuemo_ref kind=\"file\" path=\"src/Main.java\"/>和目录<yuemo_ref kind=\"directory\" path=\"docs\"/>");
		assertThat(resolved.referencedSkills()).containsExactly("pdf-tools");
		assertThat(resolved.skillDescriptions()).containsEntry("pdf-tools", "合并 PDF");
	}

	@Test
	@DisplayName("文件不在 cwd 内回退绝对路径（统一 / 分隔符）")
	void fileOutsideCwdFallsBackAbsolute() {
		when(workspace.cwd()).thenReturn(Path.of("d:/workspace"));
		List<MessagePart> parts = List.of(new FilePart("file", "e:/other/a.txt"));
		PromptPartsResolver.Resolved resolved = PromptPartsResolver.resolve(parts, workspace, skillRegistry, p -> true);
		assertThat(resolved.prompt()).isEqualTo("<yuemo_ref kind=\"file\" path=\"e:/other/a.txt\"/>");
	}

	@Test
	@DisplayName("skill 不存在则跳过标记")
	void unknownSkillSkipped() {
		when(workspace.cwd()).thenReturn(Path.of("d:/workspace"));
		when(skillRegistry.findByName("nope", workspace)).thenReturn(Optional.empty());
		PromptPartsResolver.Resolved resolved = PromptPartsResolver.resolve(List.of(new SkillPart("nope", "project")),
				workspace, skillRegistry, p -> true);
		assertThat(resolved.prompt()).isEmpty();
		assertThat(resolved.referencedSkills()).isEmpty();
	}

	@Test
	@DisplayName("文件/目录不存在则跳过标记（不追加任何标记）")
	void missingFileSkipped() {
		when(workspace.cwd()).thenReturn(Path.of("d:/workspace"));
		List<MessagePart> parts = List.of(new TextPart("处理"), new FilePart("file", "d:/workspace/gone.java"),
				new FilePart("directory", "d:/workspace/gone-dir"));
		PromptPartsResolver.Resolved resolved = PromptPartsResolver.resolve(parts, workspace, skillRegistry,
				p -> false);
		assertThat(resolved.prompt()).isEqualTo("处理");
	}

	@Test
	@DisplayName("CommandPart 抛 BusinessException")
	void commandPartRejected() {
		when(workspace.cwd()).thenReturn(Path.of("d:/workspace"));
		assertThatThrownBy(() -> PromptPartsResolver.resolve(List.of(new CommandPart("help")), workspace, skillRegistry,
				p -> true))
			.isInstanceOf(BusinessException.class);
	}

}
