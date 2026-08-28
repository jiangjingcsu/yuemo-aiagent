按正则表达式递归搜索文件内容，支持上下文行、大小写控制、文件类型过滤、分页等（对齐 Claude Code Grep 协议，15 个字段全量实现）。

## 何时使用

- **按内容查找代码位置**：知道要找的关键字或正则模式，如"找出所有调用 foo() 的地方"。
- **定位符号引用**：搜索类名、函数名、变量名的使用位置。
- **查找 TODO/FIXME**：搜索注释中的待办标记。
- **确认某模式是否存在**：用 files_with_matches 快速判断哪些文件含匹配。
- **统计匹配数量**：用 count 模式统计每个文件的匹配行数。
- **查看上下文**：用 -A/-B/-C/context 显示匹配行前后若干行。

## 何时不要使用

- **按文件名查找**：用 glob 工具，grep 只搜索文件内容。
- **读取整个文件**：用 read 工具，grep 返回匹配行而非完整文件。
- **执行 shell 命令**：用 bash/powershell，grep 仅做内容搜索。
- **已知文件已知行号的读取**：直接 read 指定 offset/limit，不要 grep。

## 参数说明（15 个字段）

| 字段 | 类型 | 默认 | 说明 |
|---|---|---|---|
| pattern | string | （必填） | 正则表达式（Java Pattern 语法） |
| path | string | cwd | 搜索根目录（相对项目根）；**必须是目录，不能传文件路径**。只想搜单个文件时，传其所在目录（或其父目录），不要传 `.java` 等文件本身 |
| glob | string | 无 | 文件名 glob 过滤（如 `*.java`、`*.{ts,tsx}`）；**仅匹配文件名，不匹配路径**（与 rg --glob 不同，`**/*.java` 不会匹配，请用 `*.java`） |
| type | string | 无 | 文件类型过滤（如 `java`、`py`、`js`），对齐 rg --type；非法 type 会返回错误 |
| output_mode | string | files_with_matches | 输出模式：content/files_with_matches/count；非法值会返回错误 |
| -A | number | 0 | 匹配行后显示的行数（仅 content） |
| -B | number | 0 | 匹配行前显示的行数（仅 content） |
| -C | number | 0 | context 的别名 |
| -i | boolean | false | 大小写不敏感 |
| -n | boolean | true | 显示行号（仅 content） |
| -o | boolean | false | 仅输出匹配部分（仅 content） |
| context | number | 0 | 匹配行前后显示的行数（rg -C，仅 content） |
| head_limit | number | 250 | 全局最大返回结果数（0=不限）；content 模式下每文件最多贡献 50 条，防止单文件独占配额 |
| multiline | boolean | false | 多行模式（. 匹配换行，支持跨行 pattern）；采用 100 行滑动窗口匹配，超过 100 行跨度的 pattern 不匹配 |
| offset | number | 0 | 跳过前 N 条结果（分页） |

## 输出模式

- **files_with_matches**（默认）：仅返回含匹配的文件路径列表。
- **content**：返回匹配行，格式 `文件:行号:内容`，支持上下文行和 -o。
- **count**：返回每个文件的匹配行数，格式 `文件:数量`。

## 输出路径基准

- **返回路径相对 cwd**：与 Glob 工具一致，匹配文件以相对 cwd 的路径输出（如 `src/main/Foo.java`），可直接用于 read/edit 工具。
- **特殊情况返回绝对路径**：搜索根在 cwd 之外（相对路径会以 `../` 开头）或跨盘符时，回退输出绝对路径。

## 上下文行规则

- `-C` / `context` 设定基准（同时设置前后 N 行）。
- `-A` 覆盖后向上下文，`-B` 覆盖前向上下文。
- 上下文行仅在 `content` 模式生效。

## 文件类型过滤

`type` 参数支持常见编程语言类型（对齐 rg --type）：js/ts/tsx/jsx/py/rust/go/java/c/cpp/h/cs/rb/php/swift/kt/scala/sh/sql/html/css/xml/json/yaml/md/txt。

`glob` 参数支持标准 glob 语法（如 `*.java`、`*.{ts,tsx}`），与 `type` 可同时使用（取交集）。

## 关键约束

- **path 必须是目录，严禁传文件路径**：`path` 是搜索根目录。如果你要搜单个文件，传它所在目录（或其父目录），再用 `type`/`glob` 或精确 pattern 限定；**不要**把 `.../Foo.java` 这类文件路径传给 path——工具会返回「搜索根目录不存在或不是目录」错误。
- **搜索根目录在 Session.cwd 下**：默认从 cwd 开始搜索，可通过 path 参数指定子目录。
- **正则语法**：Java Pattern 标准正则（如 `foo.*bar`、`\d{4}-\d{2}-\d{2}`）。
- **跳过指定目录**：精确匹配跳过 `.git`、`.svn`、`.hg`、`node_modules`、`target`、`build`、`.idea`、`.vscode`、`__pycache__`（与 Glob 工具一致；其他以 `.` 开头的隐藏目录如 `.github`、`.mvn` 不跳过）。
- **跳过二进制文件**：读取文件前 8192 字节扫描 null 字节（对齐 rg 策略），命中则跳过并 info 日志告警；UTF-8 解码失败的文件也视为二进制跳过。
- **symlink 安全**：跳过指向 searchRoot 子树外的 symlink 文件，防止 workspace 逃逸。
- **分页**：通过 offset + head_limit 实现分页，默认最多返回 250 条；content 模式下每文件最多贡献 50 条。

## 使用流程

1. 确定要搜索的正则模式（如 `class\s+\w+Service`）。
2. 如需限定文件类型，传 glob 或 type 参数。
3. 如需限定搜索范围，传 path 参数指定子目录（**必须是目录**；只搜单个文件时传其所在目录，配合 type/glob 限定）。
4. 根据需求选择 output_mode：
   - 只想知道哪些文件含匹配 → files_with_matches（默认）
   - 想看具体匹配内容 → content
   - 想统计匹配数量 → count
5. 如需上下文，传 -C/context（或分别传 -A/-B）。
6. 如需分页，传 offset + head_limit。
7. 多个独立模式可并行 grep。