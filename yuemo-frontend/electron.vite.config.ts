import { resolve } from 'path'
import { existsSync, mkdirSync, readdirSync, copyFileSync, createReadStream } from 'fs'
import { defineConfig, externalizeDepsPlugin } from 'electron-vite'
import vue from '@vitejs/plugin-vue'
import type { Plugin } from 'vite'

// onnxruntime-web 的 wasm 后端文件所在目录（node-linker=isolated 下包位于 .pnpm 内）
const ORT_WASM_SRC = resolve(
  __dirname,
  'node_modules/.pnpm/onnxruntime-web@1.27.0/node_modules/onnxruntime-web/dist'
)

// @ricky0123/vad-web 的静态资源所在目录（silero ONNX 模型 + AudioWorklet 处理器）
// 这些文件必须按原始内容被浏览器加载：模型走 fetch→arrayBuffer→ONNX 解析，
// worklet 走 audioContext.audioWorklet.addModule(url)。默认 baseAssetPath="./" 会让
// Vite SPA fallback 返回 index.html，HTML 被当 protobuf 解析 → "protobuf parsing failed"。
const VAD_ASSETS_SRC = resolve(
  __dirname,
  'node_modules/.pnpm/@ricky0123+vad-web@0.0.30/node_modules/@ricky0123/vad-web/dist'
)
/** 需要本地化的 vad-web 资源文件名（dev 中间件按需返回，build 时整体复制） */
const VAD_ASSET_FILES = [
  'silero_vad_legacy.onnx', // 默认 legacy 模型（MicVAD 默认 model="legacy"）
  'silero_vad_v5.onnx', // v5 模型（备选，切换 model="v5" 时用）
  'vad.worklet.bundle.min.js' // AudioWorklet 处理器（addModule 加载）
]

/**
 * 提供 onnxruntime-web 的 wasm 后端文件（.mjs loader + .wasm 二进制）。
 *
 * 背景：VAD（@ricky0123/vad-web）依赖 onnxruntime-web，运行时会动态 import() 本目录下的
 * `ort-wasm-simd-threaded.mjs` loader，再由 loader 拉取同名 .wasm。这两类文件必须能按**原始
 * 内容**被浏览器加载：
 *   - 不能放 public/：Vite 会把 public 下文件视为静态资源，作为模块动态 import 会报
 *     "should not be imported from source code" 500。
 *   - 不能依赖 vite-plugin-static-copy：其 dev 中间件在 electron-vite 场景下不可靠。
 * 因此这里自定义一个中间件插件：
 *   - dev：configureServer 挂一个 /ort-wasm 中间件，直接流式返回 node_modules/dist 里的原始文件
 *     （绕过 Vite 转换管线，也不受 SPA fallback 覆盖）。
 *   - build：closeBundle 时把 wasm 文件复制到 out/renderer/ort-wasm/，随打包产物一起分发。
 */
function serveOrtWasm(): Plugin {
  return {
    name: 'yuemo-serve-ort-wasm',
    configureServer(server) {
      server.middlewares.use('/ort-wasm', (req, res, next) => {
        const name = (req.url ?? '').split('?')[0].replace(/^\/+/, '')
        if (!name) return next()
        const file = resolve(ORT_WASM_SRC, name)
        if (!file.startsWith(ORT_WASM_SRC) || !existsSync(file)) return next()
        res.setHeader(
          'Content-Type',
          name.endsWith('.wasm') ? 'application/wasm' : 'text/javascript'
        )
        res.setHeader('Cache-Control', 'no-cache')
        createReadStream(file).pipe(res)
      })
    },
    closeBundle() {
      const dest = resolve(__dirname, 'out/renderer/ort-wasm')
      mkdirSync(dest, { recursive: true })
      for (const f of readdirSync(ORT_WASM_SRC)) {
        if (f.startsWith('ort-wasm-')) copyFileSync(resolve(ORT_WASM_SRC, f), resolve(dest, f))
      }
    }
  }
}

/**
 * 提供 @ricky0123/vad-web 的静态资源（silero ONNX 模型 + AudioWorklet 处理器）。
 *
 * 背景：vad-web 的 MicVAD 默认 baseAssetPath="./"，运行时按 baseAssetPath + 文件名拼 URL
 * 加载模型和 worklet。Electron 渲染进程下 "./" 解析到页面 URL 根，Vite dev server 无此文件
 * 会走 SPA fallback 返回 index.html，HTML 被当 ONNX protobuf 解析 → "protobuf parsing failed"。
 * 与 serveOrtWasm 同思路：dev 挂中间件绕过 Vite 转换管线返回原始文件，build 复制到 out/renderer/
 * 随打包产物分发，运行时经 MicVAD baseAssetPath 重定向到本地，零网络依赖。
 */
function serveVadAssets(): Plugin {
  return {
    name: 'yuemo-serve-vad-assets',
    configureServer(server) {
      server.middlewares.use('/vad-assets', (req, res, next) => {
        const name = (req.url ?? '').split('?')[0].replace(/^\/+/, '')
        if (!name || !VAD_ASSET_FILES.includes(name)) return next()
        const file = resolve(VAD_ASSETS_SRC, name)
        if (!file.startsWith(VAD_ASSETS_SRC) || !existsSync(file)) return next()
        res.setHeader(
          'Content-Type',
          name.endsWith('.onnx')
            ? 'application/octet-stream'
            : name.endsWith('.wasm')
              ? 'application/wasm'
              : 'text/javascript'
        )
        res.setHeader('Cache-Control', 'no-cache')
        createReadStream(file).pipe(res)
      })
    },
    closeBundle() {
      const dest = resolve(__dirname, 'out/renderer/vad-assets')
      mkdirSync(dest, { recursive: true })
      for (const f of VAD_ASSET_FILES) {
        copyFileSync(resolve(VAD_ASSETS_SRC, f), resolve(dest, f))
      }
    }
  }
}

// Electron + Vue3 三段式构建配置（main / preload / renderer）
// 桌面端本地部署：前端直接请求 http://127.0.0.1:8080 后端（后端已全局放开 CORS），
// DEV/PROD 网络路径完全一致，无需 Vite 代理。打包时 base 用相对路径，适配 file:// 加载。
export default defineConfig({
  main: {
    plugins: [externalizeDepsPlugin()],
    build: {
      rollupOptions: {
        input: { index: resolve(__dirname, 'src/main/index.ts') }
      }
    }
  },
  preload: {
    plugins: [externalizeDepsPlugin()],
    build: {
      rollupOptions: {
        input: { index: resolve(__dirname, 'src/preload/index.ts') }
      }
    }
  },
  renderer: {
    root: resolve(__dirname, 'src/renderer'),
    base: './',
    resolve: {
      alias: {
        '@renderer': resolve(__dirname, 'src/renderer/src'),
        '@shared': resolve(__dirname, 'src/shared')
      }
    },
    server: {
      port: 5173
    },
    // Shiki 高亮 Web Worker：主 bundle 是 iife（file:// 加载），Worker 需独立代码分割
    // （shiki 内部对语言/引擎做动态 import），必须用 es 格式，否则 rollup 报
    // "UMD and IIFE output formats are not supported for code-splitting builds"。
    worker: {
      format: 'es'
    },
    // ponytail: @ricky0123/vad-web 是 CJS-only 包，Vite dev 会自动预打包它（esbuild 转为 ESM），
    // 并递归内联其 require 的 onnxruntime-web/wasm 子路径（CJS ort.wasm.min.js，不含 wasm 二进制）。
    // 不能 exclude onnxruntime-web：exclude 会阻止内联，保留为运行时 external require，浏览器抛
    // "Dynamic require of onnxruntime-web/wasm is not supported"。onnx 的 wasm 二进制不在预打包
    // chunk 内，仍由 serveOrtWasm 插件从 /ort-wasm/ 提供，运行时经 onnxWASMBasePath 重定向加载。
    build: {
      rollupOptions: {
        input: { index: resolve(__dirname, 'src/renderer/index.html') }
      }
    },
    plugins: [vue(), serveOrtWasm(), serveVadAssets()]
  }
})