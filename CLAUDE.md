# 项目编码规范

## 项目硬规定

* **绿地项目，无历史包袱** — 修改代码时无需兼容老旧数据、老旧代码。始终以最优状态设计和实现，不为了迎合原有代码结构而产生胶水代码或补丁代码。不保留死代码、过时逻辑。一切以当前最优解为准。

* **全中文注释和提示词** — 所有代码注释、文档注释、AI 提示词（Prompt）、注释性说明必须使用中文。这是 AI Agent 学习项目，中文有助于理解和复盘。

* **Spring Ai 源码位置 ** - “D:\gitworkspace\spring-ai”,这是我的spring ai 源码位置，我所说的spring ai你都参考这个源码来分析。
* **opencode 源码位置 ** - “D:\gitworkspace\opencode”,这是我的opencode 源码位置，我所说的opencode你都参考这个源码来分析。
* **Spring Ai Alibaba 源码位置 ** - “D:\gitworkspace\spring-ai-alibaba”,这是我的spring ai alibaba 源码位置，我所说的spring
  ai alibaba你都参考这个源码来分析。
* **Spring Ai Alibaba2.0 源码位置 ** - “D:\gitwsp\springaialibaba2.0\spring-ai-alibaba”,这是我的spring ai alibaba 2.0 源码位置，我所说的spring
  ai alibaba 2.0你都参考这个源码来分析。
* **Claude Code 源码位置 ** - “D:\gitworkspace\claude-code”,这是我的claude code源码位置(非官方的fork版本)，我所说的claude code你都参考这个源码来分析。
* **agentscope 源码位置 ** - “D:\gitwsp\agentscope\agentscope-java”,这是我的agentscope源码位置，我所说的agentscope你都参考这个源码来分析。
* **deepseek-harness 源码位置 ** - “D:\gitwsp\deepseek\deepseek-harness”,这是我的deepseek-harness源码位置，我所说的deepseek-harness你都参考这个源码来分析。
* **hermes-agent 源码位置 ** - “D:\gitwsp\hermes\hermes-agent-main”,这是我的hermes-agent源码位置，我所说的hermes-agent你都参考这个源码来分析。
* **crawl4ai 源码位置 ** - “D:\gitwsp\crawl4ai\crawl4ai”,这是我的crawl4ai源码位置，我所说的crawl4ai你都参考这个源码来分析。
* **codex 源码位置 ** - “D:\gitwsp\codex\codex”,这是我的codex源码位置，我所说的codex你都参考这个源码来分析。
* **yuemo-aiagent7.0 源码位置 ** - “D:\anti_workspace\yuemo-aiagent7.0”,这是我的yuemo-aiagent7.0源码位置，我所说的yuemo-aiagent7.0你都参考这个源码来分析。

## 代码风格
1. **JAVA值对象优先使用 record** — 不可变值对象（核心域模型、DTO、VO、配置属性等）统一使用 Java 21 `record`
   ，零依赖、序列化友好、模式匹配友好。仅当确实需要可变性或 Builder 模式时（如 JPA 实体、复杂构建场景）才使用 Lombok `@Data`/
   `@Builder` 等注解。日志统一使用 Lombok `@Slf4j`。
2. **JAVA代码依赖版本统一管理** — 所有第三方依赖的版本号必须在顶级父项目的 `pom.xml` 中通过 `<dependencyManagement>`
   统一声明，子模块引入依赖时不指定版本号。
3. **禁止硬编码** — 所有配置项、魔法值、常量必须提取到配置文件或常量类中，不得直接在业务代码中写死。
4. **禁止使用全限定类名** — 引用类时必须使用 `import` 语句导入，不得在代码中直接使用全限定类名（如 `java.util.ArrayList`
   ），应保持代码简洁可读。
5. 项目使用 Jackson 的时候，要注意spring ai2.0使用 Jackson的规范，需要统一Jackson的使用。
6. 代码应该符合DDD 六边形的要求。

## 执行用户命令前检查
先检查我提出的问题有没有错误前提、逻辑跳跃和信息缺失；
不要迎合我，要独立判断；
区分事实、推测和主观观点；
涉及数字、人物和结论时尽量核实来源；
不同意就直接指出，并给出依据、风险和替代解释；
还要主动提醒我忽略的变量、成本和偏差。