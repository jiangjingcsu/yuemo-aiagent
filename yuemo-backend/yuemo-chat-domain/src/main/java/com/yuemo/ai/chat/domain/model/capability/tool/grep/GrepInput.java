package com.yuemo.ai.chat.domain.model.capability.tool.grep;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolInput;

/**
 * Grep 工具输入参数（对齐 Claude Code Grep 协议，15 个字段全量实现）。
 *
 * @param pattern 正则表达式（required）
 * @param path 搜索根目录（默认 cwd）
 * @param glob 文件名 glob 过滤（如 "*.java"）；仅匹配文件名，不匹配路径（与 rg --glob 不同）
 * @param type 文件类型过滤（如 "java"、"py"，对齐 rg --type）
 * @param output_mode 输出模式：content/files_with_matches（默认）/count
 * @param afterContext -A：匹配后显示的行数（仅 content 模式）
 * @param beforeContext -B：匹配前显示的行数（仅 content 模式）
 * @param contextAlias -C：上下文行数的别名（同时设前后）
 * @param caseInsensitive -i：大小写不敏感
 * @param showLineNumbers -n：显示行号（默认 true，仅 content 模式）
 * @param onlyMatching -o：仅输出匹配部分（默认 false，仅 content 模式）
 * @param context 上下文行数（与 -C 等效，同时设前后）
 * @param head_limit 最大返回结果数（默认 250，0=不限；全局配额，达到后停止搜索剩余文件）
 * @param multiline 多行模式（. 匹配换行，模式可跨行；采用 100 行滑动窗口匹配）
 * @param offset 跳过前 N 条结果（默认 0）
 */
public record GrepInput(String pattern, String path, String glob, String type, String output_mode,
		@JsonProperty("-A") Integer afterContext, @JsonProperty("-B") Integer beforeContext,
		@JsonProperty("-C") Integer contextAlias, @JsonProperty("-i") Boolean caseInsensitive,
		@JsonProperty("-n") Boolean showLineNumbers, @JsonProperty("-o") Boolean onlyMatching, Integer context,
		Integer head_limit, Boolean multiline, Integer offset) implements ToolInput {

}
