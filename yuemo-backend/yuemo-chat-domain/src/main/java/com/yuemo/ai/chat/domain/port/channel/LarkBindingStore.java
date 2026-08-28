package com.yuemo.ai.chat.domain.port.channel;

import java.util.List;
import java.util.Optional;

import com.yuemo.ai.chat.domain.model.channel.lark.ChatWorkspaceBindings;

/**
 * 飞书会话/项目映射存储端口。
 * <p>
 * 把飞书侧的身份收敛到 Agent 的双定位键，持久化为两类映射：
 * </p>
 * <ul>
 * <li><b>项目绑定（一档多项目 + 激活指针）</b>：{@code chatId -> ChatWorkspaceBindings}。一个会话可绑定多个项目
 * （workspace），{@link ChatWorkspaceBindings#activeWorkspaceId()} 记录当前激活的工作区；directory 决定
 * WorkspaceId 与文件操作范围（安全边界，禁止消息文本夹带路径覆盖）。切换工作区仅移动激活指针，不删除其它绑定。</li>
 * <li><b>会话映射（按工作区隔离）</b>：{@code (chatId, workspaceId, userId) -> sessionId}。同一用户在同一个会话的
 * 不同工作区下各自拥有独立上下文，首次交互自动创建并落盘，后续复用；切换工作区/会话即调整该映射。</li>
 * </ul>
 * <p>
 * 具体持久化实现归 infrastructure（当前用 JSON 文件 + {@code WorkspaceLayout} 路径）；此端口隐藏存储细节。
 * </p>
 */
public interface LarkBindingStore {

	/**
	 * 查询会话绑定的工作区集合与激活指针。
	 * @param chatId 飞书会话 ID
	 * @return 已绑定工作区集合（含 active 指针）；未绑定任何工作区时返回 {@link Optional#empty()}
	 */
	Optional<ChatWorkspaceBindings> workspaceBindingsForChat(String chatId);

	/**
	 * 记录会话 -> 工作区绑定并设为激活（覆盖式：同名 workspace 更新目录/展示名，其余绑定保留）。
	 * @param chatId 飞书会话 ID
	 * @param workspaceId 工作区 ID（Agent {@code WorkspaceId} 字符串，与桌面端同一套 ID）
	 * @param directory 项目目录绝对路径
	 * @param name 工作区展示名
	 */
	void bindWorkspace(String chatId, String workspaceId, String directory, String name);

	/**
	 * 切换会话激活工作区（仅移动 active 指针，不删除其它绑定）。
	 * @param chatId 飞书会话 ID
	 * @param workspaceId 目标工作区 ID（必须已绑定，否则抛出 {@link IllegalArgumentException}）
	 */
	void switchActiveWorkspace(String chatId, String workspaceId);

	/**
	 * 查询会话当前激活工作区绑定的项目目录。
	 * @param chatId 飞书会话 ID
	 * @return 激活工作区绑定的项目目录绝对路径；未绑定时返回 {@link Optional#empty()}
	 */
	Optional<String> directoryForChat(String chatId);

	/**
	 * 反向查询「当前激活工作区」绑定到指定项目目录的所有会话（供「前端会话镜像推送」按目录定位目标会话）。
	 * <p>
	 * 仅匹配激活工作区：会话若已用 /yuemo 切到其它工作区，即使该目录仍在该会话的历史绑定里，也不再收到该目录的会话镜像， 据此避免跨工作区串流（与
	 * {@link #directoryForChat} 的激活语义一致）。
	 * </p>
	 * @param directory 项目目录绝对路径
	 * @return 激活工作区指向该目录的会话 chat_id 列表（无匹配时返回空列表）
	 */
	List<String> chatIdsForDirectory(String directory);

	/**
	 * 查询某用户在指定会话、指定工作区下绑定的会话 ID。
	 * @param chatId 飞书会话 ID
	 * @param workspaceId 工作区 ID
	 * @param userId 飞书用户 open_id
	 * @return 已绑定的会话 ID；该工作区下首次交互（尚未绑定）时返回 {@link Optional#empty()}
	 */
	Optional<String> sessionIdFor(String chatId, String workspaceId, String userId);

	/**
	 * 记录 (chatId, workspaceId, userId) -> sessionId 绑定（覆盖式）。
	 * @param chatId 飞书会话 ID
	 * @param workspaceId 工作区 ID
	 * @param userId 飞书用户 open_id
	 * @param sessionId Agent 会话 ID
	 */
	void bindSession(String chatId, String workspaceId, String userId, String sessionId);

}
