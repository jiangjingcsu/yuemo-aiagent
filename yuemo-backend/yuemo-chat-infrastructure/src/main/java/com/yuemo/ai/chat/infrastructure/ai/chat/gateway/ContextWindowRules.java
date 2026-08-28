package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.chatcontext.ContextWindowInfo;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.infrastructure.ai.chat.ChatModelRegistry;

import org.springframework.stereotype.Component;

/**
 * 上下文窗口计算规则（唯一规则源）。
 * <p>
 * <b>定位</b>：承载"上下文计算规则"的全部规则与常量，产出不可变的 {@link ContextWindowInfo}。
 * 压缩触发（{@link SpringAiContextCompactor}）、前端快照（{@code ChatContextSnapshot}）均从此组件取值，
 * 避免规则散落多处。后期若需修改上下文计算规则（窗口构成 / 三档阈值 / 切分预算）， 只需改动本组件，无需到处修改。
 * </p>
 * <p>
 * <b>计算要点</b>：
 * </p>
 * <ul>
 * <li>窗口构成取自模型定义：{@code maxContextTokens = inputMaxTokens}（最大上下文），
 * {@code reservedOutputTokens = maxTokens}（最大输出，即进度条最右侧预留段）。</li>
 * <li>{@code effectiveWindow = maxContextTokens - max(reservedOutputTokens, reservedTokens)}，
 * 预留段取主输出上限与摘要输出预留（{@code compaction.reservedTokens}）的较大值，
 * 三档阈值（warning/autoCompact/hardLimit）按有效窗口百分比缩放。</li>
 * <li>模型不存在或字段未配置时，用固定默认值兜底（{@code maxTokens=32000}、
 * {@code inputMaxTokens=128000}），保证右侧栏快照与真实压缩触发始终基于同一份窗口数据，无回退分支。</li>
 * <li>{@code preserveRecentTokens} 近端保留预算：显式配置优先，否则按
 * {@code max(MIN, min(MAX, effectiveWindow*0.25))} 自适应。</li>
 * </ul>
 *
 * @author yuemo
 */
@Component
public class ContextWindowRules {

	/** maxTokens 未配置时的默认最大输出 token（对齐 ChatModelRegistry 的 OpenAI 协议默认值） */
	private static final long DEFAULT_MAX_TOKENS = 32_000L;

	/** inputMaxTokens 未配置时的默认最大上下文窗口 */
	private static final long DEFAULT_INPUT_MAX_TOKENS = 128_000L;

	/** preserveRecentTokens 自适应下限（对齐 opencode MIN_PRESERVE_RECENT_TOKENS） */
	private static final long MIN_PRESERVE_RECENT_TOKENS = 2_000L;

	/** preserveRecentTokens 自适应上限（对齐 opencode MAX_PRESERVE_RECENT_TOKENS） */
	private static final long MAX_PRESERVE_RECENT_TOKENS = 8_000L;

	/** preserveRecentTokens 自适应比例：effectiveWindow × 此系数（对齐 opencode 0.25） */
	private static final double PRESERVE_RECENT_RATIO = 0.25;

	private final BusinessConfigPort businessConfigPort;

	/** ChatModel 注册中心：查询 per-model 的 inputMaxTokens 用于窗口计算 */
	private final ChatModelRegistry chatModelRegistry;

	public ContextWindowRules(BusinessConfigPort businessConfigPort, ChatModelRegistry chatModelRegistry) {
		this.businessConfigPort = businessConfigPort;
		this.chatModelRegistry = chatModelRegistry;
	}

	/**
	 * 读取当前生效的压缩配置（yml 默认 + json 覆盖合并结果，每次调用拿最新快照）。
	 */
	private ChatSettings.Compaction compactionConfig() {
		return businessConfigPort.current().chat().compaction();
	}

	/**
	 * 计算当前上下文窗口信息（窗口构成 + 三档阈值 + 切分预算）。
	 * @param model 当前模型选择，可为 null（走固定回退）
	 * @return 不可变上下文窗口信息
	 */
	public ContextWindowInfo resolve(ModelSelector model) {
		ChatSettings.Compaction config = compactionConfig();
		double autoPct = config.autoCompactThresholdPct();
		double warningPct = config.warningThresholdPct();
		double hardLimitPct = config.hardLimitThresholdPct();
		int tailTurns = config.tailTurns();

		// 窗口构成取自模型定义；模型不存在或字段未配置时用固定默认值兜底，无回退分支
		ChatSettings.ModelDefinition def = (model != null)
				? chatModelRegistry.currentSettings().findModelDefinition(model).orElse(null) : null;
		long maxContextTokens = (def != null && def.inputMaxTokens() != null) ? def.inputMaxTokens()
				: DEFAULT_INPUT_MAX_TOKENS;
		// reservedOutputTokens = 主模型最大输出（maxTokens），供前端进度条预留段展示
		long reservedOutputTokens = (def != null && def.maxTokens() != null) ? def.maxTokens() : DEFAULT_MAX_TOKENS;
		// 预留段取主输出上限与摘要输出预留（reservedTokens）的较大值：
		// maxTokens 保证主请求输出空间，reservedTokens 保证压缩摘要请求输出空间，两者都必须在窗口内。
		// 默认 max(32000, 20000)=32000，effectiveWindow 与历史行为一致；
		// reservedTokens 调大到超 maxTokens 时才真正影响阈值（配置自此生效）。
		Integer configuredReserved = config.reservedTokens();
		long reserved = Math.max(reservedOutputTokens, configuredReserved != null ? configuredReserved : 0);
		long effectiveWindow = Math.max(0, maxContextTokens - reserved);

		long autoCompactThreshold = Math.round(effectiveWindow * autoPct);
		long warningThreshold = Math.round(effectiveWindow * warningPct);
		long hardLimitThreshold = Math.round(effectiveWindow * hardLimitPct);
		long preserveRecentTokens = resolvePreserveRecentTokens(config, effectiveWindow);
		return new ContextWindowInfo(maxContextTokens, reservedOutputTokens, effectiveWindow, warningThreshold,
				autoCompactThreshold, hardLimitThreshold, tailTurns, preserveRecentTokens);
	}

	/**
	 * 计算近端保留 token 预算（对齐 opencode preserveRecentBudget）。
	 * <p>
	 * {@code preserveRecentTokens} 非 null 时使用显式值；为 null 时按
	 * {@code max(MIN, min(MAX, effectiveWindow*0.25))} 自适应。
	 * </p>
	 */
	private long resolvePreserveRecentTokens(ChatSettings.Compaction config, long effectiveWindow) {
		Integer explicit = config.preserveRecentTokens();
		if (explicit != null) {
			return explicit;
		}
		long auto = Math.round(effectiveWindow * PRESERVE_RECENT_RATIO);
		return Math.max(MIN_PRESERVE_RECENT_TOKENS, Math.min(MAX_PRESERVE_RECENT_TOKENS, auto));
	}

}