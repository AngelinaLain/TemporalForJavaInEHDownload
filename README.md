# GalleryImport

GalleryImport 是一套基于 Temporal 的 EHentai 画廊自动化导入与归档管理系统，覆盖画廊抓取、多信号与视觉去重、断点下载、`ComicInfo.xml` 注入、群晖归档、Komga 入库与元数据处理，并提供人工审核、合集管理、归档反查、运行监控和汇总邮件。

## 主要能力

- 按关键词抓取画廊，保存标题、原始标题、标签、评分、页数、简介等信息。
- RSS 关键词订阅：自建 RSSHub、定时检查、可恢复分页补查、跨订阅去重和失败恢复，沿用群晖归档与 Komga 入库。
- 使用候选桶与多信号评分判断同一作品的不同版本，灰区结果进入人工审核。
- 使用抽样页感知哈希进行视觉复核，支持可恢复的历史指纹刷新与失败重试。
- 默认由后端流式下载，支持断点续传、持久化缓存、ZIP/CRC 深度校验和下载进度展示。
- 自动生成并注入 `ComicInfo.xml`，然后上传为 Komga 可识别的 `.cbz`。
- 群晖上传优先使用 SMB/CIFS，失败时自动降级到 SFTP；也可切回 Download Station 模式。
- 等待全部子工作流结束后只发送一封汇总邮件，不再每个子流程发送一封。
- 支持自定义画廊合集，并把合集同步为 Komga Series。
- 支持扫描既有群晖归档，通过文件名和封面匹配数据库记录，人工确认后同步或重新下载。
- 提供画廊管理、重复项审核、Komga 复核、归档同步、操作入口、监控大盘和 Temporal 工作流管理页面。
- 支持在「AI 设置」页配置多个 OpenAI 兼容供应商、分析模式与提示词版本；AI 视觉复核结果只作为人工审核证据，不会自动提交结论。

## 当前处理链路

1. 父工作流按搜索条件调用 `scraper-worker` 抓取画廊。
2. `main-service` 写入数据库，并生成去重键、候选键和可解释评分。
3. 自动命中的重复版本只保留首选版本；灰区版本标记为 `REVIEW_REQUIRED`，等待人工处理。
4. 下载子工作流按配置选择本地下载或 Synology Download Station。
5. 本地模式完成下载、校验、`ComicInfo.xml` 注入、CBZ 重命名和群晖上传。
6. Komga 扫描文件并完成书籍识别，系统随后修正元数据与合集关系。
7. 最外层父工作流等待所有已启动的子工作流结束，再根据数据库最终状态发送一封汇总邮件。

Temporal 工作流使用版本标记兼容已存在的历史记录，升级后不需要终止旧流程。

## 系统组成

| 组件 | 默认端口 | 职责 |
| --- | ---: | --- |
| `main-service` | `8001` | REST API、Temporal 编排与 Activity、数据库迁移、下载/归档/Komga 集成 |
| `scraper-worker` | `8081` | EHentai 搜索、详情抓取与下载地址解析 |
| `ai-service` | `8082` | 简介生成、标签翻译与本地视觉向量（ONNX），并提供动态模型调用代理 |
| `前端` | `8002` | Vue 3 管理后台；Nginx 将 `/api` 反向代理到主服务 |
| MySQL / Temporal / Nacos | 外部提供 | 持久化、可靠工作流与服务配置/发现 |
| RSSHub | 内部 `1200` | 将 EH 检索条件转换为 RSS；与抓取 Worker 使用一致账号和代理 |
| Redis | `6379` | JWT 黑名单与缓存；不可用时部分能力降级为进程内实现 |

主链路为 `前端/API → main-service → Temporal → scraper-worker/main-service Activity → 群晖 → Komga`。AI 服务用于增强元数据，故障不会阻断归档下载和 Komga 确认。

## 下载实现

### 本地下载（默认）

设置 `DOWNLOAD_MODE=local` 后，每个画廊使用独立目录：

```text
${DOWNLOAD_TEMP_DIR}/gallery-{gid}/
├── archive.zip.part       # 下载中的分片
├── archive.zip.part.meta  # 断点续传元数据
├── archive.zip            # 下载完成、等待注入
├── final.cbz              # 已注入 ComicInfo.xml
└── comicinfo.sha256       # 元数据指纹
```

实现特性：

- HTTP 流式写盘，不会把整个压缩包读入内存。
- 使用 `.part` 和响应校验信息续传；服务或容器重启后可以复用缓存。
- 同一 GID 使用文件锁，避免并发 Activity 同时修改同一缓存。
- 下载后完整读取 ZIP 条目，校验中央目录、CRC、图片条目和异常解压体积。
- `ComicInfo.xml` 包含标题、系列、简介、作者/社团与标签；元数据变化时只重新注入，不重复下载。
- 上传采用临时远端文件、大小校验和重命名发布，降低 Komga 扫描到半成品的概率。
- 下载进度写入数据库，同时通过 Temporal heartbeat 报告长任务存活状态。

Docker Compose 默认把 `/data/download-cache` 挂载到命名卷 `download-cache`。缓存清理规则如下：

- 上传成功并且文件名写入数据库后，删除该 GID 的本地工作目录；持久卷本身不会被删除。
- 下载、注入或上传失败时保留有效缓存，下一次重试从可复用阶段继续。
- ZIP/CRC 校验失败时删除损坏的归档和断点文件，再重新下载。

最终文件名规则为：

```text
[gid] 清理后的标题.cbz
```

文件名中的 `\ / : * ? " < > |`、控制字符会替换为 `_`，末尾的点和空格会移除，并按 UTF-8 字节数截断，避免群晖路径非法或过长。

### Download Station 兼容模式

设置 `DOWNLOAD_MODE=downloadstation` 可沿用群晖 Download Station 下载与轮询逻辑。该模式主要用于现有环境兼容；新部署建议使用本地模式，以获得断点续传、归档校验和 `ComicInfo.xml` 注入能力。

## 重复作品判断

判重分两步进行：

1. 对标准化标题生成 `candidate_key`，先缩小可能相同的候选范围。
2. 对候选画廊按多个信号计算 0–100 分，并记录 `dedupe_match_reason`。

当前评分信号包括原始标题/标准化标题、标题相似度、作者或社团、原作、角色和页数接近程度。阈值为：

| 分数 | 处理方式 |
| --- | --- |
| `>= 85` | 自动视为同一作品并聚类 |
| `65–84` | 标记为 `REVIEW_REQUIRED`，进入人工审核 |
| `< 65` | 视为不同作品 |

自动选择首选版本时依次比较评分、页数和 GID；人工选择的首选 GID 优先级最高。下载完成后还会结合最终健康状态重新选择，避免失败版本压住已成功导入的版本。

### 人工审核

前端“重复项审核”页面会并排显示两个候选版本，包括标题、原始标题、标签、评分、页数、状态、匹配分数、匹配原因和推荐版本。审核人员可以：

- 选择“同一作品”，并指定保留的首选 GID；
- 选择“不同作品”，让两个版本分别进入下载流程。

审核结论保存到 `eh_dedupe_reviews`，后续抓取、重启和重新聚类都会复用，不会被下一次自动评分覆盖。候选桶和审核记录使用数据库锁，避免审核与下载认领并发冲突。

## AI 配置与视觉复核

### AI 供应商与用例

登录后进入 `/ai-settings` 管理 AI 配置。配置保存在数据库（迁移 `V20`），保存后立即生效，不需要重启服务：

- **供应商**：任意 OpenAI 兼容端点（OpenAI、Ollama、vLLM 等），范围为 `LOCAL` 或 `REMOTE`，并分别控制是否允许文本元数据、是否允许视觉输入、请求超时和并发上限。API Key 使用 `AI_CONFIG_MASTER_KEY` 做 AES-GCM 加密后入库，接口只返回 `hasApiKey`。
- **用例**：内置 `SUMMARY`（画廊摘要）、`TAG_TRANSLATION`（标签翻译）和 `VISUAL_DUPLICATE_REVIEW`（视觉重复复核）。每个用例可绑定供应商、模型、分析模式和提示词；保存新提示词会自动生成新版本，历史版本不会被覆盖。

`VISUAL_DUPLICATE_REVIEW` 支持三种分析模式：

| 分析模式 | 行为 |
| --- | --- |
| `EMBEDDING_ONLY` | 只比较本地 DINOv2 向量与感知哈希，不调用 LLM（默认） |
| `EMBEDDING_TEXT_LLM` | 本地向量判为“可能是变体”时，把数值证据和标题/标签交给文本 LLM 复核 |
| `VISION_LLM` | 在上述基础上再发送抽样页图片，需要供应商开启“允许视觉输入” |

### 视觉复核流程

1. 在「去重审核」页点击「AI 视觉复核」，或在「视觉去重」页手动指定两个 GID 发起。
2. 系统读取两侧已生成的页面感知哈希；再从归档中取出对应抽样页，缺向量时调用 `ai-service` 的 ONNX 模型生成并写入 `eh_gallery_page_embeddings`。
3. 按哈希距离配对采样页，计算向量余弦相似度、哈希相似度、匹配页比例和页序一致性，加权得出 0–1 的置信度。
4. 同一候选对已有 `QUEUED` 或 `RUNNING` 任务时直接复用，不会重复提交。
5. 任务状态与结果可在「视觉去重」页查看，也可调用 `GET /api/visual-dedup/ai-review/{jobId}`。

判定阈值取自用例配置的 `ambiguousMinSimilarity`（默认 `0.86`）和 `highSimilarity`（默认 `0.94`）：

| 结论 | 条件 |
| --- | --- |
| `SAME_CONTENT` | 向量相似度达到高阈值且采样页覆盖率 ≥ 60% |
| `POSSIBLE_VARIANT` | 向量相似度达到模糊下限，或哈希相似度 ≥ 0.82 且覆盖率 ≥ 35% |
| `DIFFERENT_CONTENT` | 未达到上述任何条件 |
| `INSUFFICIENT_EVIDENCE` | 没有可对齐的采样页 |

任务状态取值为 `QUEUED`、`RUNNING`、`COMPLETED`、`COMPLETED_WITH_WARNINGS`（本地判断成功但 LLM 复核失败）和 `FAILED`；失败原因写入 `last_error`。

### 限制与前置条件

- AI 结论只是审核证据：系统不会据此自动写入 `MATCH`、`DIFFERENT` 或 `VARIANT` 结论，本地向量判断的 `requiresHumanReview` 固定为 `true`。
- 复核会复用两侧画廊当前算法版本的页面视觉指纹；任一缺失或仅有旧版本时，会先从归档自动补算并保存，再继续分析。归档不可读或无法生成有效指纹时任务失败，原因写入 `last_error`。
- 复核依赖 `ai-service` 的本地向量模型：需要设置 `AI_EMBEDDING_ENABLED=true` 并让模型文件可读（Compose 已把 `./models` 只读挂载到 `/models`），否则任务会直接失败。
- `main-service` 调用 `ai-service` 的内部接口需要 `AI_INTERNAL_TOKEN`（至少 16 个字符），未配置时 ai-service 对这些接口返回 `503`。
- 修改 `AI_EMBEDDING_MODEL_VERSION`、更换 ONNX 权重或改动预处理方式后，旧向量视为失效并自动重算。

## Komga 扫描说明

文件上传后先标记为 `WAITING_KOMGA`，系统再触发并轮询 Komga。只有在目标 Library、`N8N_Update` 系列和数据库文件名（`[gid] 标题.cbz`）唯一匹配并取得 BookID，且幂等元数据更新成功后，才标记为 `IMPORTED`。多个精确候选、扫描接口失败或等待超时会标记为 `KOMGA_IMPORT_FAILED`，不会提前显示为已入库。

历史 Download Station 数据可能没有 `ComicInfo.xml`，且数据库文件名与后期重命名结果不一致。此时系统会在上述目标 Library 和系列范围内，使用 Komga 返回的物理 `name`/`url` 对严格的 `[gid] ` 前缀进行兜底匹配；不会用展示标题模糊匹配。若同一 GID 出现多个物理文件，仍进入人工复核，避免误认版本。

Komga 的扫描、媒体分析和数据库刷新是异步过程，因此“确认扫描命中”通常是整个链路中较慢的一段，这是正常现象。默认每 15 秒查询一次、最多 40 次（约 10 分钟），约 2 分钟仍未命中时会补触发一次扫描。

### Komga 入库复核（阶段二）

`KOMGA_IMPORT_FAILED` 记录会保存确认次数、最近原因和候选 BookID，可在前端“Komga 入库复核”页面查看。点击“仅重试 Komga”只重新触发扫描和入库确认，不会重新下载或覆盖已有缓存文件；重试期间状态回到 `WAITING_KOMGA`。

Komga 补偿流程不调用 AI 概述服务，避免 GPU 节点超时阻塞物理文件扫描。新画廊使用本地下载模式时，AI 简介仍会在 `ComicInfo.xml` 注入前生成；AI 失败只会造成简介缺省，不影响下载和 Komga 入库确认。

可通过 `eh-config.workflow` 下的以下配置调整等待策略；启用 `prod` profile 时可使用对应环境变量：

- `KOMGA_IMPORT_MAX_RETRIES`：最大轮询次数，默认 40。
- `KOMGA_IMPORT_POLL_INTERVAL_SECONDS`：轮询间隔秒数。

## 项目结构

```text
GalleryImport/
├── common/           # 二方库：跨服务契约、DO/DTO、判重归档与网络工具
├── main-service/     # Web/Service/Manager/DAO 分层的主服务与数据库迁移
├── scraper-worker/   # EH 搜索、元数据、封面指纹与下载直链
├── ai-service/       # 摘要、标签翻译、供应商调用及向量推理
├── 前端/              # Vue 3 管理界面，页面和组件按功能组织
├── models/           # DINOv2 ONNX 视觉模型（体积较大，已被 .gitignore 排除）
├── deploy/           # Prometheus、Grafana、Loki、Promtail 配置
├── Dockerfile
└── docker-compose.yml
```

模块划分沿用 [Spring PetClinic Microservices](https://github.com/spring-petclinic/spring-petclinic-microservices) 的可独立部署模块；模块内代码按《阿里巴巴 Java 开发手册（嵩山版）》六、工程结构 (一) 应用分层组织，上层只能依赖下层：

| 层 | 包 | 职责 |
| --- | --- | --- |
| Web 层 | `com.checker.web` | Controller、安全过滤器：访问控制、参数校验和响应包装，不直接访问 DAO |
| Service 层 | `com.checker.service` | 业务逻辑，含 Temporal 活动与工作流实现、复核与统计服务 |
| Manager 层 | `com.checker.manager` | 第三方平台（Komga、群晖、EH、AI 供应商）封装与通用能力下沉 |
| DAO 层 | `com.checker.dao` | MyBatis Mapper、SQL 片段组装与数据访问 |
| 领域模型 | `com.checker.model` | `dataobject`（DO）、`dto`、`vo`、`event`，供各层传输数据 |
| 契约（二方库） | `common` 的 `temporal` | 跨服务的 Temporal 活动与工作流接口，各服务实现同一契约 |

| 模块 | 代码归属 |
| --- | --- |
| `main-service` | `web.*` 暴露管理接口；`service.{rss,catalog,collection,dedupe,workflow,archive,komga,auth,ai,notification}` 承载业务与 Temporal 实现；`manager.{archive,komga,rss,ai,auth,notification,scraper,monitoring}` 封装外部系统；`dao.*` 访问 MySQL；`model.*` 存放 DO/DTO/VO。 |
| `scraper-worker` | `manager.{search,source}` 执行 EH 搜索、RSS 分页解析与封面指纹采集；`service.{activity,workflow}` 实现抓取活动与工作流。 |
| `ai-service` | `web.{ai,embedding}` 暴露内部接口；`service.{ai,embedding,activity}` 执行摘要翻译与向量推理；`manager.ai` 适配模型供应商。 |
| `common` | 共享 Temporal 契约、DTO/DO、检索参数、判重与归档工具、网络客户端；三个 Java 服务通过 HTTP 或 Temporal 协作。 |
| `前端` | `src/features/` 按功能组织页面、组件和接口。RSS、合集、画廊和 AI 设置各自维护 `api.js`，共用 HTTP 客户端。检索表单等跨功能代码在 `src/shared/`。 |

源站抓取结果通过 Temporal 以标签和指纹等小对象返回。归档文件由主服务直接下载、校验和上传。AI 服务执行模型推理，主服务负责归档采样、判重规则和审核记录。Java 测试放在对应模块的 `src/test/java` 业务包，包名与被测类保持一致。

## 技术栈

| 层级 | 技术 |
| --- | --- |
| 后端 | Java 17、Spring Boot 3.2.4、Spring Cloud、MyBatis-Plus |
| 编排 | Temporal Java SDK 1.31 |
| 数据 | MySQL、Flyway、Redis |
| 网络与存储 | OkHttp、SMBJ、SFTP |
| 前端 | Vue 3、Vite 5、Element Plus、Pinia、ECharts |
| AI | Spring AI（OpenAI 兼容）、ONNX Runtime + DINOv2 本地向量 |
| 接口文档 | springdoc-openapi 2.5（Swagger UI） |
| 可观测性 | Actuator、Prometheus、Grafana、Loki、Promtail、Zipkin |
| 基础设施 | Nacos、Docker Compose |

## 快速开始

生产环境 Docker 部署请参阅 [部署文档](./DEPLOYMENT.md)。

### 1. 前置依赖

- JDK 17
- Maven 3.9+
- Node.js 18+
- Docker 与 Docker Compose（容器部署时）
- 可访问的 MySQL、Temporal、Nacos、EHentai、群晖和 Komga

### 2. 配置环境变量

复制示例文件，并填写真实配置：

```bash
cp .env.example .env
```

Windows PowerShell：

```powershell
Copy-Item .env.example .env
```

主要配置分组：

| 分组 | 变量 |
| --- | --- |
| 基础设施 | `NACOS_SERVER_ADDR`、`DB_*`、`TEMPORAL_*`、`REDIS_*` |
| 应用安全 | `JWT_SECRET`、`ADMIN_USERNAME`、`ADMIN_PASSWORD_HASH`、`CORS_ALLOWED_ORIGINS` |
| EHentai | `EH_MEMBER_ID`、`EH_PASS_HASH`、`EH_SK`、`EH_STAR`、`PROXY_*` |
| 群晖 | `ARCHIVE_HOST_PATH`、`ARCHIVE_MOUNT_PATH`、`SYNOLOGY_*`、`SMB_*` |
| Komga | `KOMGA_URL`、`KOMGA_API_KEY`、`KOMGA_LIBRARY_ID` |
| 通知 | `NOTIFICATION_ADMIN_EMAIL`、`GRAPH_*` |
| 下载 | `DOWNLOAD_MODE`、`DOWNLOAD_TEMP_DIR` |
| 可观测性 | `ZIPKIN_URL`、`TRACING_SAMPLE_RATE`、`GRAFANA_ADMIN_PASSWORD` |

不要提交 `.env`。`JWT_SECRET` 应使用至少 32 字节的随机值，管理员密码应先生成 BCrypt 哈希后写入 `ADMIN_PASSWORD_HASH`。

### 3. Docker Compose 启动

```bash
docker compose up -d --build
```

Docker/Linux 直接挂载 Komga Library 时，设置 `ARCHIVE_HOST_PATH` 后使用：

```bash
docker compose -f docker-compose.yml -f docker-compose.mount.yml up -d --build
```

只挂载 Pixiv 小说书库时，在 `.env` 中设置 `PIXIV_ARCHIVE_HOST_PATH`，并在 Linux 上设置
`COMPOSE_FILE=docker-compose.yml:docker-compose.pixiv.mount.yml`；之后可继续使用
`bash deploy/up.sh`。从旧的独立 `galleryimport-pixiv` 项目迁移时，先按
[`DEPLOYMENT.md`](DEPLOYMENT.md) 中的迁移步骤核对挂载和密钥，再切换容器。

挂载路径可读写时优先使用本地文件系统，未配置时自动保留 SMB/SFTP 兼容路径。完整说明见 `DEPLOYMENT.md`。

启用完整可观测性组件：

```bash
docker compose --profile observability up -d --build
```

Grafana 会自动预置 Prometheus、Loki 和 `GalleryImport Monitoring` 大盘；登录管理前端后进入 `/monitoring` 即可直接打开。

默认端口：

| 服务 | 地址 |
| --- | --- |
| 管理前端 | `http://localhost:8002` |
| 后端 API | `http://localhost:8001` |
| Prometheus | `http://localhost:9090` |
| Grafana | `http://localhost:3000/d/galleryimport-monitoring/galleryimport-monitoring` |
| Zipkin | `http://localhost:9411` |
| Loki | `http://localhost:3100` |

MySQL、Temporal 和 Nacos 目前由外部环境提供，不在 `docker-compose.yml` 中创建。

### 4. 本地构建

后端：

```bash
mvn clean test
mvn clean package -DskipTests
```

前端：

```bash
cd 前端
npm ci
npm run build
```

## 数据库迁移

应用启动时由 Flyway 自动执行迁移，不需要手工创建表。

| 版本 | 内容 |
| --- | --- |
| V1 | 创建 `eh_galleries` 基础表 |
| V2 | 增加简介与查询索引 |
| V3 | 增加首版作品指纹与重复关系字段 |
| V4 | 增加增量同步检查点和更新时间 |
| V5 | 增加本地下载字节进度 |
| V6 | 增加候选键与去重算法版本（保留已发布迁移的校验兼容） |
| V7 | 增加持久化人工审核记录 |
| V8 | 升级为候选检索、并发锁与多信号评分判重 |
| V9 | 持久化 Komga 入库确认进度，增加失败复核与仅 Komga 补偿入口 |
| V10 | 将历史 ENUM 状态列升级为 VARCHAR，兼容 Komga 等新增状态 |
| V11 | 增加页面感知哈希、视觉匹配证据与历史刷新任务 |
| V12 | 修复 Komga 确认次数字段的默认值 |
| V13 | 持久化视觉指纹刷新失败记录 |
| V14 | 增加自定义画廊合集与合集成员表 |
| V15 | 扩展视觉刷新任务状态字段 |
| V16 | 增加群晖归档同步审核记录 |
| V17 | 增加归档封面匹配结果与状态 |
| V18 | 记录实际归档路径与 Series 同步签名 |
| V19 | 记录 Komga Series 清理路径和文件名 |
| V20 | 增加 AI 供应商、提示词版本、用例配置、页面向量与视觉复核任务表 |
| V21 | 增加抓取时间与首选版本组合索引，支持画廊检索及范围统计 |
| V22 | 持久化管理员密码覆盖值及凭据版本，支持改密后全部旧会话失效 |

迁移文件位于 `main-service/src/main/resources/db/migration/`。

## 管理页面

登录后可访问：

- `/dashboard`：整体状态与趋势。
- `/galleries`：画廊列表、状态、下载进度与详情。
- `/collections`：创建合集、维护成员、查看匹配建议并同步 Komga Series。
- `/dedupe-reviews`：重复候选人工审核。
- `/visual-dedup`：视觉指纹覆盖率、历史刷新状态与失败重试。
- `/ai-settings`：AI 供应商、模型、分析模式与提示词配置。
- `/archive-sync`：群晖存量归档扫描、封面匹配、同步与重新下载。
- `/komga-import-reviews`：Komga 入库失败查看与仅 Komga 补偿。
- `/operations`：抓取、重试等操作入口。
- `/monitoring`：Grafana 监控大盘。
- `/workflows`：Temporal 工作流列表、历史和终止操作。

## API 概览

主服务 API 统一位于 `/api`，除 `/api/auth/login` 外均要求 `Authorization: Bearer <token>`；业务响应使用 `{ code, msg, data, timestamp }` 包装。接口按功能分为：

- 认证：登录、注销与 Token 失效。
- 自动化：抓取导入、失败重试、邮件测试和 Komga 批处理。
- 数据查询：Dashboard、下载进度、画廊分页筛选、标签查询。
- 人工处置：去重审核、Komga 入库复核、视觉刷新失败重试、归档同步审核。
- 合集：合集 CRUD、成员维护、智能建议、Komga Series 同步。
- 运维：Temporal 工作流树、事件历史与终止操作。
- AI 配置：供应商与模型探测、用例分析模式、阈值与提示词版本。

完整的请求参数、请求体、响应字段、错误码和全部端点索引参见 [API_文档.md](./API_文档.md)。运行时可访问 `http://<host>:8001/swagger-ui.html` 查看由 springdoc 生成的交互式文档（JSON 为 `/v3/api-docs`），页面已内置 JWT Bearer 认证，填入 Token 即可直接调试。Spring Boot 还公开 `/actuator/health`、`/actuator/info` 和 `/actuator/prometheus`；其他 Actuator 端点需要管理员 JWT。

## 邮件通知

新启动的批处理流程只在所有已启动子流程完成后发送一封汇总邮件，内容包括计划数、启动数、完成状态分布和致命错误提示。单画廊流程中的逐条成功/失败邮件仅为旧 Temporal 历史兼容路径保留。

## 运维建议

- 不要使用 `docker compose down -v`，除非确认可以删除 Redis、Grafana 和下载缓存卷。
- 失败任务恢复前先保留 `download-cache`，否则会失去断点续传数据。
- Komga 长时间未命中时，依次检查群晖目标路径、Komga Library ID、文件是否已原子发布以及 Komga 扫描队列。
- 生产环境建议启用 Redis，以共享 JWT 黑名单和 AI 翻译缓存。
- 妥善备份 `AI_CONFIG_MASTER_KEY`：丢失或更换后，数据库中已保存的供应商 API Key 将无法解密，只能重新录入。
- 默认关闭 Zipkin 采样；启动 Zipkin 后再设置 `TRACING_SAMPLE_RATE`。

## 安全说明

- 仓库只保留变量名和示例值，不保存真实 Cookie、数据库密码、Graph 凭据或 NAS 凭据。
- 后端接口使用 JWT 鉴权，并支持 Redis 黑名单注销。
- 如果凭据曾进入 Git 历史，应立即轮换；仅从当前文件中删除并不能使旧凭据失效。

## RSS 订阅

进入「RSS 订阅」新建关键词订阅，或在「工作流操作」填写搜索条件后点击「保存为 RSS 订阅」。关键词、标签、分类排除码、语言、评分、页数和高级筛选共用同一套构造逻辑。

- 默认每 15 分钟检查，从订阅创建的当前分钟开始收取新发布画廊；可选补查最近 1–365 天历史（默认 7 天）。源站时间精度为分钟。
- RSSHub 当前搜索路由只有最新第一页。系统每 6 小时、检查间隔出现较大空缺、RSS 窗口完全变化或 RSS 拉取失败时，使用抓取 Worker 分页补查。每轮默认 10 页，达到上限后持久化游标并在下一轮继续。
- 「检查成功」只表示该轮完成；「覆盖至」仅在完整扫描到边界或源站末页后推进。「补查未完成」表示还有历史页面待扫描。
- 新 GID 按现有作品去重规则处理；同 GID 的标题/标签/评分变化不会重下。老画廊后来才符合条件的情况不属于新增监控范围，源站已删除的记录也无法保证补回。
- 归入合集前先匹配已有画廊：沿去重关系（含视觉证据与人工复核结论）或同一候选组的自动匹配找到既有版本时，归入合集的是既有画廊，不重复建立版本；需要人工确认的匹配先进入「重复项人工审核」，确认后再归位。匹配到的画廊已归属其他合集时保持原样；订阅未开启「归入画廊合集」时不改变任何归属。
- 「数据概览」的 RSS 维度展示订阅发现、满足条件、入库、匹配已有与归入合集的漏斗，以及按订阅的归位进度、待复核数量与近两周趋势。
- 命中记录按订阅与条件版本保存，下载任务全局按 GID 唯一。派发批次先入库，再用固定 Temporal Workflow ID 启动；进程重启或启动回执丢失后恢复同一批次。
- 自动失败恢复最多 5 个派发批次，使用递增退避。耗尽后可点「重试失败」；源站阻断需先修复凭据/配额再手动重试。Komga 失败仅补偿入库。
- 修改检索条件或历史范围会建立新版本和新的新增边界。暂停/删除停止新派发，已经派发的下载继续完成；启用「自动下载」后会处理此前仅收集的有效命中。
- 全局下载许可使用 MySQL 持久化，跨 RSS、手动及重试入口共用现有 `WORKFLOW_MAX_CONCURRENCY` 限额。旧 Temporal 历史仍走兼容分支，新启动的下载使用全局许可。无法确认工作流是否已结束时保留许可；终止任务在确认结束并经过 6 分钟宽限后回收。

下载结果仍按既有流程临时落盘、校验、注入 ComicInfo、上传群晖并确认 Komga 入库，不新增另一套下载器。

首次填写 `.env` 后可用 `bash deploy/up.sh`（Linux）或 `powershell -File deploy/up.ps1`（Windows）一键构建并启动，包括 RSSHub 和 Redis。详细配置与恢复说明见 [部署文档](DEPLOYMENT.md)。
