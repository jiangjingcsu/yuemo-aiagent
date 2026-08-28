package com.yuemo.ai.chat.domain.model.session.message;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.capability.skill.ReferenceMarker;
import com.yuemo.ai.chat.domain.model.capability.skill.SkillDefinition;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.registry.SkillRegistry;

/**
 * 结构化 parts → 最终 prompt 文本解析器。
 * <p>
 * 从 SessionApplicationService 内联逻辑抽出，独立成纯领域组件便于单测： text 直接拼接；skill 查 SkillRegistry 命中则拼标记
 * + 收集 referencedSkills/skillDescriptions； file/directory 相对化 + 回退绝对路径后拼标记（路径不存在则跳过标记， 与
 * skill 不存在跳过一致）；command 抛业务异常（前端应拦截）。
 * </p>
 */
public final class PromptPartsResolver {

	private PromptPartsResolver() {
	}

	/** 解析结果：最终 prompt 文本 + 引用技能元数据 */
	public record Resolved(String prompt, List<String> referencedSkills, Map<String, String> skillDescriptions) {
	}

	/**
	 * 解析 parts 为最终 prompt 文本。
	 * @param parts 用户输入 parts（非空）
	 * @param workspace 工作区聚合根（cwd 相对化 + skill 查找）
	 * @param skillRegistry 技能注册表（skill 存在性 + 描述）
	 * @param pathExists 路径存在校验（file/directory 引用的绝对路径不存在则跳过标记）
	 * @return 解析结果
	 * @throws BusinessException parts 含 CommandPart 时抛出（前端应拦截）
	 */
	public static Resolved resolve(List<MessagePart> parts, Workspace workspace, SkillRegistry skillRegistry,
			Predicate<Path> pathExists) {
		StringBuilder sb = new StringBuilder();
		List<String> referencedSkills = new ArrayList<>();
		Map<String, String> skillDescriptions = new LinkedHashMap<>();
		for (MessagePart part : parts) {
			switch (part) {
				case TextPart t -> sb.append(t.content());
				case SkillPart s -> {
					Optional<SkillDefinition> found = skillRegistry.findByName(s.name(), workspace);
					if (found.isPresent()) {
						sb.append(ReferenceMarker.renderSkill(s.name()));
						referencedSkills.add(s.name());
						skillDescriptions.put(s.name(), found.get().description());
					}
				}
				case FilePart f -> {
					// 存在校验：文件/目录已被删除则跳过标记（与 skill 不存在跳过一致）
					if (pathExists.test(Path.of(f.path()))) {
						// 相对化（统一 / 分隔符），不在 cwd 内回退绝对路径
						String rel = ReferenceMarker.relativize(workspace.cwd(), f.path());
						String display = rel != null ? rel : f.path().replace('\\', '/');
						// ponytail: 跨工作区插入时前端乐观标记用文档树 cwd、后端用会话 cwd，相对/绝对可能不一致，
						// onPrompted 按 FIFO 匹配（非文本），仅造成展示瞬变，无功能错配
						sb.append(ReferenceMarker.renderFile(f.kind(), display));
					}
				}
				case CommandPart c ->
					throw new BusinessException(AppError.BAD_REQUEST, "命令不支持通过 parts 发送，前端应拦截: " + c.name());
			}
		}
		return new Resolved(sb.toString().trim(), referencedSkills, skillDescriptions);
	}

}
