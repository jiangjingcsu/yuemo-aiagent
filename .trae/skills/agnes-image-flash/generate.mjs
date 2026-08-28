#!/usr/bin/env node
/**
 * Agnes Image 2.1 Flash 图片生成脚本
 *
 * 职责：
 *  1. 调用 Agnes API（agnes-image-2.1-flash）生成图片，支持文生图与图生图
 *  2. 下载原图并保存到 skill 目录下的 output/ 子目录
 *  3. 当指定 --target-size 时，使用 sharp cover 模式裁剪到目标精确尺寸，原图保留
 *
 * 依赖：
 *  - Node.js >= 18（内置 fetch）
 *  - sharp（全局安装：npm install -g sharp）-- 仅在 --target-size 裁剪时需要
 *  - PowerShell（Windows 自带，用于下载图片 URL）
 */

import { execFileSync } from 'node:child_process';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
import fs from 'node:fs';

// ===== 加载 sharp（仅裁剪时需要，支持本地或全局安装） =====
let sharp = null;
function loadSharp() {
  if (sharp) return sharp;
  const require = createRequire(import.meta.url);
  // 先尝试本地 require
  try {
    sharp = require('sharp');
    return sharp;
  } catch { /* 本地未安装，继续尝试全局 */ }
  // 回退到全局 node_modules
  try {
    const globalRoot = execFileSync('npm', ['root', '-g'], { encoding: 'utf8', shell: true }).trim();
    sharp = require(path.join(globalRoot, 'sharp'));
    return sharp;
  } catch { /* 全局也未安装 */ }
  throw new Error('未能加载 sharp 模块。请先安装：npm install -g sharp');
}

// ===== 配置常量 =====
const API_ENDPOINT = 'https://api.agnes-ai.cn/v1/images/generations';
const MODEL = 'agnes-image-2.1-flash';
// ponytail: API token 占位符，用户可通过环境变量 AGNES_CN_API_KEY 覆盖，或直接修改此处
const API_KEY = process.env.AGNES_CN_API_KEY || 'YOUR_API_KEY_HERE';

// skill 自身目录（脚本所在目录）
const SKILL_DIR = path.dirname(fileURLToPath(import.meta.url));
// 输出目录：skill 目录下的 output/
const OUTPUT_DIR = path.join(SKILL_DIR, 'output');

// 支持的档位与宽高比
const VALID_SIZES = ['1K', '2K', '3K', '4K'];
const VALID_RATIOS = ['1:1', '3:4', '4:3', '16:9', '9:16', '2:3', '3:2', '21:9'];

// 档位 + 宽高比 -> 实际像素（用于裁剪前选择最接近的档位）
const SIZE_TABLE = {
  '1K': { '1:1': [1024, 1024], '3:4': [864, 1152], '4:3': [1152, 864], '16:9': [1312, 736], '9:16': [736, 1312], '2:3': [832, 1248], '3:2': [1248, 832], '21:9': [1568, 672] },
  '2K': { '1:1': [2048, 2048], '3:4': [1728, 2304], '4:3': [2304, 1728], '16:9': [2624, 1472], '9:16': [1472, 2624], '2:3': [1664, 2496], '3:2': [2496, 1664], '21:9': [3136, 1344] },
  '3K': { '1:1': [3072, 3072], '3:4': [2592, 3456], '4:3': [3456, 2592], '16:9': [3936, 2208], '9:16': [2208, 3936], '2:3': [2496, 3744], '3:2': [3744, 2496], '21:9': [4704, 2016] },
  '4K': { '1:1': [4096, 4096], '3:4': [3456, 4608], '4:3': [4608, 3456], '16:9': [5248, 2944], '9:16': [2944, 5248], '2:3': [3328, 4992], '3:2': [4992, 3328], '21:9': [6272, 2688] }
};

// ===== 参数解析 =====
function parseArgs() {
  const args = process.argv.slice(2);
  const opts = {
    prompt: '',
    size: '1K',
    ratio: '1:1',
    targetSize: null, // 'WxH' 字符串
    image: null,      // 本地路径或 URL
    outputName: null, // 自定义文件名前缀
  };
  for (let i = 0; i < args.length; i++) {
    const a = args[i];
    switch (a) {
      case '--prompt': case '-p': opts.prompt = args[++i] ?? ''; break;
      case '--size': case '-s': opts.size = args[++i] ?? ''; break;
      case '--ratio': case '-r': opts.ratio = args[++i] ?? ''; break;
      case '--target-size': case '-t': opts.targetSize = args[++i] ?? ''; break;
      case '--image': case '-i': opts.image = args[++i] ?? ''; break;
      case '--output-name': case '-o': opts.outputName = args[++i] ?? ''; break;
      case '--help': case '-h': printHelp(); process.exit(0);
      case '--self-test': runSelfTest(); process.exit(0);
      default:
        if (!opts.prompt && !a.startsWith('-')) opts.prompt = a;
        break;
    }
  }
  return opts;
}

function printHelp() {
  console.log(`
用法: node generate.mjs [选项] "<提示词>"

必填:
  --prompt, -p "<文本>"      图像生成提示词（也可作为第一个位置参数）

可选:
  --size, -s <档位>          1K | 2K | 3K | 4K        默认: 1K
  --ratio, -r <宽高比>       1:1 | 3:4 | 4:3 | 16:9 | 9:16 | 2:3 | 3:2 | 21:9   默认: 1:1
  --target-size, -t <WxH>    目标精确尺寸（如 800x600），提供时启用裁剪流程
  --image, -i <路径或URL>    图生图模式的参考图
  --output-name, -o <名称>   自定义输出文件名前缀（不含扩展名）
  --help, -h                 显示帮助

环境变量:
  AGNES_CN_API_KEY           Agnes API 密钥（未设置时使用脚本内占位符）

示例:
  node generate.mjs -p "赛博朋克城市夜景"
  node generate.mjs -p "产品宣传图" -s 2K -r 16:9
  node generate.mjs -p "博客封面" -t 800x600
  node generate.mjs -p "把背景换成蓝色" -i ./input.png
`);
}

// ===== 工具函数 =====
// 生成时间戳前缀：YYYYMMDD-HHMMSS
function timestamp() {
  const d = new Date();
  const pad = (n) => String(n).padStart(2, '0');
  return `${d.getFullYear()}${pad(d.getMonth() + 1)}${pad(d.getDate())}-${pad(d.getHours())}${pad(d.getMinutes())}${pad(d.getSeconds())}`;
}

// 从 prompt 生成文件名安全的摘要
function promptSlug(prompt, maxLen = 20) {
  const s = prompt.trim().replace(/[\\/:*?"<>|\s]+/g, '-').replace(/^-+|-+$/g, '');
  return s.slice(0, maxLen) || 'image';
}

// 验证档位与宽高比
function validateSizeRatio(size, ratio) {
  if (!VALID_SIZES.includes(size)) {
    throw new Error(`不支持的 size: ${size}，支持值: ${VALID_SIZES.join(', ')}`);
  }
  if (!VALID_RATIOS.includes(ratio)) {
    throw new Error(`不支持的 ratio: ${ratio}，支持值: ${VALID_RATIOS.join(', ')}`);
  }
}

// 解析 targetSize 字符串 '800x600' -> [800, 600]
function parseTargetSize(s) {
  const m = /^(\d+)x(\d+)$/i.exec(s.trim());
  if (!m) throw new Error(`--target-size 格式错误: ${s}，应为 WxH，如 800x600`);
  return [parseInt(m[1], 10), parseInt(m[2], 10)];
}

// 根据目标尺寸挑选最接近的档位与宽高比
// ponytail: 简单启发式--比例差权重高，面积不足重罚，多余面积轻罚
//           天花板：仅遍历 32 种组合（O(1)），无需复杂优化
function pickSizeForTarget(targetW, targetH) {
  let best = { size: '1K', ratio: '1:1', score: Infinity };
  for (const sz of VALID_SIZES) {
    for (const r of VALID_RATIOS) {
      const [w, h] = SIZE_TABLE[sz][r];
      const ratioDiff = Math.abs(w / h - targetW / targetH);
      const areaOk = w >= targetW && h >= targetH;
      let score = ratioDiff * 100;            // 比例差越大越差
      if (!areaOk) score += 50;               // 面积不足要重罚（cover 会丢失内容）
      else score += (w * h - targetW * targetH) / 100000; // 多余面积轻罚（避免无谓放大）
      if (score < best.score) best = { size: sz, ratio: r, score };
    }
  }
  return best;
}

// 本地文件 -> Data URI (Base64)
function fileToDataUri(filePath) {
  const buf = fs.readFileSync(filePath);
  const ext = path.extname(filePath).toLowerCase();
  const mime = { '.png': 'image/png', '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.webp': 'image/webp', '.gif': 'image/gif' }[ext] || 'image/png';
  return `data:${mime};base64,${buf.toString('base64')}`;
}

// 判断字符串是否为 http(s) URL
function isUrl(s) {
  try {
    const u = new URL(s);
    return u.protocol === 'http:' || u.protocol === 'https:';
  } catch {
    return false;
  }
}

// 下载 URL 到本地文件（Windows 用 PowerShell 的 Invoke-WebRequest）
// ponytail: 用 PowerShell 而非 curl，Windows 自带零依赖
function downloadToFile(url, dest) {
  const psCmd = `Invoke-WebRequest -Uri '${url}' -OutFile '${dest}' -UseBasicParsing`;
  const r = execFileSync('powershell', ['-NoProfile', '-Command', psCmd], { encoding: 'utf8', stdio: ['ignore', 'ignore', 'pipe'] });
  if (!fs.existsSync(dest)) {
    throw new Error(`下载失败：文件未生成 ${dest}`);
  }
}

// ===== 调用 Agnes API =====
async function callAgnes({ prompt, size, ratio, image }) {
  const body = {
    model: MODEL,
    prompt,
    size,
    ratio,
    extra_body: { response_format: 'url' },
  };
  if (image) {
    // 图生图：image 为顶层参数，值为图像数组（支持 URL 或 Data URI Base64）
    body.image = [image];
  }
  const res = await fetch(API_ENDPOINT, {
    method: 'POST',
    headers: {
      'Authorization': `Bearer ${API_KEY}`,
      'Content-Type': 'application/json',
    },
    body: JSON.stringify(body),
  });
  if (!res.ok) {
    const txt = await res.text();
    throw new Error(`API 调用失败 [${res.status}]: ${txt}`);
  }
  const json = await res.json();
  const item = json.data && json.data[0];
  if (!item || !item.url) {
    throw new Error(`API 返回异常: ${JSON.stringify(json)}`);
  }
  return item.url;
}

// ===== 自检（验证非平凡的档位启发式与参数解析） =====
// ponytail: 仅验证逻辑一坏就会报错的纯函数，无外部依赖
function runSelfTest() {
  const assert = (cond, msg) => {
    if (!cond) { console.error(`[自检失败] ${msg}`); process.exit(1); }
  };

  // parseTargetSize
  assert(JSON.stringify(parseTargetSize('800x600')) === '[800,600]', 'parseTargetSize 800x600');
  assert(JSON.stringify(parseTargetSize('1920x1080')) === '[1920,1080]', 'parseTargetSize 1920x1080');
  try { parseTargetSize('abc'); assert(false, 'parseTargetSize 应拒绝非法输入'); } catch { /* 预期 */ }

  // pickSizeForTarget -- 比例完美匹配时应选对应宽高比
  let p = pickSizeForTarget(800, 600);      // 4:3
  assert(p.ratio === '4:3', `800x600 应选 4:3，实际 ${p.ratio}`);
  p = pickSizeForTarget(1920, 1080);        // 16:9
  assert(p.ratio === '16:9', `1920x1080 应选 16:9，实际 ${p.ratio}`);
  p = pickSizeForTarget(1080, 1920);        // 9:16
  assert(p.ratio === '9:16', `1080x1920 应选 9:16，实际 ${p.ratio}`);
  p = pickSizeForTarget(500, 500);          // 1:1
  assert(p.ratio === '1:1', `500x500 应选 1:1，实际 ${p.ratio}`);

  // 面积必须足够（>= 目标），避免 cover 丢失内容
  p = pickSizeForTarget(3000, 3000);        // 需要 >= 3000x3000 -> 至少 3K + 1:1 (3072x3072) 或 4K
  const [w, h] = SIZE_TABLE[p.size][p.ratio];
  assert(w >= 3000 && h >= 3000, `3000x3000 选 ${p.size}/${p.ratio} (${w}x${h}) 面积不足`);

  console.log('[自检通过] parseTargetSize / pickSizeForTarget 逻辑正常');
}

// ===== 主流程 =====
async function main() {
  const opts = parseArgs();
  if (!opts.prompt) {
    printHelp();
    process.exit(1);
  }
  if (API_KEY === 'YOUR_API_KEY_HERE') {
    console.error('[错误] 未设置 API key。请在环境变量 AGNES_CN_API_KEY 中配置，或修改脚本顶部的占位符 YOUR_API_KEY_HERE。');
    process.exit(1);
  }

  // 准备参考图（图生图）
  let imageInput = null;
  if (opts.image) {
    if (isUrl(opts.image)) {
      imageInput = opts.image;
    } else if (fs.existsSync(opts.image)) {
      imageInput = fileToDataUri(opts.image);
      console.log(`[信息] 已读取本地参考图: ${opts.image}`);
    } else {
      throw new Error(`参考图既不是 URL 也不是有效本地路径: ${opts.image}`);
    }
  }

  // 决定档位与宽高比
  let size = opts.size;
  let ratio = opts.ratio;
  let target = null;
  if (opts.targetSize) {
    target = parseTargetSize(opts.targetSize);
    const picked = pickSizeForTarget(target[0], target[1]);
    size = picked.size;
    ratio = picked.ratio;
    console.log(`[信息] 目标尺寸 ${target[0]}x${target[1]} -> 自动选择档位 ${size} + 宽高比 ${ratio}`);
  }
  validateSizeRatio(size, ratio);

  // 准备输出目录
  fs.mkdirSync(OUTPUT_DIR, { recursive: true });
  const ts = timestamp();
  const slug = promptSlug(opts.prompt);
  const baseName = opts.outputName || `${ts}-${slug}`;
  const originalPath = path.join(OUTPUT_DIR, `${baseName}.png`);

  // 调用 API
  console.log(`[信息] 调用 Agnes API 生成图片...`);
  console.log(`       模型: ${MODEL}`);
  console.log(`       提示词: ${opts.prompt}`);
  console.log(`       尺寸: ${size} / ${ratio}`);
  console.log(`       模式: ${imageInput ? '图生图 (image-to-image)' : '文生图 (text-to-image)'}`);
  const imageUrl = await callAgnes({ prompt: opts.prompt, size, ratio, image: imageInput });

  // 下载原图
  console.log(`[信息] 下载原图 -> ${originalPath}`);
  downloadToFile(imageUrl, originalPath);

  // 裁剪到目标尺寸（如指定）
  let croppedPath = null;
  if (target) {
    croppedPath = path.join(OUTPUT_DIR, `${baseName}-${target[0]}x${target[1]}.png`);
    console.log(`[信息] 裁剪到 ${target[0]}x${target[1]}（cover 模式）-> ${croppedPath}`);
    const sharpLib = loadSharp();
    await sharpLib(originalPath)
      .resize(target[0], target[1], { fit: 'cover', position: 'center' })
      .png()
      .toFile(croppedPath);
  }

  // 输出结果 JSON
  const result = {
    success: true,
    original: originalPath,
    cropped: croppedPath,
    prompt: opts.prompt,
    size,
    ratio,
    targetSize: target ? `${target[0]}x${target[1]}` : null,
    mode: imageInput ? 'image-to-image' : 'text-to-image',
  };
  console.log('\n[完成]');
  console.log(JSON.stringify(result, null, 2));
}

main().catch((err) => {
  console.error(`[失败] ${err.message}`);
  process.exit(1);
});
