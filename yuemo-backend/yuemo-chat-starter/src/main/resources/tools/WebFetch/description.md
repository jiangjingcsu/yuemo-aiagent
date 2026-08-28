抓取指定 URL 的网页内容，转为 markdown/text/html 格式返回。适用于已知 URL、需要获取网页全文内容的场景。

## 何时使用

- **读取网页全文**：WebSearch 找到候选 URL 后，用本工具抓取全文深入阅读。
- **查阅在线文档**：直接抓取官方文档、API 参考、技术博客的完整内容。
- **获取文章正文**：抓取新闻、博客、教程的正文内容（自动去除导航、广告等无关元素）。
- **查看 GitHub README**：抓取仓库主页的 README 内容。
- **读取 JSON API 响应**：抓取返回 JSON 的 API 端点内容。

## 何时不要使用

- **搜索信息**：不知道 URL 时用 WebSearch 工具，不要猜测 URL。
- **项目内文件读取**：用 Read 工具，WebFetch 只抓互联网网页。
- **执行 HTTP API 调用**：WebFetch 是 GET 抓取，不支持 POST/PUT 等方法，不支持自定义请求体。需要复杂 HTTP 调用时用 Bash + curl。
- **需要登录的页面**：WebFetch 不携带认证信息，无法抓取需要登录的页面。

## 关键约束

- **URL 必须完整**：必须包含 `http://` 或 `https://` 协议前缀。
- **响应体限制**：默认最大 5MB（由 `yuemo.tools.web.fetch.max-bytes` 配置），超出会截断并提示。
- **超时**：默认 30 秒（由 `yuemo.tools.web.fetch.timeout-ms` 配置）。
- **自动跟随重定向**：3xx 重定向会自动跟随。
- **HTML→Markdown 转换**：format=markdown 时，用 Jsoup 解析 HTML 并转为 Markdown，自动移除 script/style/nav/footer 等无关标签。复杂页面（表格、嵌套列表等）转换可能不完美。
- **format=text**：提取纯文本，去除所有 HTML 标签，保留文本内容。
- **format=html**：返回原始 HTML（已截断到 maxBytes），不做任何转换。
- **反爬限制**：部分网站可能返回 403 或要求验证码，WebFetch 使用浏览器 User-Agent（模拟常规浏览器请求），仍无法绕过强反爬。

## 内容过滤（filter 参数，可选）

抓长页面时，默认把全量内容返回可能浪费大量 token。可传 `filter` 参数在进入上下文前先"瘦身"：

- **filter=pruning**：启发式剪枝（零 LLM），按文本密度/链接密度/标签权重剪掉导航、广告、推荐位、评论区等噪声容器，只保留正文。适合"页面噪声大"的场景。
- **filter=bm25**：按 `query` 相关性过滤，只保留与查询主题相关的段落。适合"长文档/官方文档只想取某主题内容"的场景（如抓 docs 站点只看某个 API 说明）。
- **query**：配合 `filter=bm25` 使用，用自然语言描述关心的主题；不传时自动用页面标题/描述兜底。

过滤生效时，返回内容首行会带 `> 内容已按 xxx 策略过滤（raw X → fit Y 字符）` 标记，表示这是过滤后的结果而非页面全文。

## 使用流程

1. 确认目标 URL（来自 WebSearch 结果、用户提供、或文档链接）。
2. 选择输出格式：大多数场景用 markdown（默认），需要纯文本用 text，需要原始 HTML 用 html。
3. （可选）页面噪声大用 filter=pruning；长文档按主题取内容用 filter=bm25 + query。
4. 调用 WebFetch 抓取内容。
5. 阅读返回的内容，提取关键信息。
6. 如内容过长被截断，可调整策略（如改用 bm25 + query 只取相关段落，或用 Grep 搜索特定关键词）。

## 与 WebSearch 的关系

- **WebSearch = 发现**：不知道 URL 时，用搜索找到候选 URL。
- **WebFetch = 取回**：已知 URL 时，用抓取获取全文内容。
- 典型流程：WebSearch 找候选 → WebFetch 取全文 → 综合回答。
