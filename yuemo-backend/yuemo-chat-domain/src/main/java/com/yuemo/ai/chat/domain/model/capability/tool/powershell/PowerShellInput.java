package com.yuemo.ai.chat.domain.model.capability.tool.powershell;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolInput;

/**
 * PowerShell 工具输入参数（对齐 opencode Bash schema，与 BashInput 保持一致）。
 *
 * @param command 要执行的 PowerShell 命令（必填，非空）
 * @param workdir 可选工作目录。null/空用 Session.cwd；相对路径从 Session.cwd 解析；绝对路径直接使用（ 包装类型， LLM
 * 不传字段时为 null，由执行器回退到 Session.cwd）
 * @param timeout 可选超时毫秒数，null/0 用默认 120000ms，上限 600000ms（包装类型， LLM 不传字段时为 null，由执行器 回退到 0
 * 触发默认超时逻辑， 避免 Jackson 3.x 对 primitive 字段传 null 抛 MismatchedInputException）
 */
public record PowerShellInput(String command, String workdir, Long timeout) implements ToolInput {

}
