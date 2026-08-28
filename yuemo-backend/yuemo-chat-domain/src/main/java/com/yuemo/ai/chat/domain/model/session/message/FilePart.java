package com.yuemo.ai.chat.domain.model.session.message;

import com.fasterxml.jackson.annotation.JsonTypeName;

/**
 * 文件/目录引用 chip —— 用户在左侧文档树右键「添加到聊天框」插入的路径引用。
 * <p>
 * 仅携带 kind + path 元数据：path 为绝对路径（文档树 ground truth），后端 {@code PromptPartsResolver} 相对化为相对
 * cwd 路径后注入 prompt 标记，避免跨工作区 插入时相对基准错乱。
 * </p>
 *
 * @param kind 引用类型（{@code file}|{@code directory}）
 * @param path 绝对路径（文档树节点 path，不可为空）
 */
@JsonTypeName(MessagePart.FILE)
public record FilePart(String kind, String path) implements MessagePart {

	public FilePart {
		if (kind == null || !(kind.equals(MessagePart.FILE) || kind.equals(MessagePart.DIRECTORY))) {
			throw new IllegalArgumentException("kind 必须为 file 或 directory");
		}
		if (path == null || path.isBlank()) {
			throw new IllegalArgumentException("path 不能为空");
		}
	}

}
