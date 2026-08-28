package com.yuemo.ai.chat.application.result;

/**
 * 工作区摘要（含 session 计数），供前端启动时一次性加载。
 * <p>
 * 与 {@link WorkspaceResult} 的区别：本结果聚合了 session 数量，避免前端在初始化阶段为每个 workspace 单独调用
 * listSessions 端点。session 计数仅含主 session（不含子 session）。
 * </p>
 *
 * @param id 工作区 ID
 * @param name 工作区名称
 * @param cwd 主工作目录（字符串形式）
 * @param sessionCount 主 session 数量
 */
public record WorkspaceSummaryResult(String id, String name, String cwd, long sessionCount) {
}
