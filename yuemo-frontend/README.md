# Yuemo AI Agent 前端

AI Coding Agent 桌面客户端，对标 Claude Code 体验。基于 Electron + Vue 3 + TypeScript，对接本地 Spring Boot 后端（`http://127.0.0.1:8080`）。

## 技术栈

- Electron 31 + electron-vite（三段构建 main / preload / renderer）
- Vue 3 `<script setup lang="ts">` + Pinia + Vue Router
- Naive UI（暗色主题，主色暖橙 `#D97757`）
- `@microsoft/fetch-event-source`（POST + JSON body SSE）
- markdown-it + highlight.js
- electron-builder（Windows NSIS 打包）

## 目录结构

```
yuemo-frontend/
├── package.json
├── electron.vite.config.ts
├── electron-builder.yml
├── tsconfig.json / tsconfig.node.json / tsconfig.web.json
├── src/
│   ├── main/                 # Electron 主进程
│   ├── preload/              # preload 脚本（contextBridge）
│   ├── shared/               # 主进程/渲染进程共享类型
│   └── renderer/
│       ├── index.html
│       └── src/
│           ├── main.ts       # Vue 入口
│           ├── App.vue       # 根组件（主题配置）
│           ├── api/          # REST + SSE 客户端封装
│           ├── assets/       # 全局样式
│           ├── components/   # UI 组件
│           │   ├── layout/   # AppLayout / Sidebar / TopBar / InputBar
│           │   ├── message/  # MessageList / MessageItem / MarkdownView / CodeBlock / ReasoningBlock
│           │   ├── tool/     # ToolCallCard
│           │   ├── permission/  # PermissionDialog
│           │   ├── status/   # StepProgress / UsageBadge / CompactionBadge
│           ├── composables/  # useSseStream / usePermission
│           ├── router/       # 路由配置
│           ├── stores/       # Pinia stores（session / agent / model / settings / notification）
│           ├── types/        # TS 类型定义（events / session / api）
│           ├── utils/        # 工具函数（format / sse-parser）
│           └── views/        # 视图页（SessionView / SettingsView / AboutView）
```

## 首次安装

本项目依赖 pnpm（由 `package.json` 的 `packageManager` 字段锁定版本，建议通过 corepack 自动激活）。首次拉取代码后，按以下顺序执行：

```powershell
# 1. 一次性设置用户级环境变量（electron 镜像 + corepack 缓存迁移到 D 盘）
#    幂等可重复执行；执行后需关闭并重新打开 PowerShell 窗口让变量生效
.\scripts\setup-env.ps1

# 2. 关闭并重开 PowerShell 后，安装依赖
pnpm install

# 3. 启动开发服务器
pnpm dev
```

如果 lockfile 与 package.json 完全一致且不希望触发任何重建，可改用：

```powershell
pnpm dev:safe    # 等价于 pnpm install --frozen-lockfile && electron-vite dev
```

`--frozen-lockfile` 会在 lockfile 与 package.json 不一致时直接报错（`ERR_PNPM_OUTDATED_LOCKFILE`），而**不**自动重建 `node_modules`，适合 CI 或追求环境稳定的本地开发场景。

## 开发

```bash
npm install        # 安装依赖（网络慢可用淘宝镜像，已在 .npmrc 配置）
npm run dev        # 启动开发服务器
npm run typecheck  # 类型检查
npm run build      # 构建（main + preload + renderer）
npm run build:win  # 打包 Windows NSIS 安装包
```

## 后端对接

- 后端默认地址：`http://127.0.0.1:8080`
- 开发模式：通过 vite proxy 转发 `/api` 和 `/models`，避免 CORS
- 生产模式：从 `localStorage` 读取后端地址（默认 `http://127.0.0.1:8080`），可在设置页修改
- SSE 端点：`POST /api/sessions/{id}/messages`（POST + JSON body，非 GET）
- 支持 17 种 SSE 事件 + ping 心跳

## 功能

- 会话列表 / 新建 / 删除 / 切换
- 实时流式消息展示（文本 / 推理 / 工具调用四态聚合）
- Markdown 渲染 + 代码块语法高亮 + 复制
- 权限询问弹窗（允许本次 / 允许并记住 / 拒绝 / 拒绝并记住）
- 中断 / steer / undo
- Token 用量 / 步骤进度 / 上下文压缩状态徽标
- 系统通知（窗口失焦时通过 IPC 调用原生通知）
- 全局快捷键 `Ctrl+Shift+Y` 唤起 / 隐藏窗口
- 关闭最小化到托盘

## 故障排查

### electron 下载失败（`RequestError: read ECONNRESET`）

electron 的 postinstall 脚本要从 GitHub 下载 ~100MB 二进制包，被墙会报 `ECONNRESET`。项目级 `.npmrc` 中的 `electron_mirror` 在 pnpm 11 postinstall 子进程环境下读取不到（子进程工作目录在 `.pnpm/electron@x.y.z/node_modules/electron`，向上查找 `.npmrc` 命中不了项目根），导致 `@electron/get` 回退到默认 GitHub 源。

**解决方案**：依赖用户级环境变量 `ELECTRON_MIRROR`（优先级最高，任何子进程都能读到）。

```powershell
# 检查是否已设置
[Environment]::GetEnvironmentVariable('ELECTRON_MIRROR', 'User')
# 应返回: https://registry.npmmirror.com/-/binary/electron/

# 若未设置，执行脚本重新设置
.\scripts\setup-env.ps1
# 然后关闭并重开 PowerShell 窗口
```

### `node_modules` 反复被重建（"modules directory will be removed and reinstalled"）

pnpm 检测到 `node_modules` 物理状态与 `pnpm-lock.yaml` 不一致时会要求重建。常见触发原因：

1. **混用了 npm/yarn**：曾经用 `npm install` 装过依赖，目录结构不是 pnpm 的符号链接布局
2. **pnpm 工具版本漂移**：项目 `package.json` 锁定 pnpm 11.14.0（通过 `packageManager` 字段），但若全局 pnpm 是其他版本且 corepack 未启用，可能导致 store 布局差异
3. **手动删过 `node_modules` 部分文件**
4. **`.npmrc` 的 `node-linker` 配置变化**

**排查步骤**：

```powershell
# 1. 确认 pnpm 版本（项目内应由 corepack 激活为 11.14.0）
pnpm --version

# 2. 确认 store-dir 配置
pnpm config get store-dir
# 应返回 D:\pnpm-repo\store（或你配置的路径）

# 3. 确认未混用其他包管理器
where.exe pnpm
# 若出现多个入口（如 npm 全局装的 pnpm + 独立安装的 pnpm），可能造成版本冲突
```

### C 盘冗余目录清理（可选）

历史原因，C 盘可能存在以下冗余目录，占用磁盘空间但不影响功能：

| 目录 | 用途 | 是否可清理 |
|---|---|---|
| `C:\Users\<user>\AppData\Local\pnpm\store` | 旧的 store（与 `D:\pnpm-repo\store` 重复） | ✅ 可清理 |
| `C:\Users\<user>\AppData\Local\pnpm\.tools\` | corepack 解压 pnpm 工具自身的临时目录 | ✅ 设置 `COREPACK_HOME` 后可清理 |
| `C:\Users\<user>\AppData\Local\electron\Cache` | 旧的 electron 二进制缓存 | ✅ 设置 `ELECTRON_CACHE` 并迁移后可清理 |

**清理前请关闭所有 pnpm 进程**（包括 IDE 内置终端、运行中的 electron-vite dev 等）：

```powershell
# 清理 C 盘冗余 store（D 盘 store 会继续工作）
Remove-Item -Recurse -Force "$env:LOCALAPPDATA\pnpm\store"

# 清理 corepack 旧临时目录（已设置 COREPACK_HOME 后，corepack 不会再写这里）
Remove-Item -Recurse -Force "$env:LOCALAPPDATA\pnpm\.tools"

# 清理旧 electron 缓存（已设置 ELECTRON_CACHE 并迁移后，electron 不会再写这里）
Remove-Item -Recurse -Force "$env:LOCALAPPDATA\electron\Cache"
```

> **注意**：清理 `C:\...\AppData\Local\pnpm\store` 后，下次 `pnpm install` 会从 D 盘 store 复用包，不会重新下载。清理 `.tools` 后，corepack 会在 `D:\pnpm-repo\corepack` 重新解压 pnpm 工具（仅一次性开销）。清理 `electron\Cache` 前请先迁移到 `D:\pnpm-repo\electron-cache`（执行 `setup-env.ps1` 会有迁移提示）。

### EPERM 处理（`ERR_PNPM_EPERM`）

**症状**：`pnpm install` 或 `pnpm dev` 报错：

```
[ERR_PNPM_EPERM] [...] EPERM: operation not permitted,
  rename '...electron_tmp_<PID>_<n>' -> '...electron'
```

**根因**：electron 的 postinstall 脚本会创建临时目录 `electron_tmp_<PID>_<n>`，然后 rename 为 `electron`。如果：

1. **前一次 postinstall 未完成**：连续执行 `pnpm dev`，第一次的 postinstall 还在运行，第二次的 rename 撞上锁
2. **IDE 文件监控占用**：VSCode/WebStorm/TRAE 的文件监控持有 electron 目录句柄
3. **防病毒软件扫描**：Windows Defender 实时扫描占用文件

**解决方案**：

```powershell
# 1. 使用专用清理脚本（推荐，含 3 次重试 + .NET API 删除）
.\scripts\clean-node-modules.ps1

# 2. 清理后重新安装
pnpm install
```

**避免复发的最佳实践**：
- **不要连续执行 `pnpm dev`**：如果第一次 `pnpm dev` 还在运行（electron postinstall 进行中），等它完成或 Ctrl+C 终止后再执行第二次
- **使用 `pnpm dev:safe`**：用 `--frozen-lockfile` 防止 node_modules 被意外重建
- **关闭 IDE 文件监控**：若频繁 EPERM，尝试在 IDE 设置中排除 `node_modules` 目录的文件监控

### 目录统一说明

本项目所有 pnpm/electron 相关目录统一归到 `D:\pnpm-repo`，避免 C 盘污染：

| 目录 | 用途 | 期望位置 | 配置来源 |
|---|---|---|---|
| pnpm store | 依赖包缓存（532 个包） | `D:\pnpm-repo\store` | `.npmrc` 的 `store-dir` + 全局 config |
| pnpm cache | HTTP 下载缓存 | `D:\pnpm-repo\cache` | `.npmrc` 的 `cache-dir` + 全局 config |
| corepack | pnpm 工具自身解压 | `D:\pnpm-repo\corepack` | 环境变量 `COREPACK_HOME` |
| electron 缓存 | electron 二进制 zip | `D:\pnpm-repo\electron-cache` | 环境变量 `ELECTRON_CACHE` |

**为什么 `D:\.pnpm-store` 会出现**：

corepack 激活的 pnpm 11.14.0 在 `C:\...\AppData\Local\pnpm\.tools\pnpm\11.14.0_tmp_<PID>\` 运行，该临时实例在 postinstall 子进程环境下**读取不到全局 config**（`C:\...\AppData\Local\pnpm\config\rc`），于是回退到 pnpm 11 默认 store 位置 `D:\.pnpm-store`（项目盘符根目录）。

**已修复**：项目级 `.npmrc` 显式声明了 `store-dir=D:\pnpm-repo\store` 和 `cache-dir=D:\pnpm-repo\cache`，postinstall 子进程向上查找 .npmrc 会命中项目根，不再回退到默认位置。

**清理 `D:\.pnpm-store`**（设置好 `.npmrc` 后可安全清理）：

```powershell
# 确认 D:\pnpm-repo\store 已有依赖（reused 532 表示已缓存）
pnpm install

# 清理 D:\.pnpm-store（不再使用）
Remove-Item -Recurse -Force 'D:\.pnpm-store'
```
