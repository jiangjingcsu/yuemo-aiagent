# 月魔编码助手（Yuemo Chat）

> **GitHub 开源地址**：[github.com/jiangjingcsu/yuemo-aiagent](https://github.com/jiangjingcsu/yuemo-aiagent) · 欢迎 star / issue / 贡献
>
> 基于 Spring AI 自研的 **AI 编码 Agent（AI Coding Agent）** 桌面应用，对标 Claude Code 的对话式编码体验。
> 前端为 Electron 桌面客户端，后端为 Spring Boot + Spring AI 响应式服务，前后端分离、事件驱动、DDD 六边形架构。
> 以 [spring-ai](https://github.com/spring-projects/spring-ai) 为底座，参照 [opencode](https://github.com/sst/opencode)、[claude-code](https://github.com/anthropics/claude-code) 等主流实现设计对话模型、事件协议与工具编排。

---

## 一、定位与设计理念

Yuemo Chat 不是把 LLM 包一层 Web 壳，而是复刻了主流 Coding Agent 的完整工程骨架，并叠加了语音、飞书通道等差异化能力：

| 维度 | 设计取向 |
|---|---|
| **形态** | 桌面应用（Electron）+ 本地后端（WebFlux），非纯 CLI |
| **对话模型** | 事件溯源（Session 聚合根产事件 → 落盘 → 双投影），对齐 opencode / Claude Code |
| **领域建模** | DDD 六边形，domain 零框架依赖，基础设施全部通过端口解耦 |
| **扩展性** | Agent / Skill / MCP / 工具四类可插拔能力，支持外部工具配置兼容注入 |
| **差异化** | 语音输入输出闭环、飞书企业通道、国内搜索聚合、多向量引擎记忆 |

---

## 二、功能模块全景

后端按六边形分层拆分为 6 个 Maven 模块，业务能力可归纳为 9 大功能模块。

### 1. 对话与会话编排（Core Chat）

- **多会话 / 多工作区**：会话 CRUD、切换、归档 / 删除、按 turn 游标分页，前端按 turn 投影重建视图
- **SSE 流式协议**：36 种领域事件（`session.next.<ns>.<action>`），live/durable 二分——live 仅推送、durable 落盘可重放；文本 / 推理 / 音频 / 工具调用四态流式聚合
- **Turn/Step 状态机**：一次用户请求 = 一个 turn，一次 LLM 调用 = 一个 step；支持中断、steer（中途换向）、undo（回滚到任意 turn 并倒带文件快照）、重试、会话标题自动生成
- **事件持久化**：JSONL 事件流落盘（主会话 + subagents/ 子目录），重启后回放重建上下文
- **Token 用量账本**：按 turn 记录真实 usage，支持按模型切换与窗口规则动态计算

### 2. 多 Agent 编排

- **内置 Agent**：`coder` / `explore` / `general` / `code-reviewer` / `translator` / `verifier` / `compaction` 等，以 `agent.md`（YAML frontmatter + 系统提示词）定义
- **隐藏 Agent**：`memory-extractor` / `memory-reflector` / `memory-distiller` / `memory-supersede-judge` / `title-generator`，后台自动触发、不出现在 UI
- **Subagent 嵌套执行**：fork 独立子会话运行（深度限制 1），子代理权限内联审批、级联中断与回滚
- **Agent 权限规则**：Agent 自带 `PermissionRule` 列表，与全局 / 项目级规则合并评估，findLast + DENY 语义（整工具 deny 静态移除、内容级 deny 运行时拦截）

### 3. 工具系统（24 种）

| 分类 | 工具 |
|---|---|
| 文件 | `Read`（含 PDF 分页）/ `Write` / `Edit` / `Glob` / `Grep` |
| 命令 | `Bash` / `PowerShell`（可经 Docker 沙箱隔离执行） |
| 网络 | `WebSearch`（多源聚合）/ `WebFetch`（HTML→Markdown + 内容过滤） |
| 编排 | `Agent` / `Skill` / `Workflow`（GraalJS 脚本引擎）/ `TodoWrite` / `TodoRead` |
| 交互 | `AskUserQuestion`（阻塞式结构化提问） |
| 计划 | `PlanEnter` / `ExitPlanMode`（先规划后执行） |
| 记忆 | `RecallMemory`（唯一 LLM 记忆工具） |
| 隐藏中转 | `SearchTools` / `SearchExtraTools` / `ExecuteExtraTool` / `ReportFindings` / `ScheduleWakeup` |

- **工具管理模式**：`all`（全量）/ `hidden`（隐藏两步中转工具）/ `search`（搜索动态装载），会话创建时继承
- **决策-执行分离**：domain 层 `ToolPolicy` 做纯领域校验产出 `Decision`，infra 层 executor 执行；新增工具只改 `ToolType` 一处
- **权限安全体系**：允许本次 / 允许并记住 / 拒绝 / 拒绝并记住，规则化判定（`~/.yuemoagent/permissions.json` 全局 + 项目级叠加），支持规则化审批
- **大输出外置**：超预算工具结果落盘，上下文中仅保留 preview 与标记，控制 token 成本

### 4. 上下文工程（分层压缩 Compaction）

- **Layer 0 — 预算裁剪**：单 turn 超预算工具结果落盘，保留 preview（durable 事件可恢复）
- **Layer 1 — Microcompact**：缓存冷时清理过期工具输出，白名单保护，零 LLM 调用
- **Layer 2 — LLM 摘要压缩**：三档阈值 warning 0.70 / auto 0.85 / hard 0.95，按模型窗口动态计算，保留近端消息
- **Layer 3 — 硬上限兜底**：超 0.95 全量摘要
- **真实 usage 锚点**：用 LLM input 用量做增量估算锚点，替代纯字符估算
- **KV 缓存友好**：tools 数组与 system 段确定性排序、前缀稳定，命中缓存
- **会话保留**：不活跃会话两阶段自动归档（30 天）/ 物理删除（180 天），支持手动压缩

### 5. 记忆系统

- **后台三协调器**：提取（对话蒸馏为记忆）/ 反思（用户纠正 + 工具失败 → 行为规则）/ 巩固（蒸馏合并）自动沉淀长期记忆
- **双存储范式**：`document`（markdown 文件，免嵌入模型）/ `vector`（向量化）
- **三向量引擎**：`file`（本地 JSON，默认）/ `chroma` / `milvus`，切换前探活验证，切换 embedding 模型自动全量重向量化
- **矛盾取代机制**：高相似自动标记 + `memory-supersede-judge` LLM 判定，取代 / 合并保留审计链（supersededBy 指针，永不物理清理）
- **三级作用域**：GLOBAL / PROJECT / SESSION，删除会话级联清理会话私有记忆
- **召回注入**：一级 value top-N 索引（重要性 × 时新衰减）+ 二级 query 向量补充，`<memory-context>` 围栏块隔离，KV 缓存友好
- **生命周期调度**：每小时 fixedDelay 检查 + 每日补偿，保留评分、归档、清理、蒸馏

### 6. MCP（模型上下文协议）

- **MCP Client**：消费外部服务，支持 `stdio` / `SSE` / `Streamable HTTP` 三种 transport（自动降级），含 OAuth + PKCE 授权流程、指数退避重连、`mcp__server__tool` 工具命名
- **MCP Server（反向暴露）**：把内置工具暴露为 MCP Server（StreamableHTTP，`/api/mcp/server`），供外部 MCP 客户端调用
- **MCP Skill**：可加载 MCP 提供的 skill 能力

### 7. 通道与集成

- **飞书通道**：官方 SDK 长连接事件订阅 + CardKit 卡片流式回复（打字机效果），私聊 / 群聊、项目绑定、白名单安全边界、「验证即开启」原子化凭证校验
- **Web 搜索聚合**：博查 / AnySearch / SearXNG + MEGA 多引擎聚合（百度 / 必应 / 搜狗 / 360，配置驱动、验证码识别与反爬延迟）
- **WebFetch 内容工程**：Jsoup HTML→Markdown、pruning / BM25 内容过滤瘦身、SSRF 防护
- **Docker 沙箱**：docker-java 在 Linux 容器内隔离执行命令（镜像见 `docker-sandbox/`），不可用自动回退本地执行
- **对象存储**：MinIO（S3 兼容）与阿里云 OSS，图片 / 音频上传直链

### 8. 语音能力

- **语音输入（ASR）**：DashScope / 火山引擎 WebSocket 流式识别（Paraformer / Fun-ASR / Gummy 等），VAD 断句检测，音频流经 WebSocket 双向上传
- **语音合成（TTS）**：百度 / DashScope / Edge / 火山 / 系统（SAPI5），切句缓冲流式播放，触发策略可配置（句边界 / 长度阈值 / 全文 / 组合）
- **语音对话闭环**：全局快捷键唤起，语音输入 + TTS 播报，支持中英文与情绪化语音

### 9. 配置、兼容与热重载

- **settings.json 热重载**：`~/.yuemoagent/settings.json` 覆盖 yml 默认值，段级 PATCH 立即生效并广播段级副作用事件（模型 / MCP / 记忆 / TTS / ASR / Embedding / 对象存储等）
- **14 个配置段 REST API**：chat / model / tts / asr / embedding / memory / mcp / tools / agents / appearance / workspaces / web / storage / lark，均含字段元数据供设置页渲染
- **外部配置兼容**：可注入 `.trae/`（rules / agents / skills）、`.claude/`（rules / agents / skills）、`CLAUDE.md`、`AGENTS.md`、`Yuemo.md`（全局 / 项目级），三个开关独立控制
- **内容动态感知**：skill / agent / rules / mcp 磁盘文件变化的请求驱动惰性检测与自动重载（可开关）

---

## 三、与主流 AI Agent 工具对比

Yuemo Chat 在设计上对照了 2026 年主流的四类 Coding Agent 工具：终端 CLI（Claude Code、OpenAI Codex）、AI IDE（Cursor）、开源框架（opencode）。

### 3.1 形态定位

| 工具 | 形态 | 厂商 / 性质 | 技术栈 | 多平台接入 |
|---|---|---|---|---|
| **Yuemo Chat** | 桌面应用 + 本地后端 | 自研 / 开源取向 | Java 21 + Spring Boot + Spring AI | 桌面 UI、飞书 |
| Claude Code | 终端 CLI | Anthropic / 闭源 | Shell + Python + TS | Terminal / IDE / Web / GitHub / Slack |
| OpenAI Codex | 终端 CLI | OpenAI / 开源 | Rust | Terminal / Web / IDE |
| Cursor | AI 原生 IDE | Anysphere / 闭源 | TS（VS Code fork） | IDE |
| opencode | CLI / 桌面 / IDE 插件 | 社区 / 开源 MIT | TypeScript | Terminal / 桌面 / IDE |

### 3.2 核心能力相似度

| 能力维度 | **Yuemo Chat** | Claude Code | opencode | OpenAI Codex | Cursor |
|---|---|---|---|---|---|
| 对话式编码 / 多会话 | ✅ 会话 + 工作区 + turn 回滚 | ✅ | ✅ | ✅ | ✅ |
| 子 Agent 编排 | ✅ Subagent 嵌套（深度 1）+ 内置隐藏 Agent | ✅ Agent Teams | ✅ Subagent | ✅ 云上并行 | ✅ Agent 模式 |
| 文件 / 命令 / 网络工具 | ✅ 24 种全量工具 | ✅ 内置 + 插件 | ✅ 内置 | ✅ | ✅ |
| 计划模式（先规划后执行） | ✅ PlanEnter / ExitPlanMode | ✅ | ✅ | ✅ | ✅ |
| 权限审批体系 | ✅ 允许/拒绝/记住 + 规则化判定 | ✅ permission 规则 | ✅ permission | ✅ | ✅ |
| MCP 支持 | ✅ Client（3 种 transport）+ Server 反向暴露 | ✅ Client（生态最强） | ✅ Client | ✅ | ✅ |
| Skill 技能包 | ✅ 内置 skill-finder + 外部兼容 | ✅ Skills | ✅ Skills | — | ✅ Skills |
| 上下文压缩 | ✅ 四层分层压缩 + 真实 usage 锚点 | ✅ auto-compact | ✅ compact | ✅ | ✅ |
| 长期记忆系统 | ✅ 三协调器 + 3 向量引擎 + supersede | 文件即记忆（CLAUDE.md） | 无（会话私有） | ✅ | ✅ |
| 模型接入 | ✅ OpenAI 兼容 / Ollama 多 provider | Claude 为主 | 多 provider | OpenAI 为主 | 多 provider |
| 语音输入 / 合成 | ✅ ASR + TTS 闭环（差异化） | — | — | — | — |
| 企业 IM 通道 | ✅ 飞书卡片流式（差异化） | Slack 通道 | — | — | — |
| Web 搜索 | ✅ 多源聚合（国内友好） | ✅ | ✅ | ✅ | — |
| Docker 沙箱隔离 | ✅ 可选容器执行 | — | ✅ | ✅ 云端沙箱 | — |
| 外部配置兼容 | ✅ `.trae/` `.claude/` `AGENTS.md` | CLAUDE.md | AGENTS.md | — | `.cursorrules` |

> 说明：对比基于各工具公开资料与源码，反映 2026 年主流能力格局；「—」表示对应工具无此能力或非核心能力。

### 3.3 相似功能分析

Yuemo Chat 在以下主流工具核心机制上做了**同构实现**（而非简单模仿）：

1. **事件驱动的对话协议** —— 对齐 Claude Code / opencode 的 `session.*` 事件命名与 turn/step 语义，前端按事件流重建视图，后端事件溯源落盘可回放。
2. **四层上下文压缩** —— 对齐 Claude Code 的 auto-compact 与 opencode 的 TOOL_OUTPUT_MAX_CHARS 思想，并叠加了 Layer 0 预算裁剪与真实 usage 锚点等自有工程化。
3. **Agent 权限规则（findLast + DENY）** —— 对齐 opencode 的 `whollyDisabled` 与 Claude Code 的 `toolMatchesRule`，支持整工具静态移除与内容级运行时拦截。
4. **Workflow 脚本引擎** —— 对齐 Claude Code Workflow 协议（`export const meta` + 6 个 hook），用 GraalJS 在 JVM 内执行 JS 脚本。
5. **记忆系统** —— 融合了 ChatGPT 的全量档案、Mem0 的提取式管线、hermes 的 query 检索注入三派之长：三协调器管写入、top-N 索引 + 向量补充管注入、单工具 `RecallMemory` 管深查。
6. **MCP 双角色** —— 既是 MCP Client（消费外部工具），也反向暴露为 MCP Server（供外部调用），覆盖两种主流集成方向。

### 3.4 差异化优势

- **语音闭环**：主流 CLI Agent 均无语音输入，Yuemo Chat 提供流式 ASR + TTS + 快捷键唤起的完整语音对话体验
- **飞书企业通道**：可在飞书内通过卡片流式回复直接对话，适配国内企业协作场景
- **国内生态友好**：搜索聚合覆盖百度/必应/搜狗/360 + 博查/AnySearch/SearXNG，模型接入兼容 Ollama 本地模型，无需境外网络
- **Java 技术栈**：基于 Spring AI 2.0 响应式栈（虚拟线程 + WebFlux），对 Java 团队二次开发友好

---

## 四、技术栈

| 端 | 技术 |
|---|---|
| 后端 | Java 21（虚拟线程）、Spring Boot 4.1.0、Spring AI 2.0.0、WebFlux（Reactive）、Reactor、Jackson 3.x（tools.jackson）、Lombok、spring-javaformat + Spotless |
| 后端关键依赖 | docker-java（沙箱）、MinIO SDK / 阿里云 OSS（对象存储）、飞书 oapi-sdk、PDFBox（PDF 读取）、Jsoup（HTML 解析）、OkHttp、Guava、java-diff-utils、GraalJS（Workflow 脚本）、Spring Retry |
| 前端 | Electron 31、electron-vite、Vue 3 + TypeScript、Pinia、Vue Router、Naive UI、pnpm 11 |
| 前端关键依赖 | markdown-it、Shiki、Mermaid、KaTeX、DOMPurify、@ricky0123/vad-web（语音活动检测） |
| 中间件（均可选） | Docker（沙箱）、MinIO / 阿里云 OSS（对象存储）、Chroma / Milvus（向量库）、飞书开放平台（通道）、DashScope / 火山引擎（ASR/TTS）、SearXNG（自建搜索） |

## 五、系统架构

后端采用**领域驱动设计（DDD）**分层，依赖方向严格单向：`interface → application → domain ← infrastructure`（infrastructure 实现 domain 端口）。

```mermaid
graph LR
    subgraph 前端[yuemo-frontend · Electron 桌面客户端]
        UI[Vue 3 渲染层] --> IPC[IPC 主进程]
    end
    IPC -->|REST + SSE| REST[接口层 interface<br/>REST 控制器 / SSE 流式响应]
    REST --> APP[应用层 application<br/>用例编排 / 协调器]
    APP --> DOM[领域层 domain<br/>Session / Turn / Step<br/>ChatContext / CompactionEngine<br/>端口接口 · 领域事件]
    INF[基础设施层 infrastructure<br/>AI 网关 · jsonl 事件持久化 · 记忆系统<br/>MCP · 沙箱 · MinIO · 飞书 · 搜索] -->|实现端口| DOM
    DOM -->|依赖端口| INF
    INF -->|OpenAI 兼容 / Ollama| LLM[大模型]
    INF -->|docker-java| SANDBOX[Docker 沙箱]
    INF -->|MCP| MCP[MCP Server / Client]
```

| 模块 | 职责 |
|---|---|
| `yuemo-chat-domain` | 领域层：聚合根、实体、值对象、领域事件、端口接口、压缩引擎。零框架依赖，仅依赖 SLF4J |
| `yuemo-chat-application` | 应用层：应用服务、用例编排、记忆三协调器、生命周期调度。仅依赖 domain 层端口 |
| `yuemo-chat-infrastructure` | 基础设施层：AI 网关适配器（OpenAI 兼容 / Ollama）、jsonl 事件持久化、记忆系统（document / vector）、MCP 客户端管理、Docker 沙箱、MinIO / OSS、飞书、Web 搜索、ASR/TTS 等端口实现 |
| `yuemo-chat-interface` | 接口层：REST 控制器（34 个 + WebSocket ASR 流）、SSE 流式响应、DTO、全局异常处理。仅依赖 application |
| `yuemo-chat-starter` | 启动模块：Spring Boot 启动入口、`application.yml`、内置 agents / prompts / tools / skills 资源 |
| `yuemo-chat-laboratory` | 实验室模块：实验性代码，不参与后端运行时执行 |

## 六、目录结构

```
yuemo-aiagent6.0/
├── yuemo-backend/            # 后端（Spring Boot + Spring AI，DDD 多模块）
│   ├── pom.xml               # 父工程：统一依赖版本管理
│   ├── yuemo-chat-domain/
│   ├── yuemo-chat-application/
│   ├── yuemo-chat-infrastructure/
│   ├── yuemo-chat-interface/
│   ├── yuemo-chat-starter/   # 启动入口 ChatApplication + agents/prompts/tools/skills 资源
│   └── yuemo-chat-laboratory/
├── yuemo-frontend/           # 前端（Electron + Vue 3 桌面客户端）
├── docker-sandbox/           # 沙箱基础镜像 Dockerfile（Ubuntu 22.04 + Playwright）
├── docs/                     # 设计文档（plans / specs / reports / reviews / agent-research）
└── CLAUDE.md                 # 项目编码规范
```

## 七、快速开始

### 环境要求

- JDK 21
- Maven 3.9+
- Node.js 20+ 与 pnpm 11（前端，建议通过 corepack 激活）
- Docker（沙箱功能可选）

### 启动后端

```bash
cd yuemo-backend

# 构建（含 spring-javaformat 格式校验 + Spotless import 检查）
mvn clean package

# 启动（默认端口 8080）
mvn -pl yuemo-chat-starter -am spring-boot:run
# 或
java -jar yuemo-chat-starter/target/yuemo-chat-starter-0.1.0-SNAPSHOT.jar
```

后端启动后监听 `http://127.0.0.1:8080`，SSE 端点：`POST /api/sessions/{id}/messages`。

### 启动前端

详见 [yuemo-frontend/README.md](yuemo-frontend/README.md)（含 electron 镜像、pnpm 缓存等国内网络问题的完整排查文档）。

```powershell
cd yuemo-frontend
.\scripts\setup-env.ps1   # 一次性设置用户级镜像/缓存环境变量（幂等）
# 重新打开 PowerShell 后：
pnpm install
pnpm dev
```

## 八、开发与测试

```bash
# 后端全量测试（注意：需 -am 或先 install domain 模块，避免陈旧编译产物）
cd yuemo-backend
mvn clean test

# 前端类型检查 + 单元测试
cd yuemo-frontend
pnpm typecheck
pnpm test

# 前端打包 Windows 安装包
pnpm build:win
```

## 九、配置说明

- **业务配置**：`yuemo-backend/yuemo-chat-starter/src/main/resources/application.yml` 提供默认值，运行时由 `~/.yuemoagent/settings.json` 覆盖（修改立即生效，无需重启）。主要配置段：
  - `yuemo.chat`：对话核心（压缩阈值 / turn 限制 / SSE 心跳 / 工具管理模式 / 外部兼容开关 / 内容感知）
  - `yuemo.memory`：记忆系统（存储范式 document|vector、向量引擎 file|chroma|milvus、嵌入模型、生命周期阈值、supersede 扫描）
  - `yuemo.mcp`：MCP 客户端参数与 Server 反向暴露开关
  - `yuemo.tools`：各工具限额（Bash 超时 / Read 行数 / Web 搜索源与反爬等）
  - `lark`：飞书通道（凭证 / 白名单 / 卡片节流 / 私聊目录，默认关闭）
- **模型配置**：通过设置页或 `~/.yuemoagent/settings.json` 配置 Provider × Model（OpenAI 兼容 / Ollama），不强制要求 `spring.ai.openai.api-key` 环境变量，缺失时仅在调用时抛业务异常
- **数据目录**：`~/.yuemoagent/`（settings.json 配置、memory 记忆库、logs 运行日志、rules 规则文件）
- **Agent / 提示词 / 工具描述**：位于 `yuemo-chat-starter/src/main/resources/agents|prompts|tools/`，外部项目配置可通过兼容开关注入（见 `yuemo.compatibility`）

## 十、文档

- 设计文档：`docs/` 下按日期组织的 `plans`（设计稿）、`specs`（规格）、`reports`（报告）、`reviews`（评审）、`agent-research`（AI Agent 对比研究）
- 前端独立文档：[yuemo-frontend/README.md](yuemo-frontend/README.md)
- 项目编码规范：[CLAUDE.md](CLAUDE.md)

## 十一、参考源码

本项目以开源实现为参照进行学习与重构：

- [spring-ai](https://github.com/spring-projects/spring-ai)：Spring AI 框架源码
- [opencode](https://github.com/sst/opencode)：编码 Agent 参考实现
- [claude-code](https://github.com/anthropics/claude-code)：Claude Code 交互与事件模型参考
- spring-ai-alibaba、agentscope、deepseek-harness、hermes-agent、crawl4ai：多 Agent / 工具编排 / 爬取参考
