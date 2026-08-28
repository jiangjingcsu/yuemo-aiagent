<!--
  应用根组件：Naive UI 主题配置 + 全局 Provider + 路由出口
  - 蓝色系主色调 + 深色默认主题
  - 支持深色/浅色/跟随系统三态切换
-->
<script setup lang="ts">
import { computed, onMounted, onUnmounted } from 'vue'
import {
  NConfigProvider,
  NMessageProvider,
  NDialogProvider,
  NNotificationProvider,
  NLoadingBarProvider,
  darkTheme,
  zhCN,
  dateZhCN,
  type GlobalThemeOverrides,
  type GlobalTheme
} from 'naive-ui'
// 全局注入 hljs，让所有 NCode/NCodeBlock 自动获得语法高亮能力，避免每个使用方重复 import
// ponytail: 用 common 子包（含常用语言），体积远小于全量；如需罕见语言再切 highlight.js 全量
import hljs from 'highlight.js/lib/common'
import AppLayout from '@renderer/components/layout/AppLayout.vue'
import ConnectingScreen from '@renderer/components/layout/ConnectingScreen.vue'
import { useSettingsStore } from '@renderer/stores/settings'

const settingsStore = useSettingsStore()

const isDark = computed(() => settingsStore.resolvedTheme === 'dark')

const theme = computed<GlobalTheme | null>(() => (isDark.value ? darkTheme : null))

/** 蓝色系主色调共享变量 */
const primaryColor = '#3b82f6'
const primaryColorHover = '#2563eb'
const primaryColorPressed = '#1d4ed8'

/** 蓝色系深色主题覆盖 */
const darkThemeOverrides: GlobalThemeOverrides = {
  common: {
    primaryColor,
    primaryColorHover,
    primaryColorPressed,
    primaryColorSuppl: primaryColor,
    borderRadius: '8px',
    borderRadiusSmall: '6px',
    fontFamily: "'Geist', -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif",
    fontFamilyMono: "'JetBrains Mono', 'Fira Code', monospace",
    textColor1: '#e4e4e7',
    textColor2: '#a1a1aa',
    textColor3: '#71717a',
    textColorDisabled: '#52525b',
    bodyColor: '#0a0a0a',
    cardColor: '#111111',
    modalColor: '#111111',
    popoverColor: '#161616',
    borderColor: 'rgba(255, 255, 255, 0.08)',
    dividerColor: 'rgba(255, 255, 255, 0.06)',
    actionColor: '#161616',
    successColor: '#4ade80',
    successColorHover: '#86efac',
    successColorPressed: '#22c55e',
    warningColor: '#fbbf24',
    warningColorHover: '#fcd34d',
    warningColorPressed: '#f59e0b',
    errorColor: '#f87171',
    errorColorHover: '#fca5a5',
    errorColorPressed: '#ef4444',
    infoColor: '#94a3b8',
    infoColorHover: '#cbd5e1',
    infoColorPressed: '#64748b',
    boxShadow1: '0 1px 2px rgba(0, 0, 0, 0.3)',
    boxShadow2: '0 2px 8px rgba(0, 0, 0, 0.4)',
    boxShadow3: '0 4px 16px rgba(0, 0, 0, 0.5)'
  },
  Button: {
    textColorPrimary: '#ffffff',
    textColorHoverPrimary: '#ffffff',
    textColorFocusPrimary: '#ffffff',
    textColorPressedPrimary: '#ffffff',
    colorPrimary: primaryColor,
    colorHoverPrimary: primaryColorHover,
    colorPressedPrimary: primaryColorPressed,
    colorFocusPrimary: primaryColor,
    borderPrimary: '1px solid transparent',
    borderHoverPrimary: '1px solid transparent',
    borderPressedPrimary: '1px solid transparent',
    borderFocusPrimary: '1px solid transparent',
    textColorTertiary: '#a1a1aa',
    textColorHoverTertiary: '#e4e4e7',
    textColorPressedTertiary: '#e4e4e7',
    colorTertiary: 'transparent',
    colorHoverTertiary: 'rgba(255, 255, 255, 0.06)',
    colorPressedTertiary: 'rgba(255, 255, 255, 0.1)',
    borderTertiary: '1px solid transparent',
    borderHoverTertiary: '1px solid transparent',
    borderPressedTertiary: '1px solid transparent',
    borderRadiusMedium: '8px',
    borderRadiusSmall: '6px',
    heightMedium: '34px',
    heightSmall: '28px',
    fontSizeMedium: '13px',
    fontSizeSmall: '12px',
    paddingMedium: '0 14px',
    paddingSmall: '0 10px'
  },
  Input: {
    color: '#161616',
    colorFocus: '#161616',
    colorDisabled: '#0d0d0d',
    border: '1px solid rgba(255, 255, 255, 0.08)',
    borderHover: '1px solid rgba(255, 255, 255, 0.12)',
    borderFocus: `1px solid ${primaryColor}80`,
    caretColor: primaryColor,
    placeholderColor: '#52525b',
    textColor: '#e4e4e7',
    textColorDisabled: '#71717a',
    borderRadius: '8px',
    heightMedium: '34px',
    fontSizeMedium: '13px',
    paddingMedium: '0 12px'
  },
  Select: {
    peers: {
      InternalSelection: {
        textColor: '#e4e4e7',
        textColorDisabled: '#71717a',
        placeholderColor: '#52525b',
        color: '#161616',
        colorDisabled: '#0d0d0d',
        colorActive: '#1c1c1c',
        border: '1px solid rgba(255, 255, 255, 0.08)',
        borderHover: '1px solid rgba(255, 255, 255, 0.12)',
        borderActive: `1px solid ${primaryColor}80`,
        borderRadius: '8px',
        heightMedium: '32px',
        fontSizeMedium: '13px'
      },
      InternalSelectMenu: {
        color: '#161616',
        optionColorPending: 'rgba(255, 255, 255, 0.06)',
        optionColorActive: 'rgba(59, 130, 246, 0.15)',
        optionTextColor: '#e4e4e7',
        optionTextColorActive: primaryColor,
        borderRadius: '8px'
      }
    }
  },
  Menu: {
    itemColorActive: 'rgba(59, 130, 246, 0.12)',
    itemColorActiveHover: 'rgba(59, 130, 246, 0.18)',
    itemColorHover: 'rgba(255, 255, 255, 0.04)',
    itemTextColor: '#a1a1aa',
    itemTextColorHover: '#e4e4e7',
    itemTextColorActive: primaryColor,
    itemTextColorActiveHover: primaryColor,
    itemIconColor: '#71717a',
    itemIconColorHover: '#a1a1aa',
    itemIconColorActive: primaryColor,
    itemIconColorActiveHover: primaryColor,
    itemBorderRadius: '6px',
    itemHeight: '36px',
    fontSize: '13px'
  },
  Tag: {
    borderRadius: '6px',
    closeBorderRadius: '6px',
    heightMedium: '22px',
    fontSizeMedium: '11px'
  },
  Tooltip: {
    borderRadius: '6px',
    padding: '6px 10px',
    fontSize: '12px'
  },
  Modal: {
    borderRadius: '12px',
    boxShadow: '0 8px 32px rgba(0, 0, 0, 0.6)'
  },
  Dialog: {
    borderRadius: '12px',
    padding: '20px 24px'
  },
  Message: {
    borderRadius: '8px',
    minWidth: '280px'
  },
  Notification: {
    borderRadius: '10px'
  },
  Spin: {
    color: primaryColor
  },
  Empty: {
    iconColor: 'rgba(255, 255, 255, 0.15)',
    textColorText: '#52525b',
    textColorDescription: '#71717a',
    fontSizeSmall: '13px'
  },
  Divider: {
    color: 'rgba(255, 255, 255, 0.06)'
  },
  Collapse: {
    titleTextColor: '#a1a1aa',
    titleTextColorHover: '#e4e4e7',
    arrowColor: '#71717a',
    arrowColorHover: '#a1a1aa',
    dividerColor: 'rgba(255, 255, 255, 0.04)'
  }
}

/** 蓝色系浅色主题覆盖 */
const lightThemeOverrides: GlobalThemeOverrides = {
  common: {
    primaryColor,
    primaryColorHover,
    primaryColorPressed,
    primaryColorSuppl: primaryColor,
    borderRadius: '8px',
    borderRadiusSmall: '6px',
    fontFamily: "'Geist', -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif",
    fontFamilyMono: "'JetBrains Mono', 'Fira Code', monospace",
    textColor1: '#1a1a1a',
    textColor2: '#6b7280',
    textColor3: '#9ca3af',
    textColorDisabled: '#d1d5db',
    bodyColor: '#ffffff',
    cardColor: '#ffffff',
    modalColor: '#ffffff',
    popoverColor: '#ffffff',
    borderColor: 'rgba(0, 0, 0, 0.08)',
    dividerColor: 'rgba(0, 0, 0, 0.06)',
    actionColor: '#fafafa',
    successColor: '#22c55e',
    successColorHover: '#16a34a',
    successColorPressed: '#15803d',
    warningColor: '#f59e0b',
    warningColorHover: '#d97706',
    warningColorPressed: '#b45309',
    errorColor: '#ef4444',
    errorColorHover: '#dc2626',
    errorColorPressed: '#b91c1c',
    infoColor: '#6b7280',
    infoColorHover: '#4b5563',
    infoColorPressed: '#374151',
    boxShadow1: '0 1px 2px rgba(0, 0, 0, 0.04)',
    boxShadow2: '0 2px 8px rgba(0, 0, 0, 0.06)',
    boxShadow3: '0 4px 16px rgba(0, 0, 0, 0.08)'
  },
  Button: {
    textColorPrimary: '#ffffff',
    textColorHoverPrimary: '#ffffff',
    textColorFocusPrimary: '#ffffff',
    textColorPressedPrimary: '#ffffff',
    colorPrimary: primaryColor,
    colorHoverPrimary: primaryColorHover,
    colorPressedPrimary: primaryColorPressed,
    colorFocusPrimary: primaryColor,
    borderPrimary: '1px solid transparent',
    borderHoverPrimary: '1px solid transparent',
    borderPressedPrimary: '1px solid transparent',
    borderFocusPrimary: '1px solid transparent',
    textColorTertiary: '#6b7280',
    textColorHoverTertiary: '#1a1a1a',
    textColorPressedTertiary: '#1a1a1a',
    colorTertiary: 'transparent',
    colorHoverTertiary: 'rgba(0, 0, 0, 0.04)',
    colorPressedTertiary: 'rgba(0, 0, 0, 0.08)',
    borderTertiary: '1px solid transparent',
    borderHoverTertiary: '1px solid transparent',
    borderPressedTertiary: '1px solid transparent',
    borderRadiusMedium: '8px',
    borderRadiusSmall: '6px',
    heightMedium: '34px',
    heightSmall: '28px',
    fontSizeMedium: '13px',
    fontSizeSmall: '12px',
    paddingMedium: '0 14px',
    paddingSmall: '0 10px'
  },
  Input: {
    color: '#ffffff',
    colorFocus: '#ffffff',
    colorDisabled: '#fafafa',
    border: '1px solid rgba(0, 0, 0, 0.08)',
    borderHover: '1px solid rgba(0, 0, 0, 0.12)',
    borderFocus: `1px solid ${primaryColor}66`,
    caretColor: primaryColor,
    placeholderColor: '#9ca3af',
    textColor: '#1a1a1a',
    textColorDisabled: '#9ca3af',
    borderRadius: '8px',
    heightMedium: '34px',
    fontSizeMedium: '13px',
    paddingMedium: '0 12px'
  },
  Select: {
    peers: {
      InternalSelection: {
        textColor: '#1a1a1a',
        textColorDisabled: '#9ca3af',
        placeholderColor: '#9ca3af',
        color: '#ffffff',
        colorDisabled: '#fafafa',
        colorActive: '#f0f0f0',
        border: '1px solid rgba(0, 0, 0, 0.08)',
        borderHover: '1px solid rgba(0, 0, 0, 0.12)',
        borderActive: `1px solid ${primaryColor}66`,
        borderRadius: '8px',
        heightMedium: '32px',
        fontSizeMedium: '13px'
      },
      InternalSelectMenu: {
        color: '#ffffff',
        optionColorPending: 'rgba(0, 0, 0, 0.04)',
        optionColorActive: 'rgba(59, 130, 246, 0.08)',
        optionTextColor: '#1a1a1a',
        optionTextColorActive: primaryColor,
        borderRadius: '8px'
      }
    }
  },
  Menu: {
    itemColorActive: 'rgba(59, 130, 246, 0.08)',
    itemColorActiveHover: 'rgba(59, 130, 246, 0.12)',
    itemColorHover: 'rgba(0, 0, 0, 0.04)',
    itemTextColor: '#6b7280',
    itemTextColorHover: '#1a1a1a',
    itemTextColorActive: primaryColor,
    itemTextColorActiveHover: primaryColor,
    itemIconColor: '#9ca3af',
    itemIconColorHover: '#6b7280',
    itemIconColorActive: primaryColor,
    itemIconColorActiveHover: primaryColor,
    itemBorderRadius: '6px',
    itemHeight: '36px',
    fontSize: '13px'
  },
  Tag: {
    borderRadius: '6px',
    closeBorderRadius: '6px',
    heightMedium: '22px',
    fontSizeMedium: '11px'
  },
  Tooltip: {
    borderRadius: '6px',
    padding: '6px 10px',
    fontSize: '12px'
  },
  Modal: {
    borderRadius: '12px',
    boxShadow: '0 8px 32px rgba(0, 0, 0, 0.1)'
  },
  Dialog: {
    borderRadius: '12px',
    padding: '20px 24px'
  },
  Message: {
    borderRadius: '8px',
    minWidth: '280px'
  },
  Notification: {
    borderRadius: '10px'
  },
  Spin: {
    color: primaryColor
  },
  Empty: {
    iconColor: 'rgba(0, 0, 0, 0.1)',
    textColorText: '#9ca3af',
    textColorDescription: '#d1d5db',
    fontSizeSmall: '13px'
  },
  Divider: {
    color: 'rgba(0, 0, 0, 0.06)'
  },
  Collapse: {
    titleTextColor: '#6b7280',
    titleTextColorHover: '#1a1a1a',
    arrowColor: '#9ca3af',
    arrowColorHover: '#6b7280',
    dividerColor: 'rgba(0, 0, 0, 0.04)'
  }
}

const themeOverrides = computed<GlobalThemeOverrides>(() =>
  isDark.value ? darkThemeOverrides : lightThemeOverrides
)

onMounted(() => {
  settingsStore.startHealthCheck()
})

onUnmounted(() => {
  settingsStore.stopHealthCheck()
})
</script>

<template>
  <NConfigProvider
    :theme="theme"
    :theme-overrides="themeOverrides"
    :hljs="hljs"
    :locale="zhCN"
    :date-locale="dateZhCN"
    :breakpoints="{ xs: 0, s: 640, m: 1024, l: 1280, xl: 1536 }"
  >
    <NLoadingBarProvider>
      <NDialogProvider>
        <NNotificationProvider>
          <NMessageProvider>
            <!-- 后端首次连接成功前不渲染 AppLayout，阻止所有依赖后端的初始化 -->
            <ConnectingScreen v-if="!settingsStore.serverReady" />
            <AppLayout v-else />
          </NMessageProvider>
        </NNotificationProvider>
      </NDialogProvider>
    </NLoadingBarProvider>
  </NConfigProvider>
</template>

<style>
html,
body,
#app {
  margin: 0;
  padding: 0;
  height: 100%;
  width: 100%;
  overflow: hidden;
}

#app {
  font-family: 'Geist', -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif;
  -webkit-font-smoothing: antialiased;
  -moz-osx-font-smoothing: grayscale;
  font-feature-settings: 'cv02', 'cv03', 'cv04', 'cv11';
}
</style>
