发现当前环境中可用的隐藏工具（deferred tools）。隐藏工具未在 tools 数组中声明，LLM 无法直接调用，必须先通过本工具发现其名称，再使用 ExecuteExtraTool 执行。

## 何时使用

- 需要调用一个未在 tools 数组中声明的工具（如某些 MCP 工具、非核心内置工具）。
- 不确定某工具是否可用，或不确定其确切名称。

## 何时不要使用

- 工具已在 tools 数组中声明：直接调用即可，无需本工具。
- 不需要调用工具：不要无意义地调用本工具。

## 参数说明

- `query`：查询串，支持以下格式：
  - `select:<name1>,<name2>,...`：精确选择并返回工具的**完整参数 Schema**（描述 + 输入参数结构）。前缀 `select:` 大小写不敏感，工具名需与 `<available-deferred-tools>` 精确一致，可多个逗号分隔。
  - 裸工具名（fast-path）：直接传确切工具名（如 `mcp__slack__send_message`），命中则等同 `select:` 单名返回。
  - 关键词搜索：模糊匹配工具名与描述，返回最匹配的若干候选（仅名字 + 简短描述）。可搭配操作符提升精度：
    - `+term`：必须命中（AND 过滤），如 `+slack send` 表示名字/描述必须含 slack。
    - `-term`：排除（NOT 过滤），如 `+slack -receive` 表示含 slack 但排除含 receive 的工具。
    - 无前缀词：正常参与匹配排序。

## 关键约束

- 关键词搜索只返回工具名与简短描述（用于比较候选）；确定目标工具后，用 `select:<name>` 获取其**完整参数 Schema** 再构造 `params`。
- 发现工具后，必须用 ExecuteExtraTool 执行，传入 `{"tool_name": "<name>", "params": {...}}`。
- 工具名需与 `<available-deferred-tools>` 提示词中的名称保持一致。
- **不要凭工具名猜测参数**：构造 params 前先经 `select:` 拿到准确参数结构，避免参数名猜错导致执行失败。