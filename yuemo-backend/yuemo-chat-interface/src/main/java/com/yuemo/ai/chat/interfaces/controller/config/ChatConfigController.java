package com.yuemo.ai.chat.interfaces.controller.config;

import java.util.Map;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.ChatSection;
import com.yuemo.ai.chat.domain.model.configuration.ConfigSegment;
import com.yuemo.ai.chat.interfaces.dto.SegmentResponse;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 聊天业务配置 Controller（chat 段）。
 * <p>
 * 对应前端设置页「聊天」tab，管理 ask/compaction/llmHttp/retry/turn/todo/debug/sse/event/prompt 等子段。
 * PATCH 后通过 {@code ChatConfigChangedEvent} 触发副作用：
 * <ul>
 * <li>{@code llmHttp.chunkTimeoutMs} 变化 → {@code CompactingToolCallingAdvisor} 热更新</li>
 * <li>{@code llmHttp} 其他超时项变化 → {@code ChatModelRegistry.reload()} 重建 ChatModel</li>
 * </ul>
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["GET /api/config/chat"] --> B["getSegment(CHAT) 返回 ChatSection"]
 *     C["PATCH /api/config/chat"] --> D["patchSegment(CHAT, {compaction.tokenThreshold: 200000})"]
 *     D --> E["写盘 + 合并 + 发布 ChatConfigChangedEvent"]
 *     E --> F["ChatConfigChangedListener → advisor 热更新 / ChatModel/ChatClient 重建"]
 * ```
 * @formatter:on
 */
@RestController
@RequestMapping("/api/config/chat")
public class ChatConfigController {

	private final AdminApplicationService adminService;

	public ChatConfigController(AdminApplicationService adminService) {
		this.adminService = adminService;
	}

	/** 获取 chat 段生效值 + chat 段字段元数据 */
	@GetMapping
	public SegmentResponse<ChatSection> get() {
		return SegmentResponse.of((ChatSection) adminService.getSegment(ConfigSegment.CHAT),
				adminService.listSegmentMetadata(ConfigSegment.CHAT));
	}

	/**
	 * PATCH chat 段字段。
	 * @param patches 相对段根路径，如 {@code {"compaction.autoCompactThresholdPct": 0.85}}（不是
	 * {@code {"chat.compaction.autoCompactThresholdPct": ...}}），null 值表示删除字段回退 yml 默认
	 * @return 新 chat 段生效值
	 */
	@PatchMapping
	public ChatSection patch(@RequestBody Map<String, Object> patches) {
		return (ChatSection) adminService.patchSegment(ConfigSegment.CHAT, patches);
	}

}
