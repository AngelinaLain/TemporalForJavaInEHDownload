# 漫画内容理解 V1 / V2 · #16

## V2 可选部署

V1 仍是默认值。V2 沿用已有归档、Temporal 队列和人工采纳流程。单独升级页面或后端不会自动重跑库存。先按下文准备部署环境和备份，再选用本节的四服务命令。使用 V2 前，先升级内网 Image AI，在 `/v1/info` 确认 `content.auditVersion` 已返回、`content.llm.available` 为真。画面证据还需要 `content.vlm.available`。

CPU 服务在 GalleryImport 主机的 eh-net 上运行，默认不发布端口，使用同一 `AI_INTERNAL_TOKEN`。Compose 为它分配 2 核、1536 MiB，同时只处理一页。构建时下载并核对固定版本的 [分镜和气泡模型](https://huggingface.co/Gunnm92/comic-panel-bubble-detection-yolo13n/tree/891e15bc042279aab8718861e514805ec2dd23bd)，文本检测和识别使用 RapidOCR 内置的 PP-OCR 模型。运行时图像、台词和推理只在内网流转。保留原来的站点挂载参数，在 release 文件前加入 V2 覆盖文件。CPU 服务默认跟随 GALLERY_TAG，可用 COMIC_VISION_TAG 单独固定。

```bash
dc() { docker compose -p galleryimport -f docker-compose.yml -f docker-compose.pixiv.mount.yml -f docker-compose.comic-v2.yml -f docker-compose.release.yml "$@"; }
dc config --quiet
dc pull comic-vision-worker ai-service backend frontend
dc up -d --no-deps --no-build comic-vision-worker ai-service backend frontend
dc ps
```

后端自动执行 Flyway V32。先在页面确认 CPU、画面、摘要可用，再选 V2 试跑。若要让新归档默认使用 V2，在后端环境设置 `COMIC_CONTENT_AUTO=true` 和 `COMIC_CONTENT_ALGORITHM=2`。回到 V1 时设为 1，保留数据库和历史证据。切换前先让现有任务完成。

### 识别和修订

- 在 `POST /api/comic-content/jobs` 提交 `{"gids":[123],"algorithm":2,"mode":"STANDARD","lang":"auto","orientation":"mixed","direction":"auto"}`。省略 algorithm 仍用 V1。历史补全用 history 代替 gids，只补没有任务的书。
- lang 可选 auto、zh、ja、en。orientation 可选 auto、mixed、vertical、horizontal。混排更倾向将窄长区域识别为竖排。direction 为 auto、rtl、ltr，单独控制阅读顺序。自动模式依据字形、文字方向和语言估计，跨栏、拟声词、无框文字可能排错。
- FAST 最多采样 24 页，STANDARD 逐页识别，DEEP 增加重识别和视觉关键帧。每页按分镜和气泡归组。低于 0.45 的文字过滤，低于 0.65 的保留文字标为存疑。CPU 不可用时尝试旧 OCR 或关键帧，草稿强制复核。广告、空白和制作人员分类不会用于剧情。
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

后端启动时自动执行 Flyway 至 V32。升级到 V31 时，旧任务记录中的 `prompt_version` 会统一指向默认 v1。回退应用时固定上一个已发布的镜像版本，再执行 pull 和 up。首次切换前保留原 Compose 文件和镜像以便回退，不要直接删除表或卷。此流程只更新这三个服务。

## 生成和审核

1. 在 ai-service 的 .env.image-ai 配置 IMAGE_AI_ENABLED=true、IMAGE_AI_BASE_URL（不带 /v1）和 IMAGE_AI_API_KEY。主服务默认 COMIC_CONTENT_AUTO=false。启用后新归档会在后台按标准模式排队。历史归档需手动选择，一次最多 500 本。单次指定最多 100 个 GID。
2. 在管理页“漫画内容理解”先试跑一本。快速模式均匀抽取最多 24 页，标准模式逐页 OCR 并补充关键画面，深度模式增加版面分析和关键帧。日文竖排建议明确选择语言和从右向左。复用 V3 页面分类与 DINOv2 关键帧证据，对相似画面仍保留独立 OCR。按文件名自然顺序编号，从 1 开始。
3. COMIC_CONTENT_UNDERSTANDING 使用单书队列和独立 Temporal 工作流。每 12 段聚合后再合并。正文证据不足转人工确认，模型离线时不回退到标题标签推测。缓存保存在 eh_comic_page_cache，包含提取的对白及场景，请限制数据库及备份访问。更换模型时更新节点的 REVISION。在“AI 设置 → 漫画正文提示词”中维护画面、分镜、分段和最终摘要四条任务提示词：保存即生成不可覆盖的新版本，可设为当前版本；也可在“漫画内容理解”页为单次任务指定历史版本。任务提交时固定版本号，后续切换不影响已有任务。画面/分镜缓存和摘要请求随提示词版本隔离，OCR 缓存不受影响；摘要返回仍会追加固定的输出结构、证据和防编造约束。重试会重建草稿并复用有效页面。
4. 对照旧简介、草稿和证据页，可修改再采纳。完整剧情单独折叠。仅采纳时更新数据库，可选同步到 CBZ 的 Summary 和 Komga。各目标异步回读，冲突、锁定或失败可单独重试。撤回时分别恢复已同步目标的旧简介。不要在同步期间另行编辑同一归档。已有历史简介来源未知，之后记录 SUMMARY、COMIC_CONTENT_UNDERSTANDING 或 MANUAL。不会自动添加标签。

管理接口均在 /api/comic-content 下。GET /capabilities、GET /jobs、POST /jobs、GET /{gid}/preview/{page}、POST /{gid}/accept、POST /{gid}/revoke、POST /{gid}/sync/{archive|komga}。任务提交可选 `promptVersion`，省略时使用当时的当前版本；例如 `{"gids":[123],"mode":"FAST","lang":"ja-vert","direction":"rtl","promptVersion":2}`。提示词版本端点为 GET /prompts、POST /prompts、POST /prompts/{version}/activate，其中新建和切换版本需要管理员。版本号、四个提示词字段及请求格式见 API_文档.md。

## 首轮验收

使用日文竖排、中文横排、无字页、画集、短篇合集、长篇各一本，只生成草稿。以已有标题标签简介为基线，对同一本分别关闭和启用 VLM。记录页数、失败页、秒数、峰值内存和显存，核对每条事实的证据页，记录虚构关系、遗漏、剧透和章节混淆。用复本测试新旧归档的采纳、目标锁定、单独重试和撤回，再决定是否开启自动分析。
