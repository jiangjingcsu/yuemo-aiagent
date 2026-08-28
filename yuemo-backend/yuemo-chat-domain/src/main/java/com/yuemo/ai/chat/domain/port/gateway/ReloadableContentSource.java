package com.yuemo.ai.chat.domain.port.gateway;

import com.yuemo.ai.chat.domain.model.capability.content.ContentFingerprint;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;

/**
 * 可动态感知的内容源统一接口 —— skill/agent/rules/yuemo.md 四类内容各自实现。
 * <p>
 * 动态感知引擎 {@code ContentChangeGauge} 在 LLM 请求前对每个源做「请求驱动的惰性指纹校验」： 调用
 * {@link #fingerprint(Workspace)} 计算当前差异指纹并与上次快照比对；变化则调 {@link #reload()} 清缓存重扫， 随后由协调者重拼
 * ChatContext 双通道 prompt sections。
 * </p>
 * <p>
 * <b>不监听文件变更</b>：本接口的感知完全由请求驱动（LLM 调用前），不引入常驻 watcher 或轮询线程， 尊重「桌面端 + 低频聊天」场景（设计文档
 * §7.1）。指纹未变的调用零读盘零解析。
 * </p>
 * <p>
 * <b>MCP 不实现本接口</b>：MCP 是远程连接、全局配置、无 workspace 维度，语义不贴（对接的是 {@code mcp.json} 单文件 + 重连
 * server），由 {@code ContentChangeGauge} 单独做单文件指纹兜底。
 * </p>
 */
public interface ReloadableContentSource {

	/**
	 * 内容类型标识（skill / agent / rule / yuemo）。
	 * @return 唯一标识，用于指纹缓存 key 前缀与变化回调识别
	 */
	String resourceType();

	/**
	 * 计算当前内容差异指纹（全局 + 当前 workspace 项目级 + 外部兼容目录聚合结果）。
	 * <p>
	 * 实现方计算需感知目录的指纹并聚合。workspace 为 null 时仅计算全局部分。目录不存在返回
	 * {@link ContentFingerprint#EMPTY}。指纹未变化时引擎不做任何 reload。
	 * </p>
	 * @param workspace 工作区聚合根（可为 null，此时仅全局内容）
	 * @return 当前聚合指纹
	 */
	ContentFingerprint fingerprint(Workspace workspace);

	/**
	 * 触发重载：内部对接各现有 {@code reload()}（清空项目级缓存 + 原子替换全局快照）。 由引擎在检测到指纹变化后调用，保证本次调用即用最新内容。
	 */
	void reload();

}