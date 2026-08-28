// Vue 应用入口：注册 Pinia / Router / Naive UI 主题 / 全局样式
import { createApp } from 'vue'
import { createPinia } from 'pinia'
import { router } from '@renderer/router'
import App from '@renderer/App.vue'
import '@renderer/assets/styles/main.css'

const app = createApp(App)
app.use(createPinia())
app.use(router)
app.mount('#app')
