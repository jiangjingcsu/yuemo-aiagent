# DeepSeek V4-Flash「记忆放 message 末尾」缓存命中实测

> 用真实 API 数据验证一个设计假设：把 per-turn 不变的固定记忆消息放到 message 流末尾，到底每轮是「只重算新增 user」还是「记忆也被反复重算」？本文记录测试方法、原始数据与结论。测试脚本见同目录 `DeepSeekCacheProbe.java`。

## 一、测试目的

我想在 ChatContext 中把记忆内容放到 message 后面（末尾）。担心的是：这条记忆每 turn 不变，但位置随对话历史不断后移——它是否每轮都被重新计算（缓存未命中）？还是 KV 缓存足够聪明，只算新增的 usermessage？

判据：DeepSeek 响应 `usage` 里的 `prompt_cache_hit_tokens` / `prompt_cache_miss_tokens`。前缀逐 token 一致的部分计 hit，变化/新增部分计 miss。

## 二、测试设计

`system` / `tools` / 记忆消息全部固定，仅每轮新增一条不同的 usermessage：

```
第 1 轮：[S, M]              固定基线
第 2 轮：[S, U1, M]          新增 usermessage1
第 3 轮：[S, U1, U2, M]      新增 usermessage2
第 4 轮：[S, U1, U2, U3, M]  新增 usermessage3
第 5 轮：[S, U1..U4, M]      新增 usermessage4
```

- 模型：`deepseek-v4-flash`，官方端点 `https://api.deepseek.com/chat/completions`
- 非流式请求，`max_tokens=64`（只关心 usage，回复长短无影响）
- `system` ≈ 625 token，`tools` 固定两条函数定义，记忆消息 ≈ 173 token，各 usermessage ≈ 10~15 token

## 三、原始数据（完整 token，不做百分比换算）

| 轮次 | 消息结构 | prompt_tokens | cache_hit_tokens | cache_miss_tokens | total_tokens |
|------|---------|---------------|------------------|-------------------|--------------|
| 1 | [S, M] | 798 | 0 | 798 | 862 |
| 2 | [S, U1, M] | 813 | 0 | 813 | 877 |
| 3 | [S, U1, U2, M] | 826 | 640 | 186 | 890 |
| 4 | [S, U1, U2, U3, M] | 840 | 640 | 200 | 904 |
| 5 | [S, U1, U2, U3, U4, M] | 850 | 640 | 210 | 914 |

各段 token 反推：system ≈ 625，U1 ≈ 15，记忆 ≈ 173，U2 ≈ 13，U3 ≈ 14，U4 ≈ 10。

## 四、逐轮对比

| 轮次 | 上轮 prompt_tokens | 本轮 cache_hit | 差 (hit−上轮prompt) | 本轮 miss 组成 |
|------|-------------------|----------------|--------------------|---------------|
| 2 | 798 | 0 | −798 | 全部重算（连 system 都没命中） |
| 3 | 813 | 640 | −173 | 186 ≈ U2(13) + 记忆(173) |
| 4 | 826 | 640 | −186 | 200 ≈ U2 + U3 + 记忆 |
| 5 | 840 | 640 | −200 | 210 ≈ U2 + U3 + U4 + 记忆 |

## 四.五、对照实验：隔离「发送间隔」与「块级缓存」

针对「U2 在第 4、5 轮为何未命中」的疑问，把脚本改为：轮间加 2s 间隔 + 把同一个请求原样连发两次，分别验证 timing 与块级两个假设。

**实验 A：轮间加 2s 间隔复跑（排除「上一轮缓存尚未落盘就被下一轮赶上」的 timing 因素）**

| 轮次 | 消息结构 | prompt_tokens | cache_hit | cache_miss |
|------|---------|---------------|-----------|------------|
| 1 | [S, M] | 798 | 0 | 798 |
| 2 | [S, U1, M] | 813 | 512 | 301 |
| 3 | [S, U1, U2, M] | 826 | 640 | 186 |
| 4 | [S, U1, U2, U3, M] | 840 | 640 | 200 |
| 5 | [S, U1, U2, U3, U4, M] | 850 | 640 | 210 |

与无间隔原始数据（第 2 轮 hit=0）对比，唯一变化是**第 2 轮 hit 从 0 升到 512**：间隔消除了「第 1 轮缓存尚未异步落盘」的影响。但第 3/4/5 轮 hit 依然精确钉死 640，**U2 依旧未命中**——说明 U2 未命中与发送间隔无关。

**实验 B：完全相同请求连发两次（`[S, U1, U2, U3, M]` 原样发两遍）**

| 次数 | prompt_tokens | cache_hit | cache_miss |
|------|---------------|-----------|------------|
| 1 | 840 | 768 | 72 |
| 2 | 840 | 768 | 72 |

第 2 次命中 768 > 640，说明 U2（640-652）、U3 全部命中；只有尾部 72 token 未命中（最后一个不完整缓存块不参与缓存）。**证明缓存对「完全相同内容」是生效的，U2 本身可被命中**——它未命中只可能是「它后面的内容变了」。

**块大小反推（128 token/块，所有数字精确吻合）**

| 轮次 | 命中块 | 命中 token | 失效原因 |
|------|--------|-----------|---------|
| 2 | block 0-3 | 512 | block 4 尾部从 M 变为 U1 |
| 3 | block 0-4 | 640 | block 5 从 M 开头变为 U2 |
| 4/5 | block 0-4 | 640 | block 5 从 U2+M 变为 U2+U3(+U4) |
| 实验 B | block 0-5 | 768 | 尾部不完整块（72 token）不缓存 |

U2 落在 block 5（tokens 640-767），该块同时包含 U2 之后紧邻的内容。第 4 轮在 U2 后插入 U3，block 5 内容变化 → 整块失效 → U2 连带重算。

## 五、机制差异：为什么「跳过中间失效块」在直觉上可行、在数学上不成立

你此前问的核心是：**前缀缓存会不会跳过中间几个失效块，直接复用后面依然命中的相同部分？** 实测数据给出的答案是明确的**不会**——这并非 DeepSeek 独有，而是 KV 缓存的底层数学约束，与具体实现无关。

### 5.1 先讲底层约束：attention 的「长程可达性」

Transformer 自回归生成时，位置 `k` 的 Key/Value 由「该 token 自身向量」与「它之前所有 token 的隐藏状态」共同算出；位置 `k` 的 attention 输出更是对它**前面全部 k 个 token** 的加权聚合。因此任意位置的 KV 都隐含了它**左侧整段** token 的信息：

> 一旦前缀在位置 `i` 发生变化（新增/删除/改动），位置 `i` **及其之后所有位置**的 KV 在数学上全部失效——因为不存在「第 k 位的缓存」可以脱离它左侧的 token 独立存在。

这就是为什么命中永远是**连续前缀**：`cache_hit` 实现上总是「从 0 开始、一直匹配到第一个不一致点为止」，而不是「逐块随机命中」。中间任何一处失效，其后的缓存必然连带失效，**无法跳过**。实验 B 恰好印证：把 `[S, U1, U2, U3, M]` 原样连发两次能命中 768；但只要 U2 之后插入了 U3（内容变了），U2 就跟着重算。

### 5.2 DeepSeek：连续「缓存前缀单元」完整匹配

DeepSeek 官方把缓存建模为独立的**「缓存前缀单元」**，命中前提是**完整匹配**某一个单元，无法命中「半个」单元。落盘时机有三类：请求结束位置、公共前缀检测、固定 token 间隔落盘。受 Sliding Window Attention 影响，单元的存取与判别都有别于纯解码模型。实测命中数恒定是 128 的整数倍，正是「固定 token 间隔落盘」这种块级量化的直接证据。

> 注意：官方文档没有公布精确的单元 token 数，**64 / 128 都是推测，本文以实测数据反推为 128**，不要把它当成官方数字引用。

### 5.3 vLLM：Automatic Prefix Caching 的块级哈希

vLLM 是**推理框架**（不是模型），其 APC 把 KV 缓存按**固定大小块**（默认 16 token，PagedAttention 分页思想）切分，每块用「块内 token + 父哈希（此前整个前缀）」做哈希并存入哈希表。匹配时按块向前找**最长连续前缀**；且**只缓存完整块**（末尾不满一块的不缓存——正好解释实验 B 尾部那 72 token 未命中）。

关键点：vLLM 的块哈希含**父哈希链**，块 N 的唯一标识由它前面所有块共同决定。所以 vLLM 在跨请求共享前缀这件事上同样是**连续前缀匹配**，中间失效会沿父哈希链向后续块传导失效。块化改变的是**失效的粒度/边界**（token 级 vs 16 token 块级），并没有改变「必须前缀连续」这一本质。

### 5.4 SGLang：RadixAttention 的树状共享

SGLang 用 RadixAttention 把缓存组织成**基数树**，专门优化「树状共享前缀」（同一长文档被多个不同问题查询、多轮对话回退分支），支持变长块，比 vLLM 的线性前缀更灵活。但同样受 5.1 的 attention 约束支配——共享子前缀的 KV 依赖它左侧的 token，只能共享「左侧完全一致的子树路径」，中间变了，后面的共享照样不可用。

**小结**：无论 DeepSeek 单元缓存、vLLM 块哈希、还是 SGLang 基数树，「能不能复用」都收敛到同一个判据——**自 0 号 token 起逐 token（或逐块量化）完全相同的连续前缀**。中间失效块不可跳过。把 per-turn 不变的记忆放到稳定前缀（system 之后），才是这条规律下唯一持续吃得到缓存红利的结构。

## 六、国内外主流 LLM：谁依托 vLLM、谁用 Automatic Prefix Caching

先厘清一个概念维度：**vLLM 是开源推理/服务框架，Automatic Prefix Caching（APC）是缓存机制**，两者不在同一维度上。「谁用 vLLM」回答的是部署/服务形态，「谁用 APC」回答的是缓存要不要用户手动标注（显式断点）还是开箱即用（隐式自动）。

| 阵营 / 模型 | 官方 API 缓存形态 | 是否隐式自动前缀缓存 | 是否依托 vLLM 提供服务 | 备注 |
|---|---|---|---|---|
| **OpenAI** GPT-4o / GPT-5.x | 自动前缀缓存；GPT-5.6+ 增加显式 `cache_breakpoint` + `prompt_cache_key` | ✅ 自动，最小 1024 token | ❌ 闭源自研推理栈 | 命中按折扣价；GPT-5.6+ 写缓存收费 |
| **Anthropic** Claude | **显式** `cache_control` 断点（5min / 1h TTL） | ⚠️ 需手动标注，符合条件才自动 | ❌ 闭源自研 | 写缓存收费（1.25x / 2x），读 0.1x |
| **Google** Gemini | 隐式 + 显式 `CachedContent` 两套并存 | ✅ 隐式自动；显式可手动 | ❌ 闭源自研 | Gemini Pro 最小 4096 token |
| **DeepSeek** V4 / R1 | 上下文硬盘缓存 | ✅ 自动、无需改代码 | ❌ 自研推理栈 | 命中/未命中 ≈ 3.3%（四家里最低） |
| **智谱** GLM-5.x | 上下文缓存，隐式自动识别重复前缀 | ✅ 自动 | 官方 API 自研；**开源权重官方示例即 `vllm serve`**（GLM-4.5 等） | 命中 ≈ 18.6% |
| **月之暗面** Kimi K3 | 自动上下文缓存 | ✅ 自动 | 开源权重 GitHub 已提供 **vLLM** day-0 支持（`vllm serve moonshotai/Kimi-K3`） | 命中 ≈ 10% |
| **阿里** Qwen（百炼） | 显式 + 隐式两套并存 | ✅ 隐式自动（命中约 20% 价）；显式手动 `cache_control` | 开源权重（Qwen2.5/Qwen3）最常配 **vLLM** 或 **SGLang** | 显式创建缓存按约 125% 计费 |
| **xAI** Grok | 自动前缀缓存 | ✅ 自动 | ❌ 闭源 | — |
| **Groq** | 自动前缀缓存 | ✅ 自动 | ❌ Groq 自研 LPU | 极低延迟推理 |
| **Meta Llama / Mistral** 等开源模型 | 无官方托管，靠自托管 | — | 自托管生态主战场，几乎都跑 **vLLM** 或 **SGLang** | vLLM + APC 的典型使用方 |

**结论性观察：**

1. **开源模型（能自己部署的）**：Llama、Mistral、Qwen、GLM、DeepSeek 开源版、Kimi K3 的社区/自托管，几乎统一落到 **vLLM**（自带 Automatic Prefix Caching）或 **SGLang** 这类开源框架。
2. **闭源旗舰 API**：OpenAI、Anthropic、Google、DeepSeek、xAI、Groq 均为各自闭源推理栈，不对外暴露 vLLM；缓存走的是**自动前缀缓存**（OpenAI / Gemini / DeepSeek / GLM / Kimi）或**显式断点缓存**（Anthropic，Gemini / Qwen 可选显式）。
3. **对本文的意义**：无论服务商是 vLLM（自托管）还是隐式前缀缓存（官方 API），「稳定前缀放最前、可变内容放最后」都是唯一能持续吃到缓存红利的结构；记忆若放到 message 末尾，正好踩在所有实现的共同雷区上。

## 七、结论

**1. 记忆每轮都被全价重算，绝不是「只算新增 user」。**
每轮 `cache_miss` 都包含约 173 token 的记忆。第 3 轮起每轮 miss 量（186/200/210）远大于当轮新增 user（13/14/10），差额 ≈ 记忆规模，说明记忆从未进入缓存命中部分。

**2. 命中前缀被钉死在 640 的根因：128 token 的块级缓存（已由对照实验证实）。**
`cache_hit` 从第 3 轮起恒定 640（≈ system + U1），不再随历史增长。对照实验 B 证明：完全相同内容连发时 U2、U3 都能命中（hit=768），所以 U2 未命中不是缓存失效、更不是发送间隔，而是**块级粒度**——U2 落在 block 5（tokens 640-767），与它后面的紧邻内容共块；第 4 轮在 U2 后插入 U3 导致 block 5 内容变化、整块失效，U2 被连带重算。所有命中数字均能用 128 token/块精确复现（见四.五节）。

**3. 第 2 轮 hit=0 才是「发送间隔」的真实影响点，且加间隔即可恢复。**
无间隔时第 2 轮 hit=0（连固定 system 都拿不到红利），加 2s 间隔后命中 512——这是「第 1 轮缓存异步落盘尚未完成」的 timing 现象，与块级失效无关。脚本里 5 轮背靠背连发放大了这一现象。

## 八、对设计的建议

「记忆放 message 末尾」在缓存对角是最差选择：每轮都要为记忆（以及连带的历史）全价付费。若把记忆移到 system 之后（稳定前缀），记忆会进入公共前缀，每轮只需重算新增 user，记忆 token 持续命中。

更完整的架构级分析（记忆注入位置 × 时变性对缓存的影响、与 ChatGPT / Claude Code / Letta / hermes 的对照）见：
`docs/agent-research/2026-08-24-kv-cache-memory-injection.md`

## 九、如何复跑

```powershell
# 已通过 javac 编译到 target/cache-probe-classes，classpath 需包含 Jackson 3.x databind/core + annotations
$env:DEEPSEEK_API_KEY = "你的key"
$out = "yuemo-backend\yuemo-chat-laboratory\target\cache-probe-classes"
java -cp "$out;<jackson-databind.jar>;<jackson-core.jar>;<jackson-annotations.jar>" com.yuemo.ai.chat.laboratory.cache.DeepSeekCacheProbe
```

> 注意：databind 3.2.1 需要较新的 `com.fasterxml.jackson.core:jackson-annotations`（含 `JsonSerializeAs`，实测 2.22 可用，2.20 缺类会报 `NoClassDefFoundError`）。

---

*2026-08-24 · 实测于 DeepSeek 官方 API，模型 `deepseek-v4-flash`。数字为单次运行结果，缓存行为可能随服务端负载与缓存块划分略有波动，但定性与量级结论稳定。*