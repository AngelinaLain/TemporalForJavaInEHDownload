# 漫画内容理解 V1 / V2 / V3 / V4 · #16

## 内网 Image AI 运行设置

管理员可在「AI 设置 → 内网 Image AI」读取并应用 1.6 及以上版本的设备和模型配置。浏览器只访问 GalleryImport 的 /api/comic-content/runtime，内网服务地址和密钥仍由部署端维护。配置影响整台节点，运行任务期间暂不可更改。修改保存至 Image AI 模型卷，刷新状态可看到当前实际设备及 GPU 内存占用。

- CoSMo 默认自动选择 GPU，支持 GPU、CPU、批量、空闲释放和失败回退。设备或批量改变后重新计算分类，GPU 回退结果不写入 GPU 分类缓存。关闭分类只影响 V4 旁路对照。
- DINOv2、CLIP 及通用图像分类共享设备。更换模型或精度可能使向量版本变化，旧证据仍保留。候选权重由 Image AI 服务器的 /models/choices 提供。
- 在 V4.6 之前，对于启用了 llama.cpp 预设路由的 Image AI 1.7+，在「剧情摘要与画面描述」选择 Qwen3-VL 权重和 GPU 或 CPU。两项任务共用所选模型。Radeon 节点默认使用 Vulkan 加速的 Q4_K_M，Q8_0 会占用更多共享内存。切换期间先加载并检查视觉能力，页面显示服务器报告的载入状态。模型和设备都参与证据版本标识，切换不会批量重算库存。
- 未启用路由的旧节点仍可选择端点公布的独立模型。检索向量、CoSMo 和 OCR 不随剧情模型一起切换。

## V4.7 人物方向核验、证据分层与批量评测

- Image AI 宣告 v4.7 和 roles-2 时启用新协议。分别选择视觉、剧情、核验模型。建议核验选择独立的官方 8B 预设。同权重的 CPU 和 GPU 预设视为自评。旧服务继续使用原版本，旧草稿不会自动重算。
- 优先用同页 OCR 对齐人物、动作和对象，分开记录明确冲突与证据不足。只由画面支持的动作标为参考，不用于修复冲突、正文支持度和剧情向量。称呼和明确别名按篇归并，组织独立标注。同篇四页内用 DINOv2 头肩特征与外观描述匹配，不可用时回退灰度，歧义时不连接，不据此确定姓名。
- 整本独立检查按断言支持度 30、成稿逐句支持度 45、事件覆盖 25 计分，受模型审校和异常项限制。段落对照按事实 40、人物 15、遗漏 15、串篇与噪声 10、引用覆盖 20 计分。字词重合不加分。自评上限 69，重复或证据不足上限 59，事实或人物冲突上限 39，方向反转上限 29。无有效审校不评分。参考分不能当作准确率。
- 管理员在「AI 设置 → 内网 Image AI → 批量模型评测」输入每行一组 GID 和起始页，选择 2 至 3 个候选。每组冻结 5 页范围内的已纳入正文证据及摘要指纹。复用只读取冻结内容，核验模型按新批次创建时的配置固定。评测排在整本分析之后，取消只影响未开始项，执行中断超过 15 分钟标为失败。
- 管理员 API 前缀为 /api/comic-content/runtime/benchmarks。POST 创建批次，字段为 label、models 和 targets（gid、page）或 reuse（历史批次 ID）。GET 分页列出批次，GET /{id} 获取明细，POST /{id}/cancel 取消等待项，POST /{id}/review/{trial} 写入 rating 和 note。原单次接口也保存结果。V36 表保留证据、模型版本、生成尝试原文、耗时、核验和人工评价，导出 JSON 含原文，请按库存权限保管。评测不会更新草稿、搜索或生产模型。

## V4.6 独立模型、对照评估与权重库（旧版流程）

- 在「AI 设置 → 内网 Image AI」分别设置画面、剧情及核验预设。核验留空跟随剧情，视觉选择必须带投影。先生成所有分段再集中核验，减少共享显存节点的重复装载。逐条核验和整体审校使用核验版本，缓存隔离于 V4.5。对照用的模型不会覆盖已应用的配置。
- 管理员通过 POST /api/comic-content/runtime/compare 提交 gid、page、model。每次取当前 V4 任务从 page 开始的五页内已纳入正文的 OCR 和画面描述，排除存疑、框外文字和外观签名。页面上按顺序调用 2 至 3 次，后续请求带第一轮的 fingerprint 和 judge，如材料或核验模型变化则停止。结果保存在当前页面，可导出 JSON。旧任务无需重新分析，只要存在已保存的 V4 证据即可。
- 同一段落的参考分分配为事实 30、人物 15、无遗漏 15、无串篇或噪声等问题 10、字词重合 20、无高重复 10。缺少审校或疑似回避时不评分。仅供相同证据下人工比较，不代表全书准确率。应在多本、多段对比事实错误、遗漏和显式拒答后再决定是否更换生产模型。避免让候选模型兼任核验。
- 管理员通过 POST /api/comic-content/runtime/models/upload 分片转发至固定节点。浏览器增量计算 SHA-256，每次最多 3 MiB 原始数据。begin、chunk、finish、cancel 使用同一组 name、size 和 sha256，续传通过 begin 获取 offset。finish 只允许在队列空闲时完成。节点需启用 Image AI 的模型库挂载；仅接收可信的单文件文本 GGUF，视觉投影仍需成对部署。上传后按需启用，不自动切换。
- 评测和上传接口均通过内部凭证代理，节点密钥不会发送到浏览器。代理需要允许 6 MiB 请求和 720 秒评测超时。设备选择以节点列出的预设为准，GPU 层数小于模型总层数时其余部分由 CPU 运行。

## V4.5 事件、跨页线索与成稿检查

选择 V4 重新分析。当内网 Image AI 同时声明 narrativeVersion=v4.5 和 claimVersion=claims-1 时启用。历史结果保持原样。分段和整本缓存按版本隔离。OCR 继续复用原页缓存和人工修订，视觉关键页首次使用 tracks 会重新取证。

- 逐页读取本次纳入正文的可信 OCR，抽取称呼、别名、地点和术语，结合视觉关键页的原文提及。FAST 仍只覆盖抽样页。提及姓名与执行动作分开核验。临时代号改成匿名描述，若本页事件未通过，另取画面动作核验。未通过的动作只保留在事实核验中。
- trackingVersion=crop-1 时，同一次画面分析返回最多三个头肩框及外观、状态线索。限同篇四页内，要求描述相似、灰度相关系数至少 0.78 且与次优差距至少 0.09。外观关联和状态变化只用于人工核对，不绑定人名，不进入语义向量。关系描述变化分别保留出处，不推断因果。
- 冲突句优先替换为同页已核验事件，缺少依据时移除。必填字段为空时从已核验事件重建待核文本。字段二元组相似度达到 0.84 时压缩重复内容，保留修订记录。存在冲突或重复需人工复核。
- 规则检查分别计算事件页覆盖、核验支持比例、成稿有据比例和逐句原页字词重合，各占 25 分，另扣分篇冲突和重复。字词重合仅用于诊断。复核理由复读或结论存疑时，模型评分权重从 35% 降至 15%。综合分不超过规则分，复核不可用时维持未评分。该机制不额外调用第二个模型。

## V4.4 页面修订、人物和事实核验

选择 V4 重新分析。Image AI 的能力字段 narrativeVersion=v4.4 和 claimVersion=claims-1 同时可用时启用时间线与逐条核验，旧接口仍可生成旧版草稿。不会主动修改历史任务、已采纳元数据或外部书库。

- 整页人工选择按画廊、页码和原页 JPEG 内容保存，跨 FAST、STANDARD、DEEP 及模型复用。旧修订通过历史参数重建缓存键校验。原图变化或历史证据缺失时不猜测迁移。跨识别版本的区域更正必须同时匹配文字和位置，未匹配的修订提示人工核对。
- 对跨作品重复的招募或商业模板，要求文字、CoSMo 高分、视觉复核与重复记录共同支持隔离。汉化声明、后记、制作名单作为附页单存。自动判断保留复核入口，人工整页选择优先。检索特征再次过滤宣传信息和占位人名。
- 分篇线索必须出现在独立标题行。篇内从明确姓名、原文自我介绍和称谓建立人物记录，按页列出提及。无名人物、同名异人和别名仍需核对，未进行人脸识别。
- 分段事件先核对引用再进入时间线。整本生成会优先使用已核验事件，没有通过的页面仅提供待核材料。核验按每批最多 8 条调用内网 /v1/content/verify-claims，可能增加推理时间。人名、地点核对的是原文提及，不据此断定事件发生地点。剧情断言通过文字重合度选择候选页，仅凭文本重合无法通过核验。引用缺失、核验失败或冲突需人工核对。
- 检索元数据面板提供逐条摘录、原页跳转和篇内人物时间线。剧情检索文本只使用有依据的事件和断言，未通过的内容保留在核验记录。语义向量仍使用原有可选配置。

## V4.3 剧情生成与质量检查

- 选择 V4 重新分析时，同一气泡内相邻的文字块合并。对白、旁白和人工修订优先，框外文字、存疑内容标为参考。拟声与成组反复出现的独立节拍词留在原页，用户可以恢复正文。没有更改原始 OCR 缓存和人工修订键。
- Image AI 声明 narrativeVersion=v4.3 时使用独立的场景证据接口，无需生成矩形。分段和整本摘要保留有效字段与原有引用，对重复或清理后为空的字段单独重写一次。旧接口继续支持，新旧剧情缓存分开。
- 整本校验失败时仅从有引用的分段摘要或原页动作整理待核草稿。不会缓存为成功生成，可能含剧透，采纳前必须核对。没有可靠材料时保留分段和失败原因。语义评估展示失败页、分层数量、重复清理及修复统计。

## V4 页面分类和证据

升级 Image AI 到 1.5.0，按其 CONTENT.md 安装 CoSMo 权重。GalleryImport 启动时通过 Flyway V35 创建独立证据表。在漫画内容理解页主动选 V4，建议使用 STANDARD 核对全书。FAST 仍只取至多 24 页。新归档自动任务可选 COMIC_CONTENT_ALGORITHM=4。升级不会提交历史任务或改变已采纳的元数据。

1. **跨作品模板比对**。用库存归档指纹和 V4 留存页比对，整页与中心 pHash 的汉明距离分别不超过 3 和 5。排除自身，按重复归属合并作品。至少 4 部其他作品命中，或至少 2 部命中且有相同模型的 DINOv2 余弦相似度达到 0.975，才标记为模板候选。未采样页补算指纹，缺少向量时只统计哈希命中。重复的正文也可能命中，模板只供复核。
2. **页面用途与剧情参与分开判断**。CoSMo 每批 20 页，附带前后各两张缩略图。V4.2 将 CLIP、CoSMo、重复模板及文字规则命中的候选页送给本地 VLM 的 `/v1/vision/page-role`，使用未遮挡的缩略图和相邻页线索。缺少能力、复核失败或证据不足时保留待核对。仅实际连续页参与邻页保护。人工用途优先，重新分析时按识别证据沿用。
   - 有对白、旁白、叙述文字、连续分镜或前后页剧情线索时保护正文。混合页只净化明确的宣传区域，无可用文字的保留页补取画面证据。复核与补取画面会增加推理耗时。保留但未取到文字或画面的页面标注为缺证据。
   - 视觉确认无剧情且有独立佐证时，广告与招募退出剧情，后记、名单、汉化声明、封面作为附页单存。角色资料保留参与分析。原始 OCR 仍可查看，资料摘录保存在 role_json.metadataText，不直接写入外部书库。历史记录保持原判断。
3. **先保存证据再生成简介**。原始文字区域在 eh_comic_page_layout，逐页判断、清洗后的对白、画面与事件独立保存在 eh_comic_v4_evidence。分段请求失败或引用无效时保留带页码的摘录，标注 fallback 并要求人工复核，重试仍会请求模型。整本生成失败时可查看原页和已有分段。检索继续使用 comic-v3.1 结构，新增 algorithmVersion 和 quality.pageStream。未启用独立语义服务时向量保持 PENDING，页面分类使用的文本编码器独立于检索服务。


## V3 结构化元数据与语义特征

V3 按任务保存可检索的内容快照，独立的搜索服务可以读取已采纳的版本。用户阅读记录、画像、个性化排序留给独立推荐项目。GalleryImport 不保存推荐用户的历史，也不需要安装搜索引擎。

### 启用

1. 先升级内网 Image AI 至 1.4.3。确认 `GET /v1/info` 的 `content.profileVersion` 等于 `comic-v3.1`、本地 LLM 可用并支持语义复核。保留当前 OCR 服务，需支持 `stack=2`。
2. 更新 GalleryImport 的 ai-service、backend 与 frontend，Flyway V33 新增元数据快照与增量记录表。管理页仍默认选择 V2，V3 需要主动选择。不会自动重算现有库。
3. 在漫画内容理解页选 V3，建议使用 STANDARD 或 DEEP。FAST 最多抽取 24 页，检索特征只覆盖抽样内容。新归档可通过部署环境显式配置 `COMIC_CONTENT_AUTO=true` 和 `COMIC_CONTENT_ALGORITHM=3`。历史补全只处理未建任务的归档，旧草稿可选择 V3 后重新分析，先前已采纳的版本受现有撤回机制保护。
4. 在详情中检查分段事件、检索特征和证据页。采纳会同时更新简介并允许读取该版检索数据。归档和 Komga 仍只按勾选项同步无剧透简介。撤回会使检索接口停止提供该版数据。

请求沿用 `POST /api/comic-content/jobs`。下面演示单本分析，传入实际的 GID。

```json
{"gids":[123],"algorithm":3,"mode":"STANDARD","lang":"auto","orientation":"mixed","direction":"auto"}
```

V3 仅对内置的约 150 字默认提示改用约 200 至 300 字的无剧透介绍。自定义提示词继续按版本固定。详细介绍和完整剧情独立生成，长度取决于上下文与证据。无证据时允许留空，不能凭简介断言检索词真实。质量复核只抽查原页，无法保证所有特征正确。

### V3 生成质量与核对

Image AI 在 `content.qualityVersion` 中返回 `narrative-3`，保留原 `comic-v3.1` 数据格式。新版分段与汇总使用新的缓存键。重新分析可复用匹配的 OCR 和画面证据，已有草稿不会自动改写。

- 详细简介最多 1800 字，篇幅随证据量调整。模型长文本未完整收尾时保留到最后一个句末。如果找不到完整句子则保留原文。两种情况都会在 `incompleteFields` 和复核提示中标出。
- `storyForm` 表示单一故事、独立短篇合集或不确定。`chapters[].storyStarts` 保存分篇线索及原页。线索来自模型并经过原页文本匹配，仍需核实。抽样间隔和普通换场不作为分篇依据。
- 按分篇线索区分同名人物和有方向的人物关系，保留 `storyStartPage`。同一篇内同一对人物出现不同关系描述时，`quality.relationshipChecks` 提供各自的依据页。身份存疑和关系随剧情变化都可能触发提示。
- 语义复核保留模型引用的全部页，另从有效证据中均匀选取最多 8 页，再补充关系和分篇线索。去重后合计最多 24 页，共用 5400 字摘录预算。审核页的“送交复核的原页”与模型给出的复核结论引用页分别展示。FAST 仍只在抽样证据内复核。

### V3 内容净化和复读检查

1. 先更新 Image AI 至 1.4.3，再将 comic-vision-worker、ai-service、backend、frontend 更新至同一提交。结构化协议沿用 `comic-v3.1`。仅 V3 使用两遍处理，第一遍记录原页 OCR 和二维码位置，第二遍净化并处理画面。命中旧 OCR 缓存时仅补二维码定位，保留原校对键。二维码不解码，不访问其中链接。
2. 整页分类与推广文字占比用于排除非正文页。局部网址、店铺、招募和推广块保留原文与过滤原因。位于相近边缘位置、至少 6 个有效字符且在至少 3 个不同选中页重复的框外文字作为疑似水印。识别框和二维码仅在送往画面模型的副本上遮盖，原图、归档和原 OCR 缓存保持不变。
3. 展开审核页的“内容净化”，可跳到过滤页。误判时勾选“恢复正文”，整页被排除或需要取消二维码遮盖时勾选“保留整页和二维码区域”，再保存本页修订并重新分析。修订影响该页证据，生成的宣传实体仍需经过检索字段过滤。
4. Image AI 对分段、合并和整本结果检查重复句和循环片段，在共享推理预算内最多重写一次。仍无效时返回 422，分段缺失会提示复核，整本无法生成时转人工确认。成功结果才写入新版剧情缓存。质量记录中的 `purity` 包含排除页、过滤区域、生成内容过滤数及重写次数，复用结果时包含对应结果的计数。
5. 既有草稿与已采纳版本不会自动改写。要使用新规则，请选择 V3 重新分析。过滤依赖文字、位置和版面，可能遗漏纯图片广告或误判重复的页眉。采纳前请核对。

### 超时、进度与续跑

Flyway V34 在任务表新增 `stage`、`stage_done`、`stage_total`、`stage_attempt`。页面取证、分段、合并、整本简介、语义核对、特征提取、向量和保存分别显示。旧记录没有阶段信息，仍显示已处理页数。页面完成不表示整本简介已完成。

Image AI 的 LLM 和 VLM 读取超时为 600 秒，ai-service 为 660 秒，主服务的漫画专用客户端为 720 秒。Temporal 活动每 30 秒调用心跳。对连接或读取异常及 HTTP 502、503、504，主服务分别等待 2 秒和 5 秒后重试，单次请求最多尝试 3 次。422 不重试。可选画面失败仍保留已取得的文字，核对服务失败时草稿需人工复核。整本生成失败时任务与工作流均标记失败。

失败的 V3 任务可点“继续生成”，或调用 `POST /api/comic-content/{gid}/runs/{run}/resume`。只允许当前失败记录入队一次，按原模式、语言、方向、排版和提示词版本创建新运行。会重新读取归档和核验缓存，缺失或内容变化的证据及相关分段会补算。更换参数请用“重新分析”。

每个分段写入后就能独立读取。指定运行的 `GET /api/comic-content/{gid}/runs/{run}/metadata` 在整本尚未完成时可从已有分段返回 `partial=true` 的事件、特征、关系和检索文本。部分结果仅供核对，不能重建向量或发布到检索接口。

### 检索文档

- `schemaVersion`、`gid`、`runId`、`mode`、`models`、`promptVersion` 与 `quality` 用于溯源。封存每次分析时的原始标题、标签、评分、页数、重复版本指向和已有 CLIP 标签。后续修改基础目录需要独立同步。
- `summary` 是当前采纳的简介，`generatedSummary` 保留机器草稿。手动改写简介不影响原页证据和基于证据的向量。详细内容包括 `detailedSummary`、`plot`、`background`、`mainConflict` 与 `endingType`，可能涉及剧透。
- `chapters` 保存每五个选中页组成的证据窗口、实际页码和逐条事件。窗口不代表出版章节。长篇在生成整书梗概时分层归并，原始窗口和事件全部单独保留。页码从 1 开始。
- `facets` 汇总经校验及去重的主题、题材、场景、情绪、叙事手法、人物、人物关系、转折、视角、节奏、视觉风格和关键词。每项包含 `kind`、`value`、`evidencePages`。关系另有 `source` 和 `target`。同一词条合并页码，关系保留方向，缺失类型不填占位词。既有 CLIP 标签独立放在 `visual`。
- `featureTexts` 按维度提供可单独建立索引的文本，例如 `plot`、`theme`、`relationship`、`emotion`、`tags` 和 `chapter-1`。超过 4096 字的维度按序拆分。章节检索可通过编号映射回 `chapters[].number`。
- 向量来自 Image AI 已配置的本地 `SEMANTIC` 模型。每次最多提交 32 条。仅当所有批次 ID、模型版本、维度和归一化检查通过时标记 `READY`。未部署时为 `PENDING`，批次错误为 `RETRY`，均保留文本。补算从已保存文本生成整套向量，无需再次 OCR 或调用剧情模型。按模型版本、维度和特征类型区分索引，勿与 CLIP 或 DINOv2 直接混算。

### 接口和增量同步

下表路径均相对于 `/api/comic-content`，沿用站点认证和 Result 响应封装。请只给受信任的索引任务授权，包含剧透的内容与向量都按敏感元数据管理。

| 方法 | 路径 | 作用 |
| --- | --- | --- |
| GET | `/{gid}/runs/{run}/metadata` | 管理端查看当前或历史快照，不附向量数值 |
| GET | `/{gid}/metadata?vectors=true` | 仅读取已采纳版本，省略 vectors 参数则不附向量数值 |
| GET | `/metadata/changes?after=0&size=100` | 按 revision 递增读取变更，单批最多 500 条 |
| POST | `/{gid}/runs/{run}/vectors` | 管理员补算草稿或已采纳版本的向量，失败保留原结果 |

首次建索引从游标 0 开始。每条记录提供 `revision`、`gid`、`runId` 和 `operation`。处理 `UPSERT` 时按 GID 读取当前已采纳文档并核对 runId，过时的变更可能已被撤回或替换。`DELETE` 只删除对应 runId 的旧版本。按 GID 幂等写入，整批处理成功后保存最后一个 revision。采纳、撤回和已采纳版本的向量重建都会产生变更。这里的变更流只覆盖 V3 的发布生命周期，未覆盖目录删除、人工改标签等其他操作。

## V2 漫画版面识别部署

管理页面默认选择 V2。V1 继续兼容旧任务和未指定版本的 API 调用。V2 沿用已有归档、Temporal 队列和人工采纳流程。单独升级页面或后端不会自动重跑库存。先按下文准备部署环境和备份，再选用本节的四服务命令。使用 V2 前，先升级内网 Image AI，在 `/v1/info` 确认 `content.auditVersion` 已返回、`content.llm.available` 为真。画面证据还需要 `content.vlm.available`。

本版采用 [manga-translator-ui 的模型组合](https://github.com/hgmzhn/manga-translator-ui/tree/e1bf62d218db86afc2b0476fe07f6d5cefc00243)，在现有证据接口上独立实现推理与分组。没有引入翻译、图像修复或嵌字。权重来源、候选镜像和 SHA-256 记录在 [models.json](comic-vision-worker/models.json)。构建时获取并校验，运行时仅使用本地文件。分发镜像前需确认所选模型、权重及依赖的授权范围。

| 部署位置 | 模块 | 用途 |
| --- | --- | --- |
| GalleryImport 所在 CPU 主机 | comic-vision-worker | 接收整页，调度、自动降级、保存识别来源。CTD 检测文本行，MangaLens 分割气泡，轮廓估计分镜，PP-OCRv6 Medium 识别。 |
| 可选独立 GPU 主机 | comic-cuda 或 comic-rocm | [Koharu Layout HighRes](https://huggingface.co/mayocream/koharu-layout-highres) 在 1920 画布上分割分镜、气泡、文字和拟声词。[Hayai OCR v2.7 Supernova](https://huggingface.co/JustANormalTinkerer/hayai-ocr-v2.7-supernova) 直接识别原方向区域。 |
| 现有 Image AI 主机 | DINOv2、CLIP、Qwen3-VL 和本地摘要服务 | 保持原配置，分别负责视觉去重、语义向量、关键画面和剧情生成。新版 OCR 不与 Image AI 共用 Python 依赖。 |

CPU 服务只接入 eh-net，使用现有 `AI_INTERNAL_TOKEN`，默认 2 核、1536 MiB，串行处理。MangaLens 在构建阶段转换成 ONNX，运行镜像使用 OpenCV DNN 和 ONNX Runtime。没有 GPU 也可独立运行。白色页边和分镜间隙不明显时，轮廓可能漏检。没有分镜归属的文字保留为独立证据，不推断发言人。

保留原来的站点挂载参数，在 release 文件前加入 V2 覆盖文件。CPU 服务跟随 GALLERY_TAG，可用 COMIC_VISION_TAG 单独固定。以下命令用于已发布镜像。

```bash
dc() { docker compose -p galleryimport -f docker-compose.yml -f docker-compose.pixiv.mount.yml -f docker-compose.comic-v2.yml -f docker-compose.release.yml "$@"; }
dc config --quiet
dc pull comic-vision-worker ai-service backend frontend
dc up -d --no-deps --no-build comic-vision-worker ai-service backend frontend
dc ps
```

后端自动执行 Flyway V32。覆盖文件对启用自动任务的归档默认选择 V2，自动任务开关保持原状。后台需显式设置 `COMIC_CONTENT_AUTO=true` 才自动提交。若要恢复自动任务使用 V1，设置 `COMIC_CONTENT_ALGORITHM=1`。切换前先让现有任务完成。V2 要求识别服务的 `/v1/info` 返回 `stack=2`。旧版页面证据仍可查看。

### 可选的内网 GPU 加速

在 GPU 机器上用相同版本源码单独构建。设置独立的 `COMIC_ACCELERATOR_TOKEN`，两端相同。设置 `COMIC_BIND_IP` 为 GPU 主机的内网 IP。只允许 CPU 主机访问 TCP 8091。默认 HTTP 明文传输，限可信隔离网络。跨网段应使用安全隧道或配置 TLS 反向代理。按实际设备执行以下两组中的一组。

```bash
# NVIDIA，需要 NVIDIA Container Toolkit
docker compose -p comic-gpu -f docker-compose.comic-gpu.yml --profile cuda up -d --build

# AMD，需要宿主机支持 ROCm 并提供 kfd 和 render 设备
export RENDER_GID="$(stat -c %g /dev/dri/renderD128)"
export VIDEO_GID="$(stat -c %g /dev/dri/card0)"
docker compose -p comic-gpu -f docker-compose.comic-gpu.yml --profile rocm up -d --build
```

GPU 服务默认在版面推理后卸载模型，再加载 OCR。仅在实测显存有余量时设置 `COMIC_UNLOAD=0` 常驻。CPU 端设置 `COMIC_ACCELERATOR_URL=http://内网IP:8091` 及专用令牌，执行 `dc up -d --no-deps --force-recreate comic-vision-worker`。清空 URL 并重建该容器即可回到纯 CPU。服务只接受带端口的内网 IP，不使用系统代理、不跟随重定向。接口令牌和地址不进入页面证据。

整页请求优先发给 GPU，连接超时 2 秒，读取超时 55 秒。失败、忙碌或版本不符时切回本地，30 秒后再试。不能识别出可用文字时也会尝试 CPU。GPU 存疑区域最多取 12 个交叉识别。降级证据与正常证据使用不同缓存键。GPU 恢复后重算会重新获取版面，旧修订不会跨模型套用。页面的 `backend` 表示实际版面来源，每个文字块另记 `engine`。前端的 GPU 优先提示只代表已配置，应检查实际页的来源。

文字行按墨迹投影和宽高推断方向。CPU 对竖排比较旋转和直立字符重排两种结果。气泡按多边形覆盖率归属。横排、竖排与阅读方向可独立指定。Koharu 标记的拟声词保留在复核视图中，排除在台词之外。Hayai 不提供可直接使用的识别置信度，页面只显示文本估分。CPU 评分综合 CTC 结果与文字特征。两者均未校准，不能当作准确率。

### 识别和修订

- 在 `POST /api/comic-content/jobs` 提交 `{"gids":[123],"algorithm":2,"mode":"STANDARD","lang":"auto","orientation":"mixed","direction":"auto"}`。省略 algorithm 仍用 V1。历史补全用 history 代替 gids，只补没有任务的书。
- lang 可选 auto、zh、ja、en。orientation 可选 auto、mixed、vertical、horizontal。混排更倾向将窄长区域识别为竖排。direction 为 auto、rtl、ltr，单独控制阅读顺序。自动模式依据字形、文字方向和语言估计，跨栏、拟声词、无框文字可能排错。
- FAST 最多采样 24 页，STANDARD 逐页识别，DEEP 增加重识别和视觉关键帧。每页按分镜和气泡归组。低于 0.45 的文字过滤，低于 0.65 的保留文字标为存疑。识别服务未启动时 V2 不会回退到 V1。单页请求失败时记录失败页，保留可用的画面证据。广告、空白和制作人员分类不会用于剧情。
- 每五个选中页组成一个分析窗口，保留事件、人物、关系和引用页。分段边界不等同于出版章节。更正文字后按图像与识别参数复用页面，再按模型、提示词、证据内容复用未变的分段。评估每次重新执行。更换模型、排版或原图后，旧文字修订不会套用在不同识别结果上。
- 管理端 `GET /api/comic-content/{gid}/runs/{run}` 返回页号、分段和此前 20 次分析，追加 `/pages/{page}` 返回版面和文字。向 `POST /api/comic-content/{gid}/corrections` 提交 `{"runId":"当前任务 UUID","page":3,"changes":{"t1":"修订台词","t2":""}}`，空串排除该行。仅允许当前可重算的 V2 任务。人工修订触发重算，旧记录保留，未采纳的手工简介不会保存。
- 数据库保存页面文字和模型输出，快照与缓存目前不会自动过期。按敏感数据管理数据库和备份，批量补全前检查容量。

### 如何看语义质量

模型从原始页摘录复核简介与完整剧情。优先提供草稿引用页，余量均匀抽取，全书最多 12 页，摘录有长度限制。事件页必须属于对应窗口。评估检查事实、角色关系、重要事件遗漏、不同短篇混合、仅描述画面及文字噪声。模型缺失、输出不完整或引用越界时不评分，保留草稿供人工判断。

评分从 100 分扣减。事实冲突扣 45，无法核实扣 25，人物关系存疑扣 20，串篇扣 25，遗漏扣 15，只有场景描述扣 20。其他扣分来自文字噪声、缺少事件、降级、覆盖不足或仅单页佐证等，最低为 0。任一警告或抽样未读完整本时，采纳还须显式提交 `reviewed: true`。评分用于筛选复核优先级，同一个小模型可能重复原先的判断。手工编辑简介不会重新评分。验收时应让人工对照原页，分别记录事件支持率、错误人物关系数、重要情节遗漏数与剧透率。

## Docker 更新

先更新内网 Image AI 至 1.3 或以上。正文提示词版本和自定义任务提示词还需要包含可选 `prompt` 参数的新镜像；旧镜像会忽略自定义提示词并继续使用内置默认值。在其 /v1/info 确认 content.llm.available 和 OCR / VLM 至少一项可用。模型限定自建内网节点，不使用远程文本供应商。GPU 驱动、权重及本地模型服务需独立准备。语义向量服务可选。

GitHub Actions 对 PR 做测试，在 main 测试通过后向 GHCR 发布 galleryimport-backend、galleryimport-ai-service、galleryimport-frontend。默认拉取 latest，生产环境建议将 GALLERY_TAG 固定为同一次发布的 sha-完整提交号。推送 v 开头的版本标签也可按标签拉取。

首次更新下载 docker-compose.release.yml，使用 Docker Compose 2.24.4 或以上。保留原项目名、站点挂载覆盖文件、.env、.env.image-ai 与模型卷，最后追加 release 文件。检查 AI_CONFIG_MASTER_KEY 和现有服务间密钥，不要重新生成。私有包先用具有 read:packages 的账号执行 docker login ghcr.io。更新前备份数据库及 CBZ、记录旧镜像。以下是已有部署示例，按实际情况保留已有 -p 和 -f 参数。

```bash
dc() { docker compose -p galleryimport -f docker-compose.yml -f docker-compose.pixiv.mount.yml -f docker-compose.release.yml "$@"; }
dc config --quiet
dc pull ai-service backend frontend
dc up -d --no-deps --no-build ai-service backend frontend
dc ps
dc logs --tail=60 backend
```

后端启动时自动执行 Flyway 至 V34。升级到 V31 时，旧任务记录中的 `prompt_version` 会统一指向默认 v1。回退应用时固定上一个已发布的镜像版本，再执行 pull 和 up。首次切换前保留原 Compose 文件和镜像以便回退，不要直接删除表或卷。此流程只更新这三个服务。

## 生成和审核

1. 在 ai-service 的 .env.image-ai 配置 IMAGE_AI_ENABLED=true、IMAGE_AI_BASE_URL（不带 /v1）和 IMAGE_AI_API_KEY。主服务默认 COMIC_CONTENT_AUTO=false。启用后新归档会在后台按标准模式排队。历史归档需手动选择，一次最多 500 本。单次指定最多 100 个 GID。
2. 在管理页“漫画内容理解”先试跑一本。快速模式均匀抽取最多 24 页，标准模式逐页 OCR 并补充关键画面，深度模式增加版面分析和关键帧。日文竖排建议明确选择语言和从右向左。复用 V3 页面分类与 DINOv2 关键帧证据，对相似画面仍保留独立 OCR。按文件名自然顺序编号，从 1 开始。
3. COMIC_CONTENT_UNDERSTANDING 使用单书队列和独立 Temporal 工作流。V1 每 12 段聚合。V2 和 V3 每 5 个选中页形成一个证据窗口，每 6 个窗口分层合并。正文证据不足转人工确认，模型离线时不回退到标题标签推测。缓存保存在 eh_comic_page_cache，包含提取的对白及场景，请限制数据库及备份访问。更换模型时更新节点的 REVISION。在“AI 设置 → 漫画正文提示词”中维护画面、分镜、分段和最终摘要四条任务提示词：保存即生成不可覆盖的新版本，可设为当前版本；也可在“漫画内容理解”页为单次任务指定历史版本。任务提交时固定版本号，后续切换不影响已有任务。画面/分镜缓存和摘要请求随提示词版本隔离，OCR 缓存不受影响；摘要返回仍会追加固定的输出结构、证据和防编造约束。重试会重建草稿并复用有效页面。
4. 对照旧简介、草稿和证据页，可修改再采纳。完整剧情单独折叠。仅采纳时更新数据库，可选同步到 CBZ 的 Summary 和 Komga。各目标异步回读，冲突、锁定或失败可单独重试。撤回时分别恢复已同步目标的旧简介。不要在同步期间另行编辑同一归档。已有历史简介来源未知，之后记录 SUMMARY、COMIC_CONTENT_UNDERSTANDING 或 MANUAL。不会自动添加标签。

管理接口均在 /api/comic-content 下。GET /capabilities、GET /jobs、POST /jobs、GET /{gid}/preview/{page}、POST /{gid}/accept、POST /{gid}/revoke、POST /{gid}/sync/{archive|komga}。任务提交可选 `promptVersion`，省略时使用当时的当前版本；例如 `{"gids":[123],"mode":"FAST","lang":"ja-vert","direction":"rtl","promptVersion":2}`。提示词版本端点为 GET /prompts、POST /prompts、POST /prompts/{version}/activate，其中新建和切换版本需要管理员。版本号、四个提示词字段及请求格式见 API_文档.md。

## 首轮验收

使用日文竖排、中文横排、无字页、画集、短篇合集、长篇各一本，只生成草稿。以已有标题标签简介为基线，对同一本分别关闭和启用 VLM。记录页数、失败页、秒数、峰值内存和显存，核对每条事实的证据页，记录虚构关系、遗漏、剧透和章节混淆。用复本测试新旧归档的采纳、目标锁定、单独重试和撤回，再决定是否开启自动分析。
