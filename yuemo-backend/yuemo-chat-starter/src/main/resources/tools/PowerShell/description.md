执行一条 PowerShell 命令字符串（优先使用 pwsh / PowerShell 7+，未安装时回退 powershell.exe 5.1，通过 `-NoProfile -EncodedCommand` 运行），默认具备主机用户的文件系统、进程和网络权限（若启用 sandbox 则改为在 Docker 容器内执行，权限受限）。Session.cwd 是默认工作目录，相对 workdir 路径从 Session.cwd 解析。自动注入 UTF-8 控制台编码前缀解决中文输出乱码。

## 何时使用

- **Windows 原生操作**：需要 Windows 特定的命令（如 `Get-Process`、`Get-Service`、注册表操作、WMI/CIM 查询）时，用本工具而非 Bash。
- **运行构建/测试命令**：msbuild、dotnet test、npm、mvn 等在 PowerShell 会话中执行。
- **文件系统操作**：Copy-Item、Move-Item、Remove-Item、New-Item 等。
- **Git 操作**：commit、diff、log、pull、clone 等版本控制操作。
- **环境信息查询**：`$PSVersionTable`、Get-Command、Get-Location 等。
- **组合命令**：多个相关命令用 `;` 分隔，或写一段 PowerShell 脚本完成复合操作。

## 何时不要使用

- **读取文件内容**：用 Read 工具（不要用 `Get-Content`/`cat`）。
- **按内容搜索**：用 Grep 工具（不要用 `Select-String`/`findstr`）。
- **按文件名查找**：用 Glob 工具（不要用 `Get-ChildItem -Recurse`/`dir /s`）。
- **精准修改文件**：用 Edit 工具（不要用 `Set-Content`/`(Get-Content) | Set-Content` 原地改文件）。
- **交互式命令**：stdin 已重定向到空设备，需要用户输入的命令会失败或挂起；需交互的命令请先转为非交互形式。
- **通用跨平台命令在 Windows 上不可用**：Unix 风格命令（ls/grep/find）优先考虑 Bash 或专用工具，不要把 PowerShell 当 bash 用。

## 关键约束

- **不可逆系统级破坏命令被硬拒绝**：`Remove-Item -Recurse -Force C:\`、`Format-Volume`、`Stop-Computer`、`Restart-Computer`、`Clear-Disk`、`Initialize-Disk`、`Set-ExecutionPolicy` 等命中危险黑名单会直接拒绝，不要尝试规避。
- **可逆破坏性操作会触发权限编排**：`Remove-Item -Recurse -Force <非系统路径>`、`git push --force` 等由 PermissionService 决策（PermissionMode 状态机 + permissions.json 规则），命中 ask 规则时会弹出权限询问等待用户决策。
- **退出码非零不是失败**：命令成功执行但退出码非零（如测试失败、`$LASTEXITCODE` 非 0）属于业务结果，会作为正常输出返回，你需要自行解读。
- **超时是失败**：超过 timeout 会强制终止并返回超时提示。timeout 单位为毫秒，默认 120000，最大 600000。
- **非交互执行**：stdin 已重定向到空设备，命令无法读取用户输入，只读 stdin 的命令会立即收到 EOF。
- **workdir 必须是已存在目录**：相对路径从 Session.cwd 解析；传入不存在的路径会返回「workdir 不是有效目录」错误。
- **输出有捕获上限**：单流（stdout/stderr 各自）默认 1MB，超出会截断并追加截断标记；长输出命令请改用 Read 并分段读取。
- **stdout/stderr 分离返回**：stderr 单独以 `stderr:` 段展示，便于定位错误。
- **命令长度上限**：单条命令长度超过上限（默认 100 万字符）会拒绝执行；超长逻辑请拆分多条命令。
- **中文乱码已处理**：已自动注入 UTF-8 控制台编码前缀（`[Console]::OutputEncoding` 与 `$OutputEncoding`），无需自行设置。

## 使用流程

1. 确认要执行的命令（优先用 Read/Grep/Glob 做查询类操作，把 PowerShell 留给 Windows 系统操作、构建、测试、Git）。
2. 如需在特定目录执行，传 `workdir`（相对路径从 Session.cwd 解析）。
3. 预计耗时较长的命令传 `timeout`（毫秒），避免默认 120s 提前终止。
4. 执行后检查退出码与输出：退出码非零时根据输出定位原因（如测试失败、依赖缺失），修正后重试。
5. 多个独立的只读/查询类操作避免用 PowerShell 串联，应并行使用专用工具。
