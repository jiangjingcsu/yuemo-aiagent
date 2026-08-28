Report code-review findings as a typed list so the host UI can render them. Use this only when the active code-review instructions tell you to report findings with this tool; otherwise follow whatever output format those instructions specify.

When reporting a review's results, call it once with the verified findings ranked most-severe first (empty array if nothing survived verification) and do not also print the findings as text.

When re-reporting after applying fixes (only if the apply instructions ask for it), set `outcome` on each finding to what actually happened.

## 何时使用

- **代码审查结果上报**：当代码审查指令要求使用本工具时，将已验证的发现一次性上报。
- **修复后复报**：应用修复后，如果指令要求复报，设置每条发现的 `outcome` 字段。

## 参数说明

### findings（必填）

已验证的发现列表，最多 32 条，按严重程度从高到低排序。空数组表示无存活的审查问题。

每条发现包含：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| file | string | 是 | 文件路径（仓库相对路径） |
| summary | string | 是 | 一句话缺陷描述 |
| failure_scenario | string | 是 | 具体输入/状态 → 错误输出/崩溃 |
| category | string | 否 | kebab-case 分类标签（如 "correctness"、"simplification"），最长 40 字符 |
| line | integer | 否 | 1-indexed 行号 |
| outcome | string | 否 | 修复后复报时设置：fixed/skipped/no_change_needed |
| verdict | string | 否 | 验证可信度：confirmed/suspicious/refuted |

### level（可选）

审查努力级别：critical/high/medium/low。

## 使用约束

- **一次性上报**：调用一次上报所有已验证的 findings，不要分多次调用。
- **不要同时打印文本**：上报后不要再把 findings 作为文本输出。
- **排序**：findings 按严重程度从高到低排序（verdict=confirmed 优先于 suspicious、refuted）。
- **空数组**：无存活的发现时传空数组 `[]`。
- **修复后复报**：仅当指令要求时复报，设置 `outcome` 字段标注每条发现的处理结果。
