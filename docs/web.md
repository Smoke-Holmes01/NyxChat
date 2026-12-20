# 联网与网页阅读

[回到使用说明](../README.md) · [数据与权限](./privacy.md)

## 0.8.18 查看引用

普通 Markdown 文字中的 `[1]` 至 `[30]` 按当前回答本地保存的来源顺序打开详情，超出实际条数的编号会保留为文字。行内代码、代码块和公式网页预览不处理编号。来源表按网址去重。流式事件只有网址、后续消息才提供标题或摘录时，补全原条目，保留已有顺序和编号。

「查看来源」可展开已保存的摘录和网址，单条摘录最多 1200 字符。查看详情、展开和复制链接不会自动访问网页。点「打开原文」后，Android 将网址交给系统浏览器或能打开该网址的应用。请自行核对网址、页面内容与回答的对应关系，尤其是模型自带搜索返回的候选来源。

外部抓取优先读取当前提问里的首个网址，识别中文引号和常见 Markdown 包裹符号，保留成对括号和查询参数。模型自带的读网址模式仍会按正常对话发送上下文，由服务商决定抓取范围。

## 0.8.10 新增服务

| 服务 | 如何使用 | 限制 |
| --- | --- | --- |
| [秘塔](https://metaso.cn/search-api/playground) | 用搜索密钥调用网页搜索或读取 Markdown。 | 只取网页结果，过滤重复链接。 |
| [DeepSeek](https://api-docs.deepseek.com/zh-cn/guides/search/) | 搜索优先取长摘要，Fetch 读取正文。 | 单独配置搜索或抓取密钥，聊天服务商无需切换。 |
| [豆包搜索](https://docs.volcengine.com/docs/networked-search/networked-search?lang=zh) | 用豆包搜索 API Key 请求 web 类型结果，优先取摘要。 | 最多 100 字，超长会提示修改。使用[豆包 Fetch](https://docs.volcengine.com/docs/networked-search/doubao-search-web-analysis-fetch?lang=zh) 需按量后付费密钥。 |
| [Kimi](https://platform.kimi.com/docs/guide/best-practices-for-web-search) | Basic 获取网页摘要，Pro 取相关正文片段，没有片段时使用摘要。Fetch 请求 Markdown。 | 使用开放平台密钥。Pro 片段合并后仍受单条结果长度限制。 |
| TinyFish | [TinySearch](https://docs.tinyfish.ai/tinysearch/tutorial) 用 GET 传提问，结果数在本机截取。[TinyFetch](https://docs.tinyfish.ai/tinyfetch/tutorial) 每次发送一个网址，取返回的页面文本。 | 搜索词出现在请求网址中，避免提交私密内容。 |
| [Grok 联网](https://docs.grok.com/developers/tools/web-search) | 添加同名预设，填入 xAI 密钥，选择支持搜索的模型。 | 使用 Responses 的 web_search。返回的引用见[来源字段说明](https://docs.grok.com/developers/tools/citations)。 |
| [Azure 联网](https://learn.microsoft.com/en-us/azure/foundry/openai/how-to/web-search) | 添加同名预设，填写 https://资源名.openai.azure.com/openai/v1 并手动添加模型，模型 ID 使用实际部署名。 | 使用 Azure OpenAI 的 Responses 联网工具，需相应部署和权限。 |

[微软已停用原 Bing Search API](https://learn.microsoft.com/en-us/lifecycle/announcements/bing-search-api-retirement)。NyxChat 未提供旧接口或其密钥迁移。Azure 联网由所选模型调用，使用前需了解微软的联网数据处理范围。外部搜索与模型搜索独立启用，互不自动切换。

## 既有服务

| 功能 | 服务和请求方式 |
| --- | --- |
| 关键词搜索 | [Tavily](https://docs.tavily.com/documentation/api-reference/endpoint/search)、[Exa](https://exa.ai/docs/reference/search)、[Serper](https://serper.dev/) 和 [Linkup](https://docs.linkup.so/pages/documentation/endpoints/search/reference) 用 JSON POST，[Brave](https://api-dashboard.search.brave.com/app/documentation/web-search/get-started) 用 GET。 |
| 中文搜索 | [智谱](https://docs.bigmodel.cn/api-reference/工具-api/网络搜索) 使用 search_std，[博查](https://bochaai.com/) 请求网页摘要。 |
| 自建搜索 | [SearXNG](https://docs.searxng.org/dev/search_api.html) 请求 q 和 format=json，按本机设置截取结果。 |
| 模型厂商搜索 | [Ollama](https://docs.ollama.com/capabilities/web-search) 与 [Perplexity](https://docs.perplexity.ai/api-reference/search-post) 作为独立搜索服务，无需切换当前聊天模型。 |
| 抓取正文 | [Jina](https://jina.ai/reader/) 用网址前缀并请求 JSON，[Firecrawl](https://docs.firecrawl.dev/api-reference/endpoint/scrape) 请求 Markdown。 |
| 自带工具 | [Responses](https://developers.openai.com/api/docs/guides/tools-web-search) 用 web_search 请求搜索或读取指定页面。[Gemini](https://ai.google.dev/api/generate-content) 使用 googleSearch 或 urlContext。[Claude](https://platform.claude.com/docs/en/agents-and-tools/tool-use/web-search-tool) 使用网页搜索或[抓取](https://platform.claude.com/docs/en/agents-and-tools/tool-use/web-fetch-tool)。 |

搜索和抓取的凭据分开保存。切换服务或完整地址时需要重填或清除原凭据。密钥不进入自定义规则的入参。服务响应中的标题、摘要和链接都属于外部内容。应用不自动打开链接。服务商自己的联网工具由服务商决定访问范围，模型读网址不保证只请求一个页面。

## 验证范围

单元测试检查请求头、请求字段、样例响应、来源去重、链接协议限制、模式选择和原生引用事件。模拟器使用回环服务验证聊天页、联网设置、请求内容隔离、来源存储、失败处理及备份恢复。测试不使用用户密钥。真实模型、第三方搜索质量、限额、计费和各区域可用性需要单独联调。

新适配器通过样例和模拟器回环服务测试，尚未使用线上密钥验证。自定义规则限固定地址的 JSON POST。原生工具返回的来源未实现逐字引用定位。
