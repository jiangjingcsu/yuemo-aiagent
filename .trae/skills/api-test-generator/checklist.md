# 测试用例生成检查清单

每个 Controller 的每个 `@*Mapping` 方法都必须按本清单逐项检查。生成的测试用例数 = 正向 + 反向 + 边界。

## 1. 正向用例（Happy Path）

每个方法至少 1 个。

- [ ] 调用 Service 的真实方法签名（用 Mockito `when().thenReturn()` 模拟正常返回）
- [ ] 断言 HTTP 状态码（200/201/204 视语义而定）
- [ ] 断言响应体关键字段（至少 1 个业务字段，不能只断言 status）
- [ ] 若返回 `ResponseEntity`，断言 status 与 body
- [ ] 若返回 `List`，断言 `hasSize` 和首元素字段

## 2. 反向用例（按异常类型枚举）

参考 `GlobalExceptionHandler`，对每个方法枚举所有可能抛出的异常类型。

### 2.1 `IllegalArgumentException` → 400 BAD_REQUEST

- [ ] Service 抛 `IllegalArgumentException("xxx")` → 期望 400 + `code = "BAD_REQUEST"` + `message` 包含异常消息
- [ ] 适用场景：参数非法、ID 不存在（部分实现抛此异常而非 NotFoundException）

### 2.2 `IllegalStateException` → 409 CONFLICT

- [ ] Service 抛 `IllegalStateException("xxx")` → 期望 409 + `code = "CONFLICT"`
- [ ] 适用场景：状态非法（如对归档会话追加消息、session busy 时压缩）

### 2.3 `NotFoundException` → 404 NOT_FOUND

- [ ] Service 抛 `NotFoundException("xxx")` → 期望 404 + `code = "NOT_FOUND"`
- [ ] 适用场景：资源不存在（如 sessionId 不存在）

### 2.4 `@Valid` 校验失败 → 400 VALIDATION_ERROR

仅适用于 `@Valid @RequestBody` 的方法。

- [ ] 传空 body → 期望 400 + `code = "JSON_PARSE_ERROR"` 或 `VALIDATION_ERROR`
- [ ] 缺必填字段（如 `@NotBlank` 字段为空字符串）→ 期望 400 + `code = "VALIDATION_ERROR"` + `details` 非空
- [ ] 字段类型不匹配（如 enum 字段传非法值）→ 期望 400 + `code = "JSON_PARSE_ERROR"`
- [ ] JSON 格式错误（如缺引号）→ 期望 400 + `code = "JSON_PARSE_ERROR"`

### 2.5 必填 query 参数缺失 → 400 PARAM_MISSING

仅适用于 `@RequestParam(required = true)` 的方法。

- [ ] 不传必填 query 参数 → 期望 400 + `code = "PARAM_MISSING"`
- [ ] 适用场景：如 `list` 接口未传 `workspaceId`

### 2.6 未知异常 → 500 INTERNAL_ERROR

- [ ] Service 抛 `RuntimeException("xxx")`（非上述已知类型）→ 期望 500 + `code = "INTERNAL_ERROR"`
- [ ] 用于验证兜底逻辑

## 3. 边界用例

按参数类型枚举：

### 3.1 字符串参数

- [ ] 空字符串 `""`（区分于 null）
- [ ] 仅空白字符 `"   "`
- [ ] 超长字符串（如 10KB）
- [ ] 特殊字符：`<script>`、`' OR 1=1`、Unicode emoji、CRLF 注入
- [ ] 路径穿越：`../../etc/passwd`（特别是涉及文件路径的接口，如 RulesController/YuemoMdController）

### 3.2 数值参数

- [ ] 0、负数、Long.MAX_VALUE
- [ ] 浮点数（若期望整数）
- [ ] 溢出场景

### 3.3 集合参数

- [ ] 空数组 `[]`
- [ ] 单元素数组
- [ ] 大数组（如 1000 个元素）

### 3.4 PathVariable

- [ ] 含 `/` 的值（路径穿越）
- [ ] URL 编码字符（如 `%2F`）
- [ ] 超长 ID

## 4. 幂等性用例（仅适用幂等接口）

针对 `getSession`、`getContextInfo`、`compactSession` 等接口：

- [ ] 同一参数连续调用 N 次，返回结果一致
- [ ] 验证项目 memory 中的约束："getSession/listTurns/getContextInfo/compactSession 任一接口必须幂等初始化 per-session runtime"

## 5. 并发用例（仅适用关键接口）

针对 `createSession`、`chatStream`、`compactSession` 等：

- [ ] 同一 sessionId 并发调用，验证 `synchronized` 锁是否生效
- [ ] 不同 sessionId 并发调用，验证无相互阻塞
- [ ] ponytail: 这类用例可用 `CompletableFuture.allOf` + `parallelStream` 实现，无需引入专门并发测试库

## 6. 不需要测试的场景（明确排除）

避免无效测试：

- **getter/setter**：record 自动生成，无需测
- **纯转发逻辑**：Controller 仅转发到 Service，反向用例已覆盖
- **Spring 框架行为**：如 `@RequestMapping` 路由本身
- **SSE 流式**：归 L3 层
- **持久化**：归 infrastructure 模块 SelfCheck
