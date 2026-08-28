// 路由配置：/sessions（默认） / /settings / /about / /tools
// 记忆管理已并入设置页「记忆」tab（/settings），无独立路由
import { createRouter, createWebHashHistory, type RouteRecordRaw } from 'vue-router'

const routes: RouteRecordRaw[] = [
  {
    path: '/',
    redirect: '/sessions'
  },
  {
    path: '/sessions',
    name: 'sessions',
    component: () => import('@renderer/views/SessionView.vue'),
    meta: { title: '会话' }
  },
  {
    path: '/settings',
    name: 'settings',
    component: () => import('@renderer/views/SettingsView.vue'),
    meta: { title: '设置' }
  },
  {
    path: '/about',
    name: 'about',
    component: () => import('@renderer/views/AboutView.vue'),
    meta: { title: '关于' }
  },
  {
    path: '/tools',
    name: 'tools',
    component: () => import('@renderer/views/ToolView.vue'),
    meta: { title: '工具' }
  }
]

export const router = createRouter({
  history: createWebHashHistory(),
  routes
})
