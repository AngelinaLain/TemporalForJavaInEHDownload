# 漫画内容理解 V1 · #16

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

后端启动时自动执行 Flyway V31。升级到 V31 时，旧任务记录中的 `prompt_version` 会统一指向默认 v1。回退应用时固定上一个已发布的镜像版本，再执行 pull 和 up。首次切换前保留原 Compose 文件和镜像以便回退，不要直接删除表或卷。此流程只更新这三个服务。

## 生成和审核

1. 在 ai-service 的 .env.image-ai 配置 IMAGE_AI_ENABLED=true、IMAGE_AI_BASE_URL（不带 /v1）和 IMAGE_AI_API_KEY。主服务默认 COMIC_CONTENT_AUTO=false。启用后新归档会在后台按标准模式排队。历史归档需手动选择，一次最多 500 本。单次指定最多 100 个 GID。
2. 在管理页“漫画内容理解”先试跑一本。快速模式均匀抽取最多 24 页，标准模式逐页 OCR 并补充关键画面，深度模式增加版面分析和关键帧。日文竖排建议明确选择语言和从右向左。复用 V3 页面分类与 DINOv2 关键帧证据，对相似画面仍保留独立 OCR。按文件名自然顺序编号，从 1 开始。
3. COMIC_CONTENT_UNDERSTANDING 使用单书队列和独立 Temporal 工作流。每 12 段聚合后再合并。正文证据不足转人工确认，模型离线时不回退到标题标签推测。缓存保存在 eh_comic_page_cache，包含提取的对白及场景，请限制数据库及备份访问。更换模型时更新节点的 REVISION。在“AI 设置 → 漫画正文提示词”中维护画面、分镜、分段和最终摘要四条任务提示词：保存即生成不可覆盖的新版本，可设为当前版本；也可在“漫画内容理解”页为单次任务指定历史版本。任务提交时固定版本号，后续切换不影响已有任务。画面/分镜缓存和摘要请求随提示词版本隔离，OCR 缓存不受影响；摘要返回仍会追加固定的输出结构、证据和防编造约束。重试会重建草稿并复用有效页面。
4. 对照旧简介、草稿和证据页，可修改再采纳。完整剧情单独折叠。仅采纳时更新数据库，可选同步到 CBZ 的 Summary 和 Komga。各目标异步回读，冲突、锁定或失败可单独重试。撤回时分别恢复已同步目标的旧简介。不要在同步期间另行编辑同一归档。已有历史简介来源未知，之后记录 SUMMARY、COMIC_CONTENT_UNDERSTANDING 或 MANUAL。不会自动添加标签。

管理接口均在 /api/comic-content 下。GET /capabilities、GET /jobs、POST /jobs、GET /{gid}/preview/{page}、POST /{gid}/accept、POST /{gid}/revoke、POST /{gid}/sync/{archive|komga}。任务提交可选 `promptVersion`，省略时使用当时的当前版本；例如 `{"gids":[123],"mode":"FAST","lang":"ja-vert","direction":"rtl","promptVersion":2}`。提示词版本端点为 GET /prompts、POST /prompts、POST /prompts/{version}/activate，其中新建和切换版本需要管理员。版本号、四个提示词字段及请求格式见 API_文档.md。

## 首轮验收

使用日文竖排、中文横排、无字页、画集、短篇合集、长篇各一本，只生成草稿。以已有标题标签简介为基线，对同一本分别关闭和启用 VLM。记录页数、失败页、秒数、峰值内存和显存，核对每条事实的证据页，记录虚构关系、遗漏、剧透和章节混淆。用复本测试新旧归档的采纳、目标锁定、单独重试和撤回，再决定是否开启自动分析。
