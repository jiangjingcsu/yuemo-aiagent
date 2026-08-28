package com.yuemo.ai.chat.interfaces.dto;

import java.util.Map;

import jakarta.validation.constraints.NotNull;

/**
 * 用户问题回复请求 DTO。
 *
 * <p>
 * 前端收到 {@code session.next.user_question.asked} SSE 事件后展示多问题选择对话框， 用户选择后调用 {@code POST
 * /api/session/{id}/questions/{askId}/resolve} 端点提交此请求体。 answers 为 question 文本 → 选中
 * option label 的映射（多选时多个 label 以逗号分隔）。
 * </p>
 *
 * @param answers 问题文本 → 用户选择的 label
 */
public record UserQuestionResolveRequest(@NotNull Map<String, String> answers) {
}
