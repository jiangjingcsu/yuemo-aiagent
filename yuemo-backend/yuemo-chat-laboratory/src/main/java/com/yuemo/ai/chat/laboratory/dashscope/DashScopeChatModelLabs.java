package com.yuemo.ai.chat.laboratory.dashscope;

/**
 * DashScope ChatModel 实验占位类。
 * <p>
 * 目的：评估是否接入 DashScope 平台的 ChatModel（文本对话模型）。
 * 当前不参与后端运行时执行，仅作为实验代码存放于此，待验证可行性后再决定是否迁移到正式模块。
 * </p>
 * <p>
 * 说明：DashScope 兼容 OpenAI 协议，正式接入时可复用 {@code spring-ai-openai} 的 HTTP 客户端，
 * 此处仅记录评估信息，不引入实际实现。
 * </p>
 *
 * @author yuemo
 */
public final class DashScopeChatModelLabs {

	private DashScopeChatModelLabs() {
	}

	/** DashScope 对话模型 API 端点（OpenAI 兼容） */
	public static final String BASE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1";

	/** 待评估的 DashScope 对话模型标识 */
	public static final String DEFAULT_MODEL = "qwen-plus";

}