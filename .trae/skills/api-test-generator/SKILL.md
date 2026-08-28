---
name: "api-test-generator"
description: "为 yuemo-chat-interface 模块的 Controller 生成 @WebFluxTest + WebTestClient API 契约测试。当用户要求生成 Controller 测试、API 测试、补测试用例、提升测试覆盖率，或点名某个 Controller（如 SessionController/RulesController/HealthController 等）需要测试时调用此 skill。"
---

# API 测试生成 Skill

为 `yuemo-chat-interface` 模块的 Controller 生成 API 契约测试。

## 适用范围

- **目标模块**：`yuemo-backend/yuemo-chat-interface`
- **目标包**：`com.yuemo.ai.chat.interfaces.controller`（含 `core` 子包）
- **Spring Boot 版本**：4.1.0（重要：模块化重构后测试支持独立 jar，详见下方"依赖说明"）
- **测试框架**：`@WebFluxTest` + `WebTestClient` + JUnit 5 + Mockito（`@MockitoBean`）+ AssertJ
- **测试目录**：`yuemo-backend/yuemo-chat-interface/src/test/java/com/yuemo/ai/chat/interfaces/controller/`

## 依赖说明（Spring Boot 4.x 模块化关键变化）

Spring Boot 4.0 对测试基础设施做了模块化重构（参考 [Migration Guide](https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-4.0-Migration-Guide)）：

- `spring-boot-starter-test` **不再包含** WebFlux/WebMvc 测试支持
- WebFlux 测试支持独立到 `spring-boot-starter-webflux-test`（传递包含 `spring-boot-starter-test`）
- `@WebFluxTest` 注解的新包路径：`org.springframework.boot.webflux.test.autoconfigure.WebFluxTest`
  - ⚠️ **不是** Spring Boot 3.x 的 `org.springframework.boot.test.autoconfigure.web.reactive.WebFluxTest`
- `@MockBean` **已被移除**，替代为 `@MockitoBean`（来自 Spring Framework 7 的 `org.springframework.test.context.bean.override.mockito.MockitoBean`）
  - ⚠️ **不是** Spring Boot 3.x 的 `org.springframework.boot.test.mock.mockito.MockBean`（该包在 4.x 不存在）

`yuemo-chat-interface/pom.xml` 已配置好测试依赖，无需重复添加。

## 关键约束：必须显式声明 @ContextConfiguration

interface 模块**没有 `@SpringBootApplication` 主类**（主类 `ChatApplication` 在 starter 模块），`@WebFluxTest` 默认向上查找 `@SpringBootConfiguration` 会失败，报错：

```
Unable to find a @SpringBootConfiguration by searching packages upwards from the test.
```

**解决方案**：每个测试类必须显式声明 `@ContextConfiguration(classes = {...})`，列出需要的 bean：

```java
@WebFluxTest(controllers = XxxController.class)
@Import(GlobalExceptionHandler.class)
@ContextConfiguration(classes = { XxxController.class, GlobalExceptionHandler.class })
class XxxControllerTest { ... }
```

如果 Controller 注入了 Service，需要把 Service 的 MockitoBean 也加到 classes 中（或用 `@MockitoBean` 自动注册）。

## 输入

调用方需提供：

1. **Controller 类全限定名或文件路径**（必需）
2. **测试范围**（可选，默认全覆盖该 Controller 的所有 @*Mapping 方法）
3. **重点场景**（可选，如"只测反向用例"、"重点测幂等"）

## 输出

在 `src/test/java/.../<ControllerName>Test.java` 写入完整测试类，并执行 `mvn test -pl yuemo-chat-interface -Dtest=<ControllerName>Test` 验证通过。

## 执行流程（Agent 必须严格按顺序执行）

### 1. 扫描源码上下文

并行读取以下文件，提取测试生成所需信息：

| 文件 | 提取信息 |
|---|---|
| `<Controller>.java` | 类级 `@RequestMapping` 前缀、所有 `@*Mapping` 方法签名、注入的 Service 字段、`@PathVariable` / `@RequestParam` / `@RequestBody` / `@Valid` 标注 |
| 相关 DTO record（如 `SessionInfoResponse`、`HealthResponse`） | 字段列表、静态工厂方法（如 `from()`、`up()`）|
| 相关 Command record（如 `CreateSessionCommand`） | 字段列表、toCommand() 转换逻辑 |
| Service 接口（如 `SessionApplicationService`） | 方法签名，用于 Mockito `when().thenReturn()` |
| `GlobalExceptionHandler` | 异常 → HTTP 状态码映射（详见下方对照表）|
| `ErrorResponse` | 错误响应结构（`code` + `message` + 可选 `details`）|

### 2. 按 checklist 生成用例

参考 [checklist.md](file:///d:/anti_workspace/yuemo-aiagent6.0/.trae/skills/api-test-generator/checklist.md)，每个 @*Mapping 方法至少覆盖：
- 1 个正向用例（happy path）
- N 个反向用例（按异常类型枚举）
- 边界用例（空值、超长、特殊字符等）

### 3. 写测试代码

参考 [examples/HealthControllerTest.example.java](file:///d:/anti_workspace/yuemo-aiagent6.0/.trae/skills/api-test-generator/examples/HealthControllerTest.example.java) 的代码风格。

**关键代码模式**：

```java
import org.springframework.boot.webflux.test.autoconfigure.WebFluxTest;  // ⚠️ Spring Boot 4.x 新包路径
import org.springframework.test.context.bean.override.mockito.MockitoBean;  // ⚠️ Spring Boot 4.x 替代 @MockBean

@WebFluxTest(controllers = XxxController.class)
@Import(GlobalExceptionHandler.class)  // 必须导入异常处理器，否则反向用例的状态码断言失效
@ContextConfiguration(classes = { XxxController.class, GlobalExceptionHandler.class })  // interface 模块无主类，必须显式声明
class XxxControllerTest {

    @Autowired WebTestClient webClient;
    @MockitoBean XxxApplicationService service;  // mock 掉 application 层

    // 正向用例
    @Test
    void should_return_200_when_xxx() {
        when(service.xxx(any())).thenReturn(...);
        webClient.get()
            .uri("/api/xxx")
            .exchange()
            .expectStatus()
            .isOk()
            .expectBody()
            .jsonPath("$.field")
            .isEqualTo(value);
    }

    // 反向用例：service 抛 IllegalArgumentException → 400
    @Test
    void should_return_400_when_param_invalid() {
        when(service.xxx(any())).thenThrow(new IllegalArgumentException("..."));
        webClient.get()
            .uri("/api/xxx")
            .exchange()
            .expectStatus()
            .isBadRequest()
            .expectBody()
            .jsonPath("$.code")
            .isEqualTo("BAD_REQUEST");
    }
}
```

**代码风格约束**：spring-javaformat 强制每个方法调用换行（如 `.uri()`、`.exchange()`、`.expectStatus()` 各占一行），生成代码时必须遵守，否则 `validate` 阶段会失败。生成后跑 `mvn spring-javaformat:apply` 自动修复格式。

### 4. 执行验证

```powershell
cd d:\anti_workspace\yuemo-aiagent6.0\yuemo-backend
mvn test -pl yuemo-chat-interface -Dtest=<ControllerName>Test -q
```

- 编译失败 → 修测试代码
- 用例失败 → 区分"测试写错"和"接口有 bug"：
  - 测试写错（断言期望与实际不符但实际是合理的）→ 修断言
  - 接口有 bug（实际行为违反语义）→ **不要在测试里妥协**，告诉用户这是发现的真实缺陷

### 5. 报告结果

向用户报告：
- 生成的测试文件路径
- 用例数量统计（正向/反向/边界）
- 执行结果（通过/失败）
- 发现的接口缺陷（如有）

## 异常 → HTTP 状态码对照表（来自 GlobalExceptionHandler）

| Service 抛出的异常 | HTTP 状态码 | ErrorResponse.code | 典型场景 |
|---|---|---|---|
| `IllegalArgumentException` | 400 | `BAD_REQUEST` | 参数非法、ID 不存在 |
| `IllegalStateException` | 409 | `CONFLICT` | 状态非法（如对归档会话追加消息、session busy 时压缩）|
| `NotFoundException` | 404 | `NOT_FOUND` | 资源不存在 |
| `MethodArgumentNotValidException` | 400 | `VALIDATION_ERROR` | `@Valid` 校验失败（含 details 字段级错误）。⚠️ **WebFlux 中实际很少直接抛出**，`@Valid` + `@NotBlank` 校验失败抛的是 `WebExchangeBindException`（见下行）|
| `WebExchangeBindException` | 400 | `PARAM_MISSING` | ⚠️ **WebFlux 中 `@Valid` + `@NotBlank` 校验失败抛此异常**。继承自 `ServerWebInputException`（不是 `MethodArgumentNotValidException`），被 `handleMissingParam` 捕获返回 `PARAM_MISSING` 而非 `VALIDATION_ERROR` |
| `ServerWebInputException` | 400 | `PARAM_MISSING` | 必填 query 参数缺失、**WebFlux 中 body 缺失或格式错误也会包装为此类** |
| `HttpMessageNotReadableException` | 400 | `JSON_PARSE_ERROR` | 请求体 JSON 解析失败（⚠️ WebFlux 中实际很少直接抛出，常被包装为 `ServerWebInputException`）|
| `Exception`（兜底） | 500 | `INTERNAL_ERROR` | 未知异常 |

> **ponytail: WebFlux body 解析异常的坑** — 当 `@RequestBody` 标注的接口收到空 body 或非法 JSON 时，Spring WebFlux 会把 `HttpMessageNotReadableException` 包装为 `ServerWebInputException`，而 `@ExceptionHandler` 按异常类型本身匹配（不递归 cause），所以实际返回 `PARAM_MISSING` 而非 `JSON_PARSE_ERROR`。写测试时遇到 body 解析异常的断言用 `PARAM_MISSING`，并在测试注释中标注这一行为。后续若需区分两种场景，需在 GlobalExceptionHandler 内检查 `e.getCause() instanceof HttpMessageNotReadableException`。

> **ponytail: WebFlux `@Valid` + `@NotBlank` 校验失败的坑** — 当 `@RequestBody` 标注的 DTO 字段上 `@NotBlank` 校验失败时，WebFlux 抛 `WebExchangeBindException`（继承自 `ServerWebInputException`，**不是** `MethodArgumentNotValidException`）。`@ExceptionHandler` 按异常类型本身匹配，被 `handleMissingParam` 捕获返回 `PARAM_MISSING` 而非 `VALIDATION_ERROR`。写测试时 `@NotBlank` 反向用例断言用 `PARAM_MISSING`。后续若需区分校验失败与参数缺失，需在 GlobalExceptionHandler 内单独 `@ExceptionHandler(WebExchangeBindException.class)` 并提取 `getFieldErrors()`。

## 通用测试模式（按场景）

### 场景 1：含 `@PathVariable` 的接口

```java
webClient.get().uri("/api/session/{id}?workspaceId={ws}", id, ws).exchange()...
```

### 场景 2：含 `@Valid @RequestBody` 的接口

```java
webClient.post().uri("/api/session")
    .contentType(MediaType.APPLICATION_JSON)
    .bodyValue("""{"field":"value"}""")
    .exchange()
    .expectStatus().isCreated();
```

反向：传空 body / 缺必填字段 / 字段类型不匹配 / JSON 格式错误 → 期望 400。

### 场景 3：返回 `List<XxxResponse>` 的接口

```java
webClient.get().uri("/api/xxx").exchange()
    .expectStatus().isOk()
    .expectBodyList(XxxResponse.class).hasSize(n);
```

### 场景 4：返回 `void`（@ResponseStatus 标注）的接口

```java
webClient.delete().uri("/api/session/{id}?workspaceId={ws}", id, ws).exchange()
    .expectStatus().isNoContent();
```

### 场景 5：SSE 流式接口（chatStream）

不在本 Skill 范围内。SSE 流式测试归 L3 层，后续单独处理。

## 风格约束（遵循项目 ponytail 规则）

1. **中文注释**：测试方法名用英文驼峰，但注释和断言描述用中文
2. **不写无关测试**：不为"凑覆盖率"写没意义的测试（如测 getter/setter）
3. **不引入新依赖**：只用 spring-boot-starter-test 已有的工具
4. **最少代码**：能用 `@Autowired WebTestClient` 就不自定义 RestAssured
5. **断言精准**：反向用例必须断言 `code` 字段，不能只断言状态码
6. **Mock 边界**：只 mock application 层 Service，不 mock domain 层值对象

## 已知限制

- **不测 SSE 流式**：chatStream 等流式接口需用 `WebTestClient.returnResult().getResponseBody()` 配合 `StepVerifier`，复杂度高，归 L3 层
- **不测跨 Controller 业务流**：如"创建 session → 发消息 → 压缩"端到端流程，归 L4 行为测试
- **不测持久化**：EventStore、FileSnapshotPort 等真实 IO 由 infrastructure 模块的 SelfCheck 自检覆盖
