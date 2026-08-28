<!--
  MCP 管理面板（嵌入 SettingsView 的 mcp tab）

  功能：
    1. server 列表：展示所有 MCP server 的状态、工具数、传输类型
    2. server 操作：连接/断开/删除/新增
    3. 工具列表：按 server 分组展示 MCP 工具
    4. 配置重载：重新加载 mcp.json

  布局：
    - 顶部工具栏：刷新 + 重载配置 + 新增按钮
    - server 列表表格
    - 工具列表折叠面板

  ponytail: 组件职责单一，只做 UI 交互；数据管理由 stores/mcp.ts 负责
-->
<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import {
  NButton,
  NSpace,
  NTag,
  NEmpty,
  NList,
  NListItem,
  NThing,
  NText,
  NCollapse,
  NCollapseItem,
  NSpin,
  useMessage
} from 'naive-ui'
import { RefreshOutline, AddOutline, CloudUploadOutline } from '@vicons/ionicons5'
import { useMcpStore } from '@renderer/stores/mcp'
import type { McpServerStatusResponse } from '@renderer/api/mcp'

const mcpStore = useMcpStore()
const message = useMessage()

/** 新增对话框显示状态 */
const showAddDialog = ref(false)

/** 新增表单数据 */
const addForm = ref({
  type: 'local' as 'local' | 'remote',
  name: '',
  command: 'npx -y @modelcontextprotocol/server-filesystem /tmp',
  url: '',
  enabled: true
})

/** 状态颜色映射 */
function statusTagType(status: string): 'success' | 'warning' | 'error' | 'default' {
  switch (status) {
    case 'connected':
      return 'success'
    case 'connecting':
      return 'warning'
    case 'failed':
      return 'error'
    default:
      return 'default'
  }
}

/** 状态中文显示 */
function statusLabel(status: string): string {
  switch (status) {
    case 'connected': return '已连接'
    case 'connecting': return '连接中'
    case 'failed': return '失败'
    case 'disabled': return '已禁用'
    case 'needs_auth': return '需授权'
    case 'needs_client_registration': return '需注册'
    default: return status
  }
}

/** 连接/断开 server */
async function handleToggleConnection(server: McpServerStatusResponse): Promise<void> {
  if (server.status === 'connected') {
    await mcpStore.disconnectServer(server.name)
  } else {
    await mcpStore.connectServer(server.name)
  }
}

/** 删除 server */
async function handleDelete(name: string): Promise<void> {
  await mcpStore.removeServer(name)
}

/** 刷新 */
async function handleRefresh(): Promise<void> {
  await mcpStore.refreshAll()
  message.success('已刷新')
}

/** 重载配置 */
async function handleReload(): Promise<void> {
  await mcpStore.reloadConfig()
}

/** 提交新增 server */
async function handleAddServer(): Promise<void> {
  const name = addForm.value.name.trim()
  if (!name) {
    message.warning('请输入 server 名称')
    return
  }

  if (addForm.value.type === 'local') {
    const commandParts = addForm.value.command.trim().split(/\s+/)
    if (commandParts.length === 0) {
      message.warning('请输入启动命令')
      return
    }
    const ok = await mcpStore.addServer({
      type: 'local',
      name,
      command: commandParts,
      enabled: addForm.value.enabled,
      environment: {},
      timeout: null
    })
    if (ok) {
      showAddDialog.value = false
      addForm.value.name = ''
      addForm.value.command = 'npx -y @modelcontextprotocol/server-filesystem /tmp'
    }
  } else {
    const url = addForm.value.url.trim()
    if (!url) {
      message.warning('请输入远程 URL')
      return
    }
    const ok = await mcpStore.addServer({
      type: 'remote',
      name,
      url,
      headers: {},
      oauth: null,
      enabled: addForm.value.enabled,
      timeout: null
    })
    if (ok) {
      showAddDialog.value = false
      addForm.value.name = ''
      addForm.value.url = ''
    }
  }
}

onMounted(() => {
  mcpStore.refreshAll()
  mcpStore.startEventSubscription()
})

onUnmounted(() => {
  mcpStore.stopEventSubscription()
})
</script>

<template>
  <div class="mcp-panel">
    <!-- 顶部工具栏 -->
    <div class="mcp-toolbar">
      <NSpace>
        <NButton size="small" @click="handleRefresh">
          <template #icon><RefreshOutline /></template>
          刷新
        </NButton>
        <NButton size="small" @click="handleReload">
          <template #icon><CloudUploadOutline /></template>
          重载配置
        </NButton>
        <NButton size="small" type="primary" @click="showAddDialog = true">
          <template #icon><AddOutline /></template>
          新增
        </NButton>
      </NSpace>
      <NText depth="3" style="font-size: 12px;">
        已连接 {{ mcpStore.connectedCount }} 个 server · 共 {{ mcpStore.totalToolCount }} 个工具
      </NText>
    </div>

    <!-- server 列表 -->
    <NSpin :show="mcpStore.loading">
      <NEmpty v-if="mcpStore.servers.length === 0" description="尚未配置 MCP server" style="padding: 40px 0;" />
      <NList v-else hoverable>
        <NListItem v-for="server in mcpStore.servers" :key="server.name">
          <NThing>
            <template #header>
              <NSpace align="center" :size="8">
                <span>{{ server.name }}</span>
                <NTag :type="statusTagType(server.status)" size="small" round>
                  {{ statusLabel(server.status) }}
                </NTag>
                <NTag size="small" :bordered="false">
                  {{ server.transport }}
                </NTag>
              </NSpace>
            </template>
            <template #description>
              <NText depth="3" style="font-size: 12px;">
                工具数: {{ server.toolCount }}
                <template v-if="server.error"> · 错误: {{ server.error }}</template>
              </NText>
            </template>
            <template #action>
              <NSpace :size="4">
                <NButton size="tiny" @click="handleToggleConnection(server)">
                  {{ server.status === 'connected' ? '断开' : '连接' }}
                </NButton>
                <NButton size="tiny" type="error" ghost @click="handleDelete(server.name)">
                  删除
                </NButton>
              </NSpace>
            </template>
          </NThing>
        </NListItem>
      </NList>
    </NSpin>

    <!-- 工具列表（按 server 分组折叠） -->
    <div v-if="mcpStore.tools.length > 0" class="mcp-tools-section">
      <h3 class="section-title">MCP 工具</h3>
      <NCollapse accordion>
        <NCollapseItem
          v-for="group in mcpStore.tools"
          :key="group.serverName"
          :title="`${group.serverName} (${group.tools.length})`"
          :name="group.serverName"
        >
          <NList size="small" bordered>
            <NListItem v-for="tool in group.tools" :key="tool.name">
              <NThing>
                <template #header>{{ tool.name }}</template>
                <template #description>
                  <NText depth="3" style="font-size: 12px;">{{ tool.description }}</NText>
                </template>
              </NThing>
            </NListItem>
          </NList>
        </NCollapseItem>
      </NCollapse>
    </div>

    <!-- 新增 server 对话框（简化版：用原生 details/summary 替代 NModal，减少组件依赖） -->
    <div v-if="showAddDialog" class="add-dialog-overlay" @click.self="showAddDialog = false">
      <div class="add-dialog">
        <h3>新增 MCP Server</h3>
        <div class="form-row">
          <label>名称：</label>
          <input v-model="addForm.name" placeholder="如：filesystem" />
        </div>
        <div class="form-row">
          <label>类型：</label>
          <select v-model="addForm.type">
            <option value="local">local (stdio)</option>
            <option value="remote">remote (SSE/HTTP)</option>
          </select>
        </div>
        <template v-if="addForm.type === 'local'">
          <div class="form-row">
            <label>命令：</label>
            <input v-model="addForm.command" placeholder="npx -y @modelcontextprotocol/server-filesystem /tmp" />
          </div>
        </template>
        <template v-else>
          <div class="form-row">
            <label>URL：</label>
            <input v-model="addForm.url" placeholder="https://mcp.github.com/sse" />
          </div>
        </template>
        <div class="form-row">
          <label>启用：</label>
          <input type="checkbox" v-model="addForm.enabled" />
        </div>
        <div class="dialog-actions">
          <NButton size="small" @click="showAddDialog = false">取消</NButton>
          <NButton size="small" type="primary" @click="handleAddServer">添加</NButton>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.mcp-panel {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.mcp-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 8px 0;
}

.mcp-tools-section {
  border-top: 1px solid rgba(255, 255, 255, 0.06);
  padding-top: 16px;
}

.section-title {
  margin: 0 0 12px 0;
  font-size: 14px;
  font-weight: 600;
}

.add-dialog-overlay {
  position: fixed;
  top: 0;
  left: 0;
  right: 0;
  bottom: 0;
  background: rgba(0, 0, 0, 0.5);
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 1000;
}

.add-dialog {
  background: #1e1e1e;
  border-radius: 8px;
  padding: 24px;
  min-width: 460px;
  max-width: 600px;
}

.add-dialog h3 {
  margin: 0 0 16px 0;
}

.form-row {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
}

.form-row label {
  width: 60px;
  font-size: 13px;
}

.form-row input,
.form-row select {
  flex: 1;
  padding: 6px 10px;
  background: #2a2a2a;
  border: 1px solid #3a3a3a;
  border-radius: 4px;
  color: #e0e0e0;
  font-size: 13px;
}

.dialog-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 16px;
}
</style>
