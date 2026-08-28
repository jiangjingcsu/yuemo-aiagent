执行一个隐藏工具（ExtraTool）。隐藏工具未在 tools 数组中声明，LLM 无法直接 emit 其 tool_use，必须通过本工具中转调用。

## 何时使用

- 已通过 SearchExtraTools 发现某隐藏工具，需要实际执行它。
- 需要调用一个未在 tools 数组中声明的工具（如某些 MCP 工具、非核心内置工具）。

## 何时不要使用

- 工具已在 tools 数组中声明：直接调用即可，无需中转。
- 尚未发现目标工具：先用 SearchExtraTools 发现其准确名称。

## 参数说明

- `tool_name`：要执行的目标工具名（如 `mcp__slack__send_message`）。
- `params`：要传给目标工具的参数对象（键值对，与目标工具的输入 schema 一致）。

## 关键约束

- 目标工具名必须先用 SearchExtraTools 发现确认，避免名称拼写错误。
- `params` 需符合目标工具的输入 schema；参数错误会导致目标工具执行失败。
- 目标工具不存在或参数错误时，本工具会返回错误提示，需根据错误自行修正后重试。