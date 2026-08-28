# Workflow — 工作流编排

## 职责

编排多子 agent 确定性工作流。脚本在**后台运行**：调用后立即返回 `run_id` 与 `scriptPath`，引擎在后台虚拟线程执行，完成/失败时会收到通知；可用 `resumeFromRunId` 恢复先前运行（已完成的 agent() 调用从 journal 回放，不重跑）。

## 何时使用

- 用户明确要求多 agent 编排时
- 需要全面性（分解并并行覆盖）
- 需要置信度（独立视角和对抗性检查后再提交）
- 需要处理单个上下文无法容纳的规模（迁移、审计、广度扫描）

**不要**在用户未明确选择多 agent 编排时调用此工具。

## 字段说明

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `script` | string | 条件必填 | 自包含工作流脚本。必须以 `export const meta = { name, description, phases }` 开头，后跟使用 `agent()/parallel()/pipeline()/phase()` 的脚本体。maxLength 524288 |
| `scriptPath` | string | 条件必填 | 磁盘上的脚本文件路径。优先级高于 `script` 和 `name`。每次调用都会持久化脚本并返回路径，迭代时用 Write/Edit 修改该文件再以 scriptPath 重新调用 |
| `name` | string | 条件必填 | 预定义工作流名称（built-in 或 `.yuemoagent/workflows/` 目录）。解析为自包含脚本 |
| `args` | (任意类型) | 否 | 暴露给脚本的全局变量 `args`，原样传递。传数组/对象时用实际 JSON 值，**不要**传 JSON 编码字符串 |
| `resumeFromRunId` | string | 否 | 恢复先前运行（run_id）。已完成的 agent() 调用若 (prompt, opts) 未变会从 journal 回放、立即返回缓存结果；只有被编辑或新增的调用才会重新运行。格式 `^wf_[a-z0-9-]{6,}$` |
| `maxConcurrency` | integer | 否 | 并发槽数（1..16，默认 3）。**仅当需要将并发设为 3 之外的值时才设置**：非默认并发需先经 AskUserQuestion 与用户确认（推荐给出 3 / 6 / 9 档位并标注 3 为 Recommended）；用户已在本次会话明确指定并发数时可直接采用，不必再次询问。永远不要静默提高并发 |
| `description` | string | 否 | **已废弃**——在脚本的 `meta` 块中设置工作流描述 |
| `title` | string | 否 | **已废弃**——在脚本的 `meta` 块中设置工作流标题 |

**条件必填**：`script`/`scriptPath`/`name` 三者必传其一（schema 无 `required` 字段，description 约定）。

## 字段优先级

`scriptPath` > `script` > `name`

当多个字段同时提供时，按优先级取第一个非空字段作为脚本来源。

## 脚本结构

脚本必须以 `meta` 块开头（纯字面量，无计算值）：

```javascript
export const meta = {
  name: "my-workflow",
  description: "示例工作流",
  phases: ["analyze", "synthesize"]
};

// 脚本体使用以下 hook：
// agent(prompt, opts)   — 调用子 agent
// parallel(...tasks)    — 并行执行
// pipeline(...stages)   — 流水线串行
// phase(name)           — 标记当前阶段
// log(message)          — 记录日志
```

## 使用示例

### 传入完整脚本

```json
{
  "script": "export const meta = { name: 'review', description: '代码审查', phases: ['scan', 'report'] };\n// ... 脚本体",
  "args": ["src/main/java", "src/test/java"]
}
```

### 使用 scriptPath 迭代

```json
{
  "scriptPath": "~/.yuemoagent/projects/my-project/workflows/wf_a1b2c3d4.js"
}
```

### 使用预定义工作流

```json
{
  "name": "code-review",
  "args": { "severity": "high" }
}
```

### 恢复先前运行

```json
{
  "resumeFromRunId": "wf_a1b2c3d4"
}
```

> 已完成的 agent() 调用（prompt、opts 未变）会从 journal 回放、立即返回缓存结果；只有被编辑或新增的调用才会重新运行。

## 关键约束

- `script`/`scriptPath`/`name` 三者必传其一
- `scriptPath` 优先级高于 `script` 和 `name`
- `script` 最大长度 524288（512KB）
- `resumeFromRunId` 格式 `^wf_[a-z0-9-]{6,}$`
- `args` 传数组/对象时用实际 JSON 值，不要传 JSON 编码字符串
- `description` 和 `title` 已废弃，改由脚本 `meta` 块定义
- `maxConcurrency` 默认 3；非默认并发需先经 AskUserQuestion 与用户确认
- 工作流在后台运行，调用立即返回 run_id；运行期无询问交互（不要尝试在工作流执行中调用 AskUserQuestion）
