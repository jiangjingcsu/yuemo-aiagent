package com.yuemo.ai.chat.domain.model.session;

import java.util.List;

import com.yuemo.ai.chat.domain.model.session.identity.Identifier;

/**
 * 回滚状态值对象。
 * <p>
 * 记录待回滚的会话状态，包含目标消息 ID 和受影响文件的备份路径列表。 用于支持"撤销到某条消息"的功能。
 * </p>
 *
 * @param messageId 回滚目标消息 ID（Identifier 父接口，兼容各类消息 ID）
 * @param fileBackups 受影响文件的备份路径列表
 */
public record RevertState(Identifier messageId, List<String> fileBackups) {
}
