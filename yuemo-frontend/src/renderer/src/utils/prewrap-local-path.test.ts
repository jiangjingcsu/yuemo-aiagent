/**
 * prewrapLocalPaths 本地路径预处理验证。
 *
 * 验证目标：
 * 1. 各类本地路径（Windows 盘符 / file:/// / POSIX 绝对 / 相对路径+行号）转为 yfm: 链接
 * 2. 链接展示文本保留原始路径、href 用 yfm: 协议承载解码后的路径与行号
 * 3. 不误伤：围栏代码块 / 行内代码 / 已有 markdown 链接 / URL / 版本号
 * 4. 边界与多路径场景
 */
import { describe, it, expect } from 'vitest'
import { prewrapLocalPaths, collectLocalPaths } from './prewrap-local-path'

/** 从输出中提取第一个 yfm: 链接的跳转目标（含行号标记），用于断言路径被正确编码 */
function yfmTarget(text: string): string | null {
  const m = /\(yfm:([^)]*)\)/.exec(text)
  if (!m) return null
  return decodeURIComponent(m[1])
}

describe('prewrapLocalPaths', () => {
  it('Windows 绝对路径（反斜杠）转为链接，展示文本保留反斜杠', () => {
    const src =
      '生成于 D:\\anti_workspace\\yuemo-agenttest\\.yuemoagent\\skills\\agnes-image-flash\\output\\tiger-nian.png'
    const out = prewrapLocalPaths(src)
    // label 会把每个 \ 双写为 markdown 转义需要的 \\（渲染后还原为单个 \）
    expect(out).toContain(
      'D:\\\\anti_workspace\\\\yuemo-agenttest\\\\.yuemoagent\\\\skills\\\\agnes-image-flash\\\\output\\\\tiger-nian.png'
    )
    expect(out).toMatch(/\[[^\]]*\]\(yfm:[^)]*\)/)
    // href 载荷仍是单反斜杠路径，点击解码不受影响
    expect(yfmTarget(out)).toBe(
      'D:\\anti_workspace\\yuemo-agenttest\\.yuemoagent\\skills\\agnes-image-flash\\output\\tiger-nian.png'
    )
  })

  it('Windows 绝对路径带行号 path:line', () => {
    const out = prewrapLocalPaths('打开 D:\\src\\App.ts:42 查看')
    expect(yfmTarget(out)).toBe('42|D:\\src\\App.ts')
  })

  it('file:/// 前缀剥离并归一化为本地路径', () => {
    // 有盘符：file:///D:/a.png → D:/a.png
    expect(yfmTarget(prewrapLocalPaths('见 file:///D:/a.png'))).toBe('D:/a.png')
    // 无盘符：file:////tmp/x.png → /tmp/x.png
    expect(yfmTarget(prewrapLocalPaths('见 file:////tmp/x.png'))).toBe('/tmp/x.png')
  })

  it('POSIX 绝对路径', () => {
    expect(yfmTarget(prewrapLocalPaths('读取 /tmp/output/logo.png'))).toBe('/tmp/output/logo.png')
  })

  it('相对路径 + 行号（file_ref 能力保留）', () => {
    const out = prewrapLocalPaths('参见 src/utils/foo.ts:12')
    expect(yfmTarget(out)).toBe('12|src/utils/foo.ts')
  })

  it('回归：相对路径 + 行号 label 不重复拼接（generate.mjs:45 不得变 :45:45）', () => {
    const out = prewrapLocalPaths('报错于 generate.mjs:45 查看')
    // 展示文本恰好一次，href 载荷含正确行号
    expect(out).toContain('[generate.mjs:45](yfm:')
    expect(out).not.toContain(':45:45')
    expect(yfmTarget(out)).toBe('45|generate.mjs')
  })

  it('路径紧贴中文/标点（无空格）也能匹配', () => {
    expect(yfmTarget(prewrapLocalPaths('路径:D:\\a\\b.png'))).toBe('D:\\a\\b.png')
    expect(yfmTarget(prewrapLocalPaths('输出 D:\\a\\b.png：完成'))).toBe('D:\\a\\b.png')
  })

  it('一行多个路径都转换', () => {
    const out = prewrapLocalPaths('a: D:\\1.txt 和 b: /tmp/2.png')
    const targets = [...out.matchAll(/\(yfm:([^)]*)\)/g)]
    expect(decodeURIComponent(targets[0][1])).toBe('D:\\1.txt')
    expect(decodeURIComponent(targets[1][1])).toBe('/tmp/2.png')
  })

  describe('不误伤', () => {
    it('围栏代码块内的路径不转换', () => {
      const src = '```bash\ncp D:\\a.txt /tmp/\n```\n外部 D:\\b.txt'
      const out = prewrapLocalPaths(src)
      // 代码块内原样保留
      expect(out).toContain('cp D:\\a.txt /tmp/')
      // 外部仍转换
      expect(yfmTarget(out)).toBe('D:\\b.txt')
    })

    it('围栏代码块内仅一行绝对文件路径转成链接（LLM 常把输出文件放进 ``` 块）', () => {
      const p =
        'D:\\anti_workspace\\yuemo-agenttest\\.yuemoagent\\skills\\agnes-image-flash\\output\\20260818-201618.png'
      const out = prewrapLocalPaths('**📁 输出文件**\n```\n' + p + '\n```')
      expect(yfmTarget(out)).toBe(p)
      expect(out).not.toContain('```') // 单路径块不再保留围栏
    })

    it('围栏代码块内多行每行都是纯路径 → 逐行转成链接', () => {
      const p1 = 'D:\\a.png'
      const p2 = 'D:\\b.jpg'
      const out = prewrapLocalPaths('```\n' + p1 + '\n' + p2 + '\n```')
      // 每行都转成独立 yfm 链接，且整块不再保留围栏
      expect(out).not.toContain('```')
      const targets = [...out.matchAll(/yfm:([^\s)]+)/g)].map((m) => decodeURIComponent(m[1]))
      expect(targets).toContain(p1)
      expect(targets).toContain(p2)
    })

    it('围栏代码块内多行含命令 → 仍整体保护不逐行转', () => {
      const out = prewrapLocalPaths('```bash\ncd D:\\a\ncp D:\\b.txt /tmp/\n```')
      expect(out).toContain('cd D:\\a')
      expect(out).toContain('cp D:\\b.txt /tmp/')
      expect(out).not.toMatch(/yfm:/)
    })

    it('反引号包住的纯本地路径可转换（LLM 常把路径写成 `...`）', () => {
      const out = prewrapLocalPaths('使用 `` `D:\\a.txt` ``') // 转义避免模板串误判
      void out
      const out2 = prewrapLocalPaths('使用 `D:\\a.txt` 完成')
      expect(yfmTarget(out2)).toBe('D:\\a.txt')
      expect(out2).not.toContain('`D:\\a.txt`')
    })

    it('行内代码非路径内容不转换', () => {
      const out = prewrapLocalPaths('执行 `npm run build` 完成')
      expect(out).toContain('`npm run build`')
      expect(out).not.toMatch(/yfm:/)
    })

    it('行内代码里的比率 /1:1 不转换', () => {
      const out = prewrapLocalPaths('分辨率 `1024 / 1:1` 完成')
      expect(out).toContain('`1024 / 1:1`')
      expect(out).not.toMatch(/yfm:/)
    })

    it('已存在的本地目标链接被改写为 yfm（不嵌套、可点击），其余路径仍转换', () => {
      // file:/// 目标链接原样保留会导致 markdown-it 拒绝 file scheme 退化为纯文本，故改写为 yfm
      const src = '[查看](file:///D:/a.png) 其他 D:\\b.txt'
      const out = prewrapLocalPaths(src)
      expect(yfmTarget(out)).toBe('D:/a.png')
      expect(out).not.toContain('(file:///D:/a.png)')
      // 不含嵌套方括号（仍是合法 markdown 链接）
      expect(out).not.toContain('][')
    })

    it('URL 不误判为本地路径', () => {
      const out = prewrapLocalPaths('访问 https://example.com/x/y.jpg 完成')
      expect(out).not.toMatch(/yfm:/)
    })

    it('版本号不误判', () => {
      const out = prewrapLocalPaths('版本 v1.2.3 发布')
      expect(out).not.toMatch(/yfm:/)
    })

    it('尺寸比率中的裸斜杠不转换（1K / 1:1 中的 /）', () => {
      const out = prewrapLocalPaths('尺寸： 1024×1024（1K / 1:1）')
      expect(out).not.toMatch(/yfm:/)
    })

    it('斜杠分隔中文词不转换（电线/金属/水晶）', () => {
      const out = prewrapLocalPaths('奢华材质（缎面/金属/水晶）')
      expect(out).not.toMatch(/yfm:/)
      expect(out).toContain('缎面/金属/水晶')
    })

    it('markdown 粗体里的斜杠词不转换（**场景/背景**）', () => {
      const out = prewrapLocalPaths('**场景/背景**：现代都市环境')
      expect(out).not.toMatch(/yfm:/)
      expect(out).toContain('**场景/背景**')
    })

    it('标注 markdown 粗体不误判', () => {
      const out = prewrapLocalPaths('这是**重要**说明')
      expect(out).not.toMatch(/yfm:/)
    })

    it('label 内反斜杠双写为 markdown 转义，渲染后可还原为单个 \\（避免 \. 被吞）', () => {
      const out = prewrapLocalPaths('输出 D:\\a\\.b\\c.png 完成')
      expect(out).toContain('D:\\\\a\\\\.b\\\\c.png')
    })
  })

  describe('LLM 包进 []() 语法的本地路径链接（SKILL 指引 file:/// 形式）', () => {
    const realPath =
      'D:\\anti_workspace\\yuemo-agenttest\\.yuemoagent\\skills\\agnes-image-flash\\output\\tiger-nian.png'

    it('盘符目标 [x](D:\\...) 改写为 yfm 链接且路径不损坏', () => {
      const out = prewrapLocalPaths(`查看 [图片](${realPath})`)
      expect(out).toContain('[图片](')
      expect(yfmTarget(out)).toBe(realPath)
    })

    it('file:/// 目标 [x](file:///D:/...) 改写为 yfm 链接（否则 markdown-it 拒绝 file scheme 退化纯文本）', () => {
      const out = prewrapLocalPaths(
        '查看 [tiger-nian.png](file:///D:/anti_workspace/yuemo-agenttest/.yuemoagent/skills/agnes-image-flash/output/tiger-nian.png)'
      )
      expect(yfmTarget(out)).toBe(
        'D:/anti_workspace/yuemo-agenttest/.yuemoagent/skills/agnes-image-flash/output/tiger-nian.png'
      )
    })

    it('远程链接 [x](https://...) 不误改', () => {
      const out = prewrapLocalPaths('见 [官网](https://example.com/a.png)')
      expect(out).not.toMatch(/yfm:/)
      expect(out).toContain('[官网](https://example.com/a.png)')
    })

    it('图片语法 ![alt](本地路径) 不改成链接（保留图片展示语义）', () => {
      const out = prewrapLocalPaths(`![图](${realPath})`)
      expect(out).not.toMatch(/yfm:/)
      expect(out).toContain('![图](')
    })

    it('端到端：file:/// 目标经 prewrap 后 markdown-it 渲染为可点击 .file-link（不再退化纯文本）', () => {
      import('markdown-it').then(({ default: MarkdownIt }) => {
        const md = new MarkdownIt({ html: false, linkify: true })
        md.renderer.rules.link_open = (tokens, idx, options, _env, self) => {
          const t = tokens[idx]
          if (t.attrGet('href')?.startsWith('yfm:')) t.attrSet('class', 'file-link')
          return self.renderToken(tokens, idx, options)
        }
        const out = prewrapLocalPaths(
          '见 [tiger-nian.png](file:///D:/anti_workspace/yuemo-agenttest/.yuemoagent/skills/agnes-image-flash/output/tiger-nian.png)'
        )
        const html = md.render(out)
        expect(html).toContain('class="file-link"')
        expect(html).toMatch(/href="yfm:/)
        // 可展示可见文本，且不再出现整段退化为纯文本的源码
        expect(html).not.toContain('](file:///')
      })
    })

    it('回归：裸文件名（SKILL.md 等）不被 linkify 染成 http url（fuzzyLink:false）', async () => {
      // 复刻 MarkdownView 的渲染链路：linkify 开启但关闭 fuzzyLink（无协议裸域名自动链接），
      // 否则 .md 是真实 TLD 会把 SKILL.md 误判为域名生成 <a href="http://SKILL.md">
      const { default: MarkdownIt } = await import('markdown-it')
      const md = new MarkdownIt({ html: false, linkify: true })
      ;(md.linkify as { set(o: Record<string, unknown>): void }).set({ fuzzyLink: false })
      md.renderer.rules.link_open = (tokens, idx, options, _env, self) => self.renderToken(tokens, idx, options)
      const html = md.render(prewrapLocalPaths('使用 SKILL.md 说明，另见 README.md'))
      expect(html).toContain('SKILL.md')
      expect(html).toContain('README.md')
      expect(html).not.toContain('href="http://')
    })
  })

  describe('存在性过滤（opts.existing：存在才转链接）', () => {
    it('命中 existing 的绝对路径才转链接', () => {
      const out = prewrapLocalPaths('打开 D:\\a.txt 和 D:\\missing.txt', {
        cwd: 'D:\\proj',
        existing: new Set(['D:\\a.txt'])
      })
      expect(yfmTarget(out)).toBe('D:\\a.txt')
      // 未命中（不存在）的保持纯文本，不转链接
      expect(out).toContain('D:\\missing.txt')
      expect((out.match(/yfm:/g) ?? []).length).toBe(1)
    })

    it('existing 为空集合时全部保持纯文本（流式期间行为）', () => {
      const out = prewrapLocalPaths('见 D:\\a.txt 与 D:\\b.txt', {
        cwd: 'D:\\proj',
        existing: new Set()
      })
      expect(out).not.toMatch(/yfm:/)
      expect(out).toContain('D:\\a.txt')
      expect(out).toContain('D:\\b.txt')
    })

    it('相对路径+行号：按 cwd 拼接后命中 existing 才转链接', () => {
      const out = prewrapLocalPaths('参见 src/utils/foo.ts:12', {
        cwd: 'D:\\proj',
        existing: new Set(['D:\\proj/src/utils/foo.ts'])
      })
      expect(yfmTarget(out)).toBe('12|src/utils/foo.ts')
    })

    it('相对路径（无行号，.yuemoagent/...png）：存在才转链接', () => {
      const loc = '.yuemoagent/skills/agnes-image-flash/output/red-stiletto-fashion-ad.png'
      const out = prewrapLocalPaths(`输出 ${loc} 完成`, {
        cwd: 'D:\\anti_workspace\\yuemo-agenttest',
        existing: new Set(['D:\\anti_workspace\\yuemo-agenttest/' + loc])
      })
      expect(yfmTarget(out)).toBe(loc)
    })

    it('相对路径（无行号）：不存在 → 保持纯文本', () => {
      const out = prewrapLocalPaths('输出 .yuemoagent/skills/a/out/x.png 完成', {
        cwd: 'D:\\proj',
        existing: new Set()
      })
      expect(out).not.toMatch(/yfm:/)
      expect(out).toContain('.yuemoagent/skills/a/out/x.png')
    })

    it('相对路径按 cwd 拼接后未命中 → 保持纯文本', () => {
      const out = prewrapLocalPaths('参见 src/utils/foo.ts:12', {
        cwd: 'D:\\proj',
        existing: new Set(['D:\\other/src/utils/foo.ts'])
      })
      expect(out).not.toMatch(/yfm:/)
      expect(out).toContain('src/utils/foo.ts:12')
    })

    it('行内代码里的路径：命中才转链接，未命中保留反引号写法', () => {
      const src = '使用 `D:\\a.txt` 完成'
      expect(
        yfmTarget(
          prewrapLocalPaths(src, { cwd: 'D:\\proj', existing: new Set(['D:\\a.txt']) })
        )
      ).toBe('D:\\a.txt')
      const out2 = prewrapLocalPaths(src, { cwd: 'D:\\proj', existing: new Set() })
      expect(out2).toContain('`D:\\a.txt`')
      expect(out2).not.toMatch(/yfm:/)
    })

    it('已有链接目标未命中 → 不改写，保持原文', () => {
      const out = prewrapLocalPaths('[查看](file:///D:/a.png)', {
        cwd: 'D:\\proj',
        existing: new Set(['D:/b.png'])
      })
      expect(out).not.toMatch(/yfm:/)
      expect(out).toContain('(file:///D:/a.png)')
    })

    it('围栏单行路径：命中才抽成链接，未命中保留围栏', () => {
      const src = '```\nD:\\a.txt\n```'
      expect(
        yfmTarget(
          prewrapLocalPaths(src, { cwd: 'D:\\proj', existing: new Set(['D:\\a.txt']) })
        )
      ).toBe('D:\\a.txt')
      const out2 = prewrapLocalPaths(src, { cwd: 'D:\\proj', existing: new Set() })
      expect(out2).toContain('```')
      expect(out2).not.toMatch(/yfm:/)
    })
  })

  describe('collectLocalPaths（收集待校验的绝对路径）', () => {
    it('收集绝对路径与相对路径(cwd 拼接)，去重', () => {
      const out = collectLocalPaths(
        '见 D:\\a.txt 与 src/utils/foo.ts:12 与 /tmp/logo.png 以及 D:\\a.txt',
        'D:\\proj'
      )
      expect(out).toContain('D:\\a.txt')
      expect(out).toContain('D:\\proj/src/utils/foo.ts')
      expect(out).toContain('/tmp/logo.png')
      // 去重
      expect(out.filter((p) => p === 'D:\\a.txt')).toHaveLength(1)
    })

    it('不收集行内非路径 / URL / 版本号', () => {
      const out = collectLocalPaths(
        '执行 `npm run build` 完成 访问 https://a.com/x.jpg v1.2.3',
        'D:\\proj'
      )
      expect(out).toHaveLength(0)
    })

    it('收集行内代码里与 fenced 单行的路径（与 prewrap 同口径）', () => {
      const out = collectLocalPaths(
        '使用 `D:\\a.txt`\n```\nD:\\b.txt\n```',
        'D:\\proj'
      )
      expect(out).toContain('D:\\a.txt')
      expect(out).toContain('D:\\b.txt')
    })

    it('收集 fenced 多行纯路径块的每一行（与 prewrap 逐行转链接口径一致）', () => {
      const out = collectLocalPaths(
        '```\nD:\\a.txt\nD:\\b.jpg\n```',
        'D:\\proj'
      )
      expect(out).toContain('D:\\a.txt')
      expect(out).toContain('D:\\b.jpg')
    })

    it('收集无行号的相对路径（.yuemoagent/...png）', () => {
      const loc = '.yuemoagent/skills/a/out/red-stiletto-fashion-ad.png'
      const out = collectLocalPaths(`见 ${loc}`, 'D:\\proj')
      expect(out).toContain('D:\\proj/' + loc)
    })
  })

  describe('权威源（knownPaths）兜底', () => {
    const cwd = 'D:\\proj'
    const toolFiles = new Set(['.yuemoagent/skills/out/a.png', 'logs/b.png', 'D:\\proj\\abs\\c.png'])

    it('正文只有文件名（无路径）时按权威源 basename 转成完整路径链接', () => {
      const out = prewrapLocalPaths('输出文件 a.png', {
        cwd,
        existing: new Set(['D:/proj/.yuemoagent/skills/out/a.png']),
        knownPaths: toolFiles
      })
      // label 保持原文件名，href 为权威源相对路径结合 cwd 的绝对路径（桌面端点击直接可用）
      expect(out).toContain('[a.png](yfm:D%3A%5Cproj%2F.yuemoagent%2Fskills%2Fout%2Fa.png)')
    })

    it('权威源相对路径的完整路径命中 cwd 解析（logs/b.png 结合 cwd）', () => {
      const out = prewrapLocalPaths('见 logs/b.png', {
        cwd,
        existing: new Set(['D:\\proj/logs/b.png']),
        knownPaths: toolFiles
      })
      expect(yfmTarget(out)).toBe('D:\\proj/logs/b.png')
    })

    it('多行代码块纯路径列表逐行转链接并保留换行（空行分隔独立成段）', () => {
      const out = prewrapLocalPaths('```\nD:\\a.png\nD:\\b.jpg\n```', {
        cwd,
        existing: new Set(['D:\\a.png', 'D:\\b.jpg']),
        knownPaths: toolFiles
      })
      const yfmCount = (out.match(/yfm:/g) ?? []).length
      expect(yfmCount).toBe(2)
      expect(out).toContain('\n\n') // 空行分隔，每个链接独立成段
      expect(out).not.toContain('```')
    })

    it('反引号包裹的中文文件名（含中文逗号）命中权威源 basename → 转链接且剥离反引号', () => {
      const chineseName = '20260817-150503-美人鱼，画质精美，梦幻海洋背景，细腻光影.png'
      const out = prewrapLocalPaths(`| \`${chineseName}\` | 描述 |`, {
        cwd,
        existing: new Set(['D:/proj/a.png']),
        knownPaths: new Set([`.yuemoagent/skills/out/${chineseName}`])
      })
      // 反引号被剥离，label 保持原文件名，href 为权威源相对路径结合 cwd 的绝对路径
      expect(out).toContain(`[${chineseName}](yfm:D%3A%5Cproj%2F.yuemoagent%2Fskills%2Fout%2F`)
      expect(out).not.toContain('`' + chineseName + '`')
    })

    it('正文里含中文/中文逗号的完整相对路径也能转链接（collect 与 prewrap 口径一致）', () => {
      const chineseName = '20260817-150503-美人鱼，画质精美，梦幻海洋背景，细腻光影.png'
      const full = `.yuemoagent/skills/out/${chineseName}`
      const collected = collectLocalPaths(full, cwd)
      // 含中文逗号的相对路径必须能被收集（存在性校验的前置），否则后续永远无法转链接
      expect(collected.some((p) => p.includes('美人鱼'))).toBe(true)
      const out = prewrapLocalPaths(full, {
        cwd,
        existing: new Set(['D:/proj/a.png']),
        knownPaths: new Set([full])
      })
      expect(out).toContain('yfm:')
      expect(out).toContain(chineseName)
    })
  })
})