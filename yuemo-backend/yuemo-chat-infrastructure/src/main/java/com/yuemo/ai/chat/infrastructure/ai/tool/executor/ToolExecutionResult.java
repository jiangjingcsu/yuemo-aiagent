package com.yuemo.ai.chat.infrastructure.ai.tool.executor;

import java.util.List;
import java.util.stream.Collectors;

import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.model.session.message.ToolContent;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.ToolOutput;

/**
 * 工具执行结果 —— 携带「给前端的结构化数据」与「给 LLM 的可读内容块」+「执行状态码」。
 * <p>
 * <b>设计动机</b>：对齐 opencode 的 discriminated union 设计（{@code ToolResultValue.type} 区分
 * json/text/error/content）， 在 Java 中用 {@link ToolResultCode} 单字段同时表达「成功/失败」与 「失败原因」：
 * </p>
 * <ul>
 * <li>{@code resultCode == SUCCESS}：工具执行成功，{@code structured} + {@code content} 有效</li>
 * <li>{@code resultCode != SUCCESS}：工具执行失败，{@code structured} 为 null（不携带， 与 opencode 一致），
 * {@code content} 携带错误文本，{@code resultCode} 即失败原因</li>
 * </ul>
 *
 * <p>
 * <b>失败不携带 structured 的理由</b>（对齐 opencode ToolFailure 短路语义）：
 * </p>
 * <ul>
 * <li>避免「失败却带成功 payload」的结构混乱</li>
 * <li>失败时前端需要的诊断信息（URL、命令、参数等）已在 toolCall 输入参数中，错误文本足够展示</li>
 * <li>对齐 opencode 的失败短路——失败结果不进入 ToolOutputStore 截断流程</li>
 * </ul>
 *
 * <p>
 * <b>双轨设计</b>：
 * </p>
 * <ul>
 * <li>{@code structured}：数据契约（前端 SSE 渲染用），永远存到 jsonl 的事件流中。SUCCESS 时可 null（纯文本兜底），
 * FAILURE 时必为 null</li>
 * <li>{@code content}：给 LLM 的可读内容块列表，默认空数组。content 为空时（仅 SUCCESS 路径）， 由
 * {@link com.yuemo.ai.chat.infrastructure.ai.tool.adapter.DomainToolCallbackAdapter} 把
 * structured 序列化为 JSON 字符串喂给 LLM（对齐 opencode tool-output-store.ts:142-147）</li>
 * </ul>
 *
 * <p>
 * <b>避免冗余的核心</b>：工具若不需要给 LLM 看额外的文本（如 ShellOutput 的 stdout/stderr 已经在 structured 里），就让
 * content 保持空数组，LLM 直接消费 structured 的 JSON。 工具若需要给 LLM 看与 structured 不同的文本 （如 ReadOutput
 * 只有 filePath，但 LLM 需要看到文件内容），则在 content 中显式放入文本块。
 * </p>
 *
 * <p>
 * <b>大文本外置</b>：本 result 不负责截断/外置。 由
 * {@link com.yuemo.ai.chat.infrastructure.ai.tool.output.ToolOutputStore} 在 content 总长度超过
 * {@code tools.common.maxOutputLength} 时把完整内容写到独立文件，content 中只保留预览 + marker。 <b>仅 SUCCESS
 * 路径</b>会进入 ToolOutputStore.bound 截断流程，FAILURE 路径短路（与 opencode 一致）。
 * </p>
 *
 * <p>
 * <b>工具「语义成功」与「语义失败」判定原则</b>：
 * </p>
 * <ul>
 * <li>工具完成核心使命（即使业务结果为「未匹配」/「未找到」/「命令 exitCode≠0」）→ SUCCESS</li>
 * <li>工具无法完成核心使命（参数错误、IO 失败、权限拒绝、超时、被中断）→ FAILURE + 错误码</li>
 * <li>bash/powershell 命令 exitCode≠0 → SUCCESS（bash 工具本身成功执行了命令，命令的退出码非零是 LLM
 * 需要的业务结果）</li>
 * <li>grep/glob 未找到匹配 → SUCCESS（搜索完成，结果是「未匹配」）</li>
 * <li>AskUser/PlanEnter/ExitPlanMode 用户拒绝 -> SUCCESS（用户交互完成，结果是「用户拒绝」）</li>
 * <li>AskUser/PlanEnter/ExitPlanMode 超时/被中断 -> FAILURE（交互未完成）</li>
 * </ul>
 *
 * @param structured 给前端的结构化数据，SUCCESS 时可 null（纯文本兜底场景），FAILURE 时必为 null
 * @param content 给 LLM 的可读内容块列表；SUCCESS 时为业务内容（可空，空时由适配器走 structured JSON 兜底）， FAILURE
 * 时携带错误文本
 * @param resultCode 执行结果码；SUCCESS 表示成功，其他值（如 EXECUTION_FAILED / PERMISSION_DENIED）表示失败原因
 * @param alreadyReported 委托执行标记：true 表示本次执行的事件（ToolSuccess/ToolFailed）已由内层目标工具上报，
 * 适配器须跳过本层上报（避免同一 toolCallId 双报导致失败工具被成功覆盖）；false 为普通执行，适配器正常上报
 */
public record ToolExecutionResult(ToolOutput structured, List<ToolContent> content, ToolResultCode resultCode,
		boolean alreadyReported) {

	/**
	 * 紧凑构造方法：规范化 content 与 resultCode 的 null 兜底。
	 * <p>
	 * content 为 null 时归一化为空列表（避免调用方 NPE）； resultCode 为 null 时归一化为 SUCCESS（兼容直接
	 * {@code new ToolExecutionResult(s, c)} 的旧调用方式，但实际上外部应通过工厂方法构造）。
	 * </p>
	 * @param structured 给前端的结构化数据
	 * @param content 给 LLM 的内容块列表
	 * @param resultCode 执行结果码
	 */
	public ToolExecutionResult {
		if (content == null) {
			content = List.of();
		}
		if (resultCode == null) {
			resultCode = ToolResultCode.SUCCESS;
		}
	}

	/**
	 * 兼容既有三参构造（普通执行，alreadyReported=false）。
	 * @param structured 给前端的结构化数据
	 * @param content 给 LLM 的内容块列表
	 * @param resultCode 执行结果码
	 */
	public ToolExecutionResult(ToolOutput structured, List<ToolContent> content, ToolResultCode resultCode) {
		this(structured, content, resultCode, false);
	}

	// ============ 成功工厂方法 ============

	/**
	 * 仅结构化结果的便捷构造（content 默认空，LLM 走 structured JSON 兜底）。
	 * <p>
	 * 适用场景：工具的 structured 已包含 LLM 需要的全部信息（如 ShellOutput 的 stdout/stderr）， 无需额外的文本块。
	 * </p>
	 * @param structured 给前端的结构化结果
	 * @return 含 structured、content=空列表、resultCode=SUCCESS 的 ToolExecutionResult
	 */
	public static ToolExecutionResult success(ToolOutput structured) {
		return new ToolExecutionResult(structured, List.of(), ToolResultCode.SUCCESS);
	}

	/**
	 * 结构化 + 显式 content 的便捷构造。
	 * <p>
	 * 适用场景：structured 只存元信息（如 ReadOutput 只存 filePath），需要 content 携带 LLM 可读的文本（如文件内容）。
	 * </p>
	 * @param structured 给前端的结构化结果
	 * @param content 给 LLM 的可读内容块列表
	 * @return 含 structured 与 content、resultCode=SUCCESS 的 ToolExecutionResult
	 */
	public static ToolExecutionResult success(ToolOutput structured, List<ToolContent> content) {
		return new ToolExecutionResult(structured, content, ToolResultCode.SUCCESS);
	}

	/**
	 * 仅文本结果的成功构造（无结构化数据）。
	 * <p>
	 * 适用场景：纯文本工具（如 AskUser 用户回答、PlanEnter/ExitPlanMode 切换提示文本、Skill 文本输出）， 或 grep/glob
	 * 「未找到匹配」的成功无结果路径。
	 * </p>
	 * @param text 给 LLM 的执行结果文本
	 * @return 含 content=[ToolTextContent(text)]、structured=null、resultCode=SUCCESS 的
	 * ToolExecutionResult
	 */
	public static ToolExecutionResult successText(String text) {
		return new ToolExecutionResult(null, List.of(new ToolTextContent(text)), ToolResultCode.SUCCESS);
	}

	/**
	 * 委托执行结果的文本成功构造（事件已由内层目标工具上报，外层适配器跳过上报）。
	 * <p>
	 * 供 {@code ExecuteExtraToolToolExecutor} 使用：目标工具自身已经 callbacks 上报
	 * ToolSuccess/ToolFailed，外层 ExecuteExtraTool 若再上报一次，同一 toolCallId 出现双报， 失败场景下后到的
	 * ToolSuccess 会把投影器已标记的 error 覆盖为 completed。
	 * </p>
	 * @param text 给 LLM 的执行结果文本（目标工具 bound 后的返回文本）
	 * @return 含 content=[ToolTextContent(text)]、structured=null、resultCode=SUCCESS、
	 * alreadyReported=true 的 ToolExecutionResult
	 */
	public static ToolExecutionResult successReported(String text) {
		return new ToolExecutionResult(null, List.of(new ToolTextContent(text)), ToolResultCode.SUCCESS, true);
	}

	// ============ 失败工厂方法 ============

	/**
	 * 失败结果构造（不携带 structured，与 opencode 失败短路语义一致）。
	 * <p>
	 * 适用场景：工具无法完成核心使命——参数错误、IO 失败、权限拒绝、超时、被中断等。 message 直接作为给 LLM 的诊断信息（不通过
	 * {@link ToolResultCode#format} 拼接前缀）， code 字段已独立标识错误类型，前端按 code 做差异化提示。
	 * </p>
	 * <p>
	 * <b>失败不携带 structured 的理由</b>：避免「失败却带成功 payload」的结构混乱； 失败时前端需要的诊断信息（URL、命令、参数等）已在
	 * toolCall 输入参数中，错误文本足够展示。 与 opencode ToolFailure 短路语义一致。
	 * </p>
	 * @param code 错误码（非 null，非 SUCCESS；常用 {@link ToolResultCode#EXECUTION_FAILED} 或
	 * {@link ToolResultCode#PERMISSION_DENIED}）
	 * @param message 给 LLM 的原始诊断信息（直接作为 ErrorInfo.message 与 LLM 返回文本，不拼接前缀）
	 * @return 含 content=[ToolTextContent(message)]、structured=null、resultCode=code 的
	 * ToolExecutionResult
	 */
	public static ToolExecutionResult failure(ToolResultCode code, String message) {
		return new ToolExecutionResult(null, List.of(new ToolTextContent(message)), code);
	}

	// ============ 判别方法 ============

	/**
	 * 判断工具是否执行成功。
	 * <p>
	 * 适配器按本方法分流：SUCCESS 路径走 onToolSuccess，FAILURE 路径走 onToolFailed。
	 * </p>
	 * @return true 表示工具执行成功；false 表示失败（resultCode != SUCCESS）
	 */
	public boolean isSuccess() {
		return resultCode == ToolResultCode.SUCCESS;
	}

	// ============ 便捷访问器 ============

	/**
	 * 拼接 content 中所有 {@link ToolTextContent} 的文本。
	 * <p>
	 * 用于测试断言与日志输出场景：从双轨结果里取出给 LLM 的可读文本。 {@link ToolFileContent} 不参与拼接 （文件块无可读文本）。
	 * </p>
	 * <p>
	 * ponytail: 便捷访问器，避免每个调用方都写 {@code stream + filter + map}。 content 为空或全为文件块时返回空串。
	 * </p>
	 * @return content 中所有文本块的拼接结果（无分隔符），content 为空时返回空串
	 */
	public String text() {
		return content.stream()
			.filter(ToolTextContent.class::isInstance)
			.map(ToolTextContent.class::cast)
			.map(ToolTextContent::text)
			.collect(Collectors.joining());
	}

}
