package com.yuemo.ai.chat.infrastructure.channel.lark;

import java.util.LinkedHashMap;
import java.util.Map;

import com.yuemo.ai.chat.domain.model.channel.lark.ChatWorkspaceBindings;

/**
 * 飞书绑定文件根类型（JSON 持久化形状）。
 * <p>
 * 对应 {@code ~/.yuemoagent/lark-bindings.json} 的结构：
 * </p>
 * <pre>
 * {
 *   "chatBindings": {
 *     "oc_xxx": {
 *       "activeWorkspaceId": "ws_xxx",
 *       "workspaces": {
 *         "ws_xxx": { "directory": "D:\\proj1", "name": "项目1" },
 *         "ws_yyy": { "directory": "D:\\proj2", "name": "项目2" }
 *       }
 *     }
 *   },
 *   "sessionsByChat": {
 *     "oc_xxx": {
 *       "ws_xxx": { "ou_xxx": "ses_xxx" }
 *     }
 *   }
 * }
 * </pre>
 *
 * @param chatBindings 会话 -> 工作区绑定集合（一档多项目 + 激活指针，见
 * {@link com.yuemo.ai.chat.domain.port.channel.LarkBindingStore#workspaceBindingsForChat}）
 * @param sessionsByChat (chatId, workspaceId, userId) -> 会话 ID
 * 映射（{@code chatId -> (workspaceId -> (userId -> sessionId)}），见
 * {@link com.yuemo.ai.chat.domain.port.channel.LarkBindingStore#sessionIdFor}
 */
public record LarkBindings(Map<String, ChatWorkspaceBindings> chatBindings,
		Map<String, Map<String, Map<String, String>>> sessionsByChat) {

	/** 空绑定（文件不存在/为空时兜底），返回可变 Map 供后续读-改-写。 */
	public static LarkBindings empty() {
		return new LarkBindings(new LinkedHashMap<>(), new LinkedHashMap<>());
	}

}