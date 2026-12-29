# GalleryImport 部署文档

本文以 Linux Docker 主机 10.10.10.175 为例，说明从 GitHub 部署当前 main 分支的完整流程。文档中的密码、Cookie、API Key 和数据库凭据只写入服务器上的 .env，不要提交到 Git。

## 1. 部署架构

docker-compose.yml 会启动以下容器：

| 容器 | 端口 | 作用 |
| --- | ---: | --- |
| eh-backend | 8001 | Spring Boot API、Temporal Worker、下载和 Komga 入库确认 |
| eh-scraper-worker | 8081 | EH 搜索、RSS 分页、画廊标签、封面指纹和下载直链 |
| eh-ai-service | 8082 | AI 摘要、翻译、模型供应商调用和向量推理 |
| eh-main-pixiv | 8003 | Pixiv 小说检索、归档和管理接口 |
| eh-pixiv-worker | 内部 | Pixiv 小说抓取活动 |
| eh-frontend | 8002 | Vue 管理页面和 Nginx API 反向代理 |
| eh-redis | 6379 | JWT 黑名单、AI 缓存、Pixiv 流量与代理设置，以及 RSSHub 缓存 |
| rsshub | 内部 1200 | EH 搜索 RSS 源；不向宿主机公开端口 |

MySQL、Temporal、Nacos、Synology 和 Komga 由外部环境提供，不由本 Compose 文件创建；Pixiv 小说使用 Komga 中独立的 Pixiv 书库，不要与 EH 书库混用。

升级 Java 服务时应使用同一版源码构建 `backend`、`scraper-worker`、`ai-service`、`main-pixiv` 和 `pixiv-worker`。主服务通过原有抓取队列把标签读取和源站封面采集交给 `scraper-worker`，分步更新时先切换抓取 Worker，再切换主服务；Pixiv 侧的 `main-pixiv` 与 `pixiv-worker` 通过 Temporal 队列 `pixiv-service-queue` 和 `pixiv-crawl-queue` 通信，两端也应同版本更新，避免活动方法签名或载荷不一致。

默认会创建三个持久卷：

- download-cache：本地下载断点文件和失败重试缓存。
- redis-data：Redis AOF 数据。
- grafana-data：可选 Grafana 数据。

不要使用 docker compose down -v，否则会删除这些卷。

## 2. 主机准备

登录服务器：

~~~bash
ssh angelina@10.10.10.175
~~~

确认 Docker、Compose 和 Git 可用：

~~~bash
docker --version
docker compose version
git --version
~~~

创建部署目录并获取代码：

~~~bash
sudo mkdir -p /opt
sudo chown -R "$USER":"$USER" /opt
cd /opt

if [ -d GalleryImport/.git ]; then
  cd GalleryImport
  git fetch origin
  git switch main
  git pull --ff-only origin main
else
  git clone https://github.com/AngelinaLain/TemporalForJavaInEHDownload.git GalleryImport
  cd GalleryImport
fi
~~~

如果服务器上已有旧版容器，先查看其来源，确认不要影响其他项目：

~~~bash
docker ps -a --format 'table {{.Names}}\t{{.Image}}\t{{.Status}}'
docker inspect eh-backend --format '{{index .Config.Labels "com.docker.compose.project"}}' 2>/dev/null || true
~~~

如果旧容器就是本项目的 Compose 容器，升级时使用 docker compose down --remove-orphans 即可；该命令不会删除卷。若旧容器不是当前 Compose 创建的，必须先确认后再停止同名的旧容器，否则新容器会因名称或端口冲突无法启动。

## 3. 配置 .env

首次部署：

~~~bash
cd /opt/GalleryImport
cp .env.example .env
chmod 600 .env
nano .env
~~~

至少填写以下配置：

| 配置 | 说明 |
| --- | --- |
| NACOS_SERVER_ADDR | Nacos 地址，例如 10.10.10.175:8848 |
| DB_HOST、DB_PORT、DB_NAME、DB_USERNAME、DB_PASSWORD | MySQL 连接信息 |
| TEMPORAL_HOST、TEMPORAL_PORT | Temporal 地址，默认端口 7233 |
| JWT_SECRET | 至少 32 字节的随机字符串 |
| ADMIN_USERNAME、ADMIN_PASSWORD_HASH | 管理员账号和 BCrypt 密码哈希 |
| EH_MEMBER_ID、EH_PASS_HASH、EH_SK、EH_STAR | EHentai Cookie 参数 |
| KOMGA_URL、KOMGA_API_KEY、KOMGA_LIBRARY_ID | Komga 连接信息 |
| KOMGA_PUBLIC_URL（可选） | 浏览器点击“一键打开 Komga”时使用的局域网或反代地址；留空时使用 KOMGA_URL |
| PIXIV_KOMGA_LIBRARY_ID | 使用 Pixiv 小说功能时必填，必须是 Komga 中独立的 Pixiv 书库，不能填 EH 书库 |
| PIXIV_KOMGA_SERIES_STRATEGY（可选） | Pixiv 系列目录策略，默认 `BY_AUTHOR_OR_SERIES` |
| PIXIV_ARCHIVE_HOST_PATH / PIXIV_ARCHIVE_MOUNT_PATH | Pixiv 书库直接挂载时使用（如 `/mnt/n8n_bot/pixiv_fiction` 与 `/data/archive-pixiv`）；走 SMB/SFTP 时留空 |
| PIXIV_SFTP_*（可选） | 远端 SFTP 归档；与 SMB 二选一 |
| SYNOLOGY_* 或 SMB_* | 群晖上传参数 |
| NOTIFICATION_ADMIN_EMAIL、GRAPH_* | 汇总邮件参数，不启用邮件时可留空 |
| NOTIFICATION_APP_URL（可选） | 邮件中的系统入口，填写浏览器能访问的前端地址；留空时隐藏系统入口按钮 |
| NOTIFICATION_TIME_ZONE（可选） | 邮件展示时区，默认 `Asia/Shanghai`，时间旁会显示时区与 UTC 偏移 |
| AI_BASE_URL、AI_API_KEY、AI_MODEL | ai-service 调用 OpenAI 兼容服务的兜底配置 |
| AI_CONFIG_MASTER_KEY | 加密数据库内供应商 API Key、Pixiv refresh token 与 Temporal 加密载荷，至少 16 个字符；`backend`、`main-pixiv`、`pixiv-worker` 三处须一致，勿与 JWT_SECRET 复用 |
| AI_INTERNAL_TOKEN | main-service 调用 ai-service 内部接口的令牌，至少 16 个字符 |
| AI_EMBEDDING_* | V3 归档索引与 AI 复核的本地 DINOv2 模型及 CPU 降级配置 |

Compose 内的服务不能用 localhost 访问宿主机服务。若 MySQL、Nacos、Temporal 或 Komga 在 10.10.10.175 上运行，应填写 10.10.10.175；如果 Redis 使用 Compose 自带容器，建议设置：

~~~dotenv
REDIS_HOST=redis
REDIS_PORT=6379
DOWNLOAD_MODE=local
DOWNLOAD_TEMP_DIR=/data/download-cache
KOMGA_IMPORT_MAX_RETRIES=40
KOMGA_IMPORT_POLL_INTERVAL_SECONDS=15
~~~

`REDIS_DB` 会同时被主服务与 Pixiv 服务读取：共享代理与两侧速率设置都保存在同一个 Redis 库中，DB 不一致时会出现「保存成功但另一侧不生效」的现象。Compose 默认让 `main-pixiv` 与 `backend` 使用同一个 `.env`，保持默认即可。

`KOMGA_URL` 供后端请求 Komga API，`KOMGA_PUBLIC_URL` 供用户浏览器跳转；两者可以不同。例如后端使用 Docker 服务名，而浏览器使用主机地址：

~~~dotenv
KOMGA_URL=http://komga:25600
KOMGA_PUBLIC_URL=http://10.10.10.175:25600
~~~

反向代理部署在子路径时，可设置为 `https://reader.example.com/komga`。不要在这两个 URL 中写入用户名、密码或 API Key；服务端凭据单独保存在 `KOMGA_API_KEY`，不会添加到浏览器跳转链接中。链接使用已记录的 `komgaBookId`，浏览器仍需登录 Komga 或具有对应的访问权限。

生成 BCrypt 管理员密码哈希的一种方式：

~~~bash
docker run --rm httpd:2.4-alpine htpasswd -bnBC 12 '' '请替换为管理员密码' | cut -d: -f2-
~~~

将输出写入 .env 的 ADMIN_PASSWORD_HASH。密码中若包含特殊字符，编辑 .env 时要注意转义；不要把真实密码写入命令历史或聊天记录。

登录后的账号菜单支持“修改密码”，需验证当前密码。V22 将新 BCrypt 哈希及凭据版本保存在数据库，改密后所有旧会话失效，需要重新登录。`ADMIN_PASSWORD_HASH` 仅作为没有数据库覆盖记录时的初始凭据；修改环境变量或重启不会覆盖已修改的密码。凭据表属于持久数据库数据，备份时应与业务表一起保留。账号存储不可用时认证失败关闭，不会退回初始密码。

全局字体可从顶部 `Aa` 按钮、账号菜单的“字体与显示”或侧栏底部“显示与账户设置”调整。提供小号（90%）、标准（100%）、大号（115%）、特大（130%）四档，立即应用，可恢复标准；偏好保存在当前浏览器，刷新后继续使用，不会修改服务端配置。表格、输入框、弹层和系统内图表同步调整文字；嵌入的 Grafana 等独立监控页面保留各自字号。

校验 Compose 配置：

~~~bash
docker compose config --quiet
~~~

### Docker 直接挂载 Komga Library（推荐）

如果 Docker 主机本身就是群晖，或已经通过 NFS/CIFS 挂载了群晖目录，可让后端直接读写该目录，避免 SMBJ/SFTP 连接开销。`ARCHIVE_HOST_PATH` 必须指向 Komga 当前 Library 的根目录（也就是现有 `N8N_Update` CBZ 所在目录），例如：

~~~dotenv
ARCHIVE_HOST_PATH=/volume1/n8n_bot/EHentai
~~~

若 Docker 运行在另一台 Linux 主机，可先把群晖目录挂载到例如 `/mnt/komga-library`，再设置：

~~~dotenv
ARCHIVE_HOST_PATH=/mnt/komga-library
~~~

使用挂载覆盖文件启动：

~~~bash
docker compose -f docker-compose.yml -f docker-compose.mount.yml config --quiet
docker compose -f docker-compose.yml -f docker-compose.mount.yml up -d --build --remove-orphans
docker compose exec backend sh -c 'test -r /data/komga-library && test -w /data/komga-library'
~~~

容器内固定使用 `/data/komga-library`。路径可读写时应用自动优先使用本地文件系统；没有使用该覆盖文件或挂载不可用时，继续回退到 SMB/SFTP。Komga 与后端必须挂载同一个实际目录。

### 只挂载 Pixiv 小说书库

EH 画廊仍走 SMB/SFTP、而 Pixiv 小说书库已挂载到 Docker 主机时，使用 `docker-compose.pixiv.mount.yml`。例如，服务器上的现有小说书库为 `/mnt/n8n_bot/pixiv_fiction`：

~~~dotenv
PIXIV_ARCHIVE_HOST_PATH=/mnt/n8n_bot/pixiv_fiction
PIXIV_KOMGA_LIBRARY_ID=已有的 Pixiv 专用 Komga Library ID
COMPOSE_FILE=docker-compose.yml:docker-compose.pixiv.mount.yml
~~~

以上三项写入服务器的 `.env`。`COMPOSE_FILE` 让后续 `bash deploy/up.sh` 和普通 `docker compose` 命令都沿用小说目录挂载。若 EH 与 Pixiv 两处书库均直接挂载，则继续使用 `docker-compose.mount.yml`，它包含两处挂载；不要同时加载两个挂载覆盖文件。

### 从独立 Pixiv 项目迁移

旧 `galleryimport-pixiv` 项目和主 `galleryimport` 项目使用相同的 `eh-main-pixiv`、`eh-pixiv-worker` 容器名，不能同时启动。迁移前先在主项目 `.env` 设置上述 Pixiv 挂载，并确认 `AI_CONFIG_MASTER_KEY`、`TEMPORAL_HOST`、`REDIS_DB`、`PIXIV_KOMGA_LIBRARY_ID` 与旧 Pixiv 容器使用的值一致；密钥改变会导致既有账号密文及未结束的 Temporal 工作流无法解密。原有代理地址可以暂留在 `.env`，之后可在前端一级菜单“流量与代理”页保存共用代理，并分别调整 EH 和 Pixiv 的请求速率。

在旧容器仍运行时，先校验主项目配置并构建新镜像：

~~~bash
unset COMPOSE_FILE
docker compose config --quiet
docker compose config --format json | python3 -c 'import json,sys; c=json.load(sys.stdin); print(c["name"], next(v["source"] for v in c["services"]["main-pixiv"]["volumes"] if v["target"]=="/data/archive-pixiv"))'
docker compose build main-pixiv pixiv-worker
docker inspect -f '{{.Name}} {{index .Config.Labels "com.docker.compose.project"}}' eh-main-pixiv eh-pixiv-worker
~~~

确认两行都显示 `galleryimport-pixiv`、新配置的 `PIXIV_ARCHIVE_HOST_PATH` 指向旧容器挂载的同一书库后，执行一次切换。先列出旧项目容器，核对后仅移除带该项目标签的容器（包括旧 Watchtower）；不会删除小说目录、数据库或 Docker 卷：

~~~bash
docker ps -a --filter label=com.docker.compose.project=galleryimport-pixiv --format 'table {{.Names}}\t{{.Status}}'
docker ps -aq --filter label=com.docker.compose.project=galleryimport-pixiv | xargs -r docker rm -f
docker compose up -d redis rsshub backend scraper-worker ai-service main-pixiv pixiv-worker frontend
docker inspect -f '{{.Name}} {{index .Config.Labels "com.docker.compose.project"}}{{range .Mounts}}{{if eq .Destination "/data/archive-pixiv"}} {{.Source}} -> {{.Destination}}{{end}}{{end}}' eh-main-pixiv
docker compose ps
~~~

`eh-main-pixiv` 此时应属于 `galleryimport`，且 `/data/archive-pixiv` 应来自迁移前的同一宿主机目录。之后统一使用 `bash deploy/up.sh`；主项目的 `pixiv-worker` 从本仓库构建，不再由旧独立项目的 Watchtower 更新。

画廊图片预览优先读取已挂载的本地 CBZ/ZIP，其次读取已关联的 Komga 图库，封面采用相同策略。预览不会访问 EH 源站，因此源站画廊丢失不会影响已有本地图片的浏览。上面的 SMB/SFTP 回退适用于原有归档读写流程；预览不会为了翻页从 SMB/SFTP 复制整本归档。没有可读归档且 Komga 未关联或不可用时，界面会提示先完成入库，或检查归档挂载与 Komga 书籍关联。

已入库但预览不可用时，先查看预览面板的“本地图片检测结果”。归档移动到其他系列目录后，预览会使用短缓存的 GID 目录索引重新定位唯一文件；若 Komga 重扫替换了 Book ID，则按 GID／标题词召回候选，并用物理文件名或 URL 中的 GID／一致文件名确认，不只凭相似标题匹配，也不会自动修改数据库。多个候选、挂载权限、Komga 凭据或书籍分析等问题会分别显示诊断。修复配置或移动文件后，点击始终可见的“重新检测本地图片”按钮，清除该画廊的预览元数据与来源缓存，并重建本地定位索引；此操作只读，不重新下载图片或改写归档。

### 邮件通知样式与内容

邮件统一使用中文任务报告模板，包含结果级别、任务概况、状态分布、需关注事项、画廊明细和任务身份。新批次报告用本批结束时的真实快照统计全部状态，最多展示 30 条明细，优先展示失败、不完整、待审核和等待入库的画廊；省略数量会明确标出。标题、GID、评分、页数、文件大小、版本关系和可用原因按实际记录展示，缺少失败原因时会提示到流程监控查看，不推测原因。

可选配置：

~~~dotenv
# 填写实际前端地址，可保留反向代理的子路径；不要填写后端 API 地址或含登录凭据的 URL。
NOTIFICATION_APP_URL=http://10.10.10.175:前端端口
NOTIFICATION_TIME_ZONE=Asia/Shanghai
~~~

未设置系统入口时，画廊明细可使用 `KOMGA_PUBLIC_URL`（回退 `KOMGA_URL`）生成已关联书籍的跳转；未关联或地址不合法则不展示链接。邮件不加载源站封面或远程图片。错误正文中的凭据、原始请求链接和常见内部路径会被隐藏。

通知仍由后台异步发送。旧工作流与纯文本告警继续使用统一模板，新批次内容通过 Temporal 版本标记逐步启用；无需清理工作流历史或数据库。旧单条通知只有明确 GID 或已知单本工作流身份时才补充当前画廊概况，并标明它是发信时的当前记录，不按标题或“最近记录”猜测。补充查询失败时仍发送原告警。

代码更新后重建后端使模板生效；修改环境变量后需重新创建后端容器。模板示例在 `docs/email-previews/`，均为虚构数据。要验证真实送达，可主动使用系统“发送测试邮件”功能；提交成功只代表进入后台队列，送达以收件结果和后台日志为准。

### AI 视觉复核（可选）

`ai-service` 默认不加载模型文件。按以下步骤启用本地 DINOv2 和 CPU 降级。

1. 确认仓库 `models/` 目录存在视觉模型（默认 `dinov2-small-ONNX_int8.onnx`）。Compose 已把 `./models` 只读挂载到容器内 `/models`。
2. 在 `.env` 中补充：

~~~dotenv
AI_EMBEDDING_ENABLED=true
AI_EMBEDDING_MODEL_PATH=/models/dinov2-small-ONNX_int8.onnx
AI_EMBEDDING_MODEL_VERSION=dinov2-small-int8-v1
AI_CONFIG_MASTER_KEY=<至少 16 个字符的随机字符串>
AI_INTERNAL_TOKEN=<至少 16 个字符的随机字符串>
~~~

`AI_INTERNAL_TOKEN` 少于 16 个字符时，ai-service 会对向量与动态模型接口直接返回 503，视觉复核任务必然失败。更换 ONNX 权重或预处理方式后必须同时修改 `AI_EMBEDDING_MODEL_VERSION`，旧向量会自动失效并重算。

若使用 Image AI v1.2，在仓库根目录单独创建 `.env.image-ai`。Compose 和 IDE 仅为 `ai-service` 加载这个文件，文件已排除在 Git 和镜像构建上下文之外。保留上方本地模型配置用于 CPU 降级。分别部署时，请只给 `ai-service` 注入下列变量。

~~~dotenv
IMAGE_AI_ENABLED=true
IMAGE_AI_BASE_URL=http://<内网主机>:8000
IMAGE_AI_API_KEY=<Image AI 密钥>
IMAGE_AI_TIMEOUT_SECONDS=20
IMAGE_AI_CLIP_ENABLED=true
~~~

地址不带 `/v1` 或 `/docs`。服务会带上 `X-API-Key` 请求 `/v1/info`。仅在受信任网络中使用 HTTP，跨网部署请配置 HTTPS。支持 384 维 DINOv2-small 和 512 维 CLIP。升级时先部署 `ai-service`，再部署 `main-service`（Flyway V29）和前端。仅使用本地 ONNX 时将 `IMAGE_AI_ENABLED` 设为 `false`。

视觉算法 V3 启用后，本地导入、群晖 Download Station 归档和历史补全都会自动使用配置的推理服务。开启 Image AI 会将抽样缩略图发送到该地址。升级保留 V2 哈希和既有审核记录，不自动扫描库存。建议先在「视觉去重」补全两本并对照，确认模型来源和 CLIP 标签后再按需补全历史库存。

在“视觉去重”页提交两个已归档 GID，结果会显示 DINOv2 来源、模型版本和 CLIP 分类。DINOv2 使用 224×224 PNG，CLIP 使用保留比例、长边最多 512 像素的 PNG。缩略图不含原文件名，每批最多 16 张。GPU 服务忙时按 `Retry-After` 最多等待 5 秒并重试一次。DINOv2 远端请求失败后对整对画廊使用 CPU。本地与远端各自缓存，下次任务重新检测 GPU。CLIP 只提供参考标签，不参与去重。

默认的 `EMBEDDING_ONLY` 不调用 LLM。若另行启用视觉 LLM，向 LLM 发送图片仍需供应商和用例同时授权。AI 结论仅作为人工审核证据。Image AI 的开关独立于 LLM 传图权限。

## 4. 首次启动和升级

先构建镜像，再启动容器：

~~~bash
cd /opt/GalleryImport
docker compose build --pull
docker compose up -d --remove-orphans
~~~

后续升级通常只需：

~~~bash
cd /opt/GalleryImport
git fetch origin
git switch main
git pull --ff-only origin main
docker compose build --pull
docker compose up -d --remove-orphans
~~~

应用启动时会自动执行 Flyway 数据库迁移。主服务当前已推进到 `V29__gallery_visual_index.sql`，Pixiv 服务使用独立历史表 `pixiv_flyway_schema_history`，已推进到 `V4__pixiv_import_events.sql`。两套迁移都随容器启动自动执行，不要手工重复执行迁移 SQL。

### 去重策略设置

升级前后端后，在“去重审核 → 去重参数”调整人工审核起点、自动同作起点、标题近似门槛和视觉证据条件。默认分别为 65 分、85 分、88%，视觉默认容差 18、至少匹配 3 页、覆盖率 70%、画质分差 3%。保存到数据库后无需重启，多实例在下一次业务操作读取新值；同一次操作使用固定参数快照。

相同作品键仍需比较实际元数据。明确章节编号冲突或页数至少相差一倍的候选会暂缓自动合并，人工确认的结论继续优先。参数保存不会批量改写历史去重关系。调参后可点击审核卡片的“更新视觉证据”，按新条件重比已有指纹，无需强制重算归档；视觉证据不会单独自动合并画廊。AI 向量分析的模型及阈值继续在“AI 设置”管理。

### 本次画廊检索、图片预览和数据概览更新

本次功能涉及前端和后端，只有 `git pull` 或重启旧容器不会更新已构建镜像。在本地变更已经提交并推送到远端、服务器也已拉取对应提交后，可只重建这两个服务：

~~~bash
docker compose build backend frontend
docker compose up -d --no-deps backend frontend
~~~

如果当前使用归档挂载覆盖文件，更新时也要保留相同的 Compose 文件组合，避免重建后丢失挂载：

~~~bash
docker compose -f docker-compose.yml -f docker-compose.mount.yml build backend frontend
docker compose -f docker-compose.yml -f docker-compose.mount.yml up -d --no-deps backend frontend
~~~

本次增加的 `KOMGA_PUBLIC_URL` 是可选配置，不改变 Temporal 工作流载荷类型；这组检索/预览/概览改动不要求同步重建其余 Java Worker。V21 为画廊列表新增 `(crawled_at,gid)` 与 `(duplicate_of_gid,crawled_at,gid)` 索引，迁移通过 `information_schema` 检查避免重复创建；首次升级的大表建索引可能耗时，应观察后端 Flyway 日志等待启动完成。通用升级仍可使用上文的全服务构建。容器更新完成后用浏览器强制刷新页面。

### Pixiv 小说服务升级

Pixiv 侧只重建以下四个容器；`main-pixiv` 与 `backend` 应使用同一版源码，否则共享的 `common` 契约（如 `PixivCrawlActivity` 的字段与活动名）可能不一致：

~~~bash
docker compose build backend main-pixiv pixiv-worker frontend
docker compose up -d --no-deps backend main-pixiv pixiv-worker frontend
~~~

升级前确认 `.env` 中的 `AI_CONFIG_MASTER_KEY` 与上次一致：它同时加密 AI 供应商密钥、Pixiv refresh token 与 Temporal 载荷。改动该值会导致既有 Pixiv 账号需要重新授权，未结束的 Pixiv 工作流也会解密失败。`pixiv-worker` 首次启动前需要已配置 `TEMPORAL_HOST`/`TEMPORAL_PORT`、Redis 连接，以及本地挂载目录（`PIXIV_ARCHIVE_MOUNT_PATH`）或 SMB/SFTP 之一。

Pixiv 迁移使用独立历史表，升级后端不会改动 Pixiv 表；反之升级 `main-pixiv` 也不会触发 EH 迁移。若日志出现 `pixiv_flyway_schema_history` 相关错误，先确认数据库账号有建表权限，再检查 `DB_NAME` 是否仍指向同一个库。

查看启动状态：

~~~bash
docker compose ps
docker compose logs --tail=200 backend
docker compose logs --tail=100 frontend
~~~

## 5. 部署验收

在服务器上执行：

~~~bash
curl -fsS http://127.0.0.1:8001/actuator/health
curl -fsS http://127.0.0.1:8003/actuator/health
curl -I http://127.0.0.1:8002/
~~~

浏览器访问：

~~~text
http://10.10.10.175:8002
~~~

使用 .env 中的管理员账号登录。登录后重点检查：

1. /dashboard 能读取多维统计，按时间、状态、版本、合集筛选，日/周/月时间线及图表点击钻取能保留对应查询范围。
2. /galleries 能组合关键词、标签、评分/页数/体积和合集条件检索；列表显示“合集/独立画廊”及合集名称。该类型表示本地归组关系，不是内容题材。
3. /komga-import-reviews 能打开 Komga 入库复核页面。
4. /ai-settings 能加载供应商与用例列表（新增 AI 配置时重点检查）。
5. 发起一个小画廊测试，确认本地下载、ComicInfo.xml 注入、群晖上传和 Komga 扫描链路正常。
6. 检查 eh-backend 日志中 Flyway、Temporal Worker 和 Nacos 注册均无错误。
7. 需要接口调试时访问 http://10.10.10.175:8001/swagger-ui.html。
8. /tag-network 的“标签数量”可选择“全部标签 · 按需探索”；确认加载进度、取消、分类筛选和侧栏分页可用，点击标签后才请求关联，关联数超过 100 时提示实际总数。
9. 顶部 `Aa` 调整字体后，检查表格、筛选输入框与设置弹层同步变化，刷新仍保留选择；账号菜单修改密码成功后重新登录。
10. /pixiv-accounts 能发起 OAuth：打开授权链接登录后把回调地址贴回页面，账号应显示为 `ACTIVE` 并回填 Pixiv 用户 ID；点“校验”应能再次通过。
11. /pixiv-search 用小范围条件检索一次并导入单篇作品：/pixiv-library 中状态应从 `FETCHING` 变为 `IMPORTED`，归档目录出现 `[pixiv-{novelId}] …epub`，Komga 的 Pixiv 书库出现对应书目并回写 `komgaBookId`。
12. /pixiv-traffic 能读到 EH 速率、Pixiv 速率与共享代理；保存后页面提示约 2 秒生效，可用 `docker exec eh-redis redis-cli -n 1 HGETALL pixiv:traffic:settings:v1` 确认写入（`-n` 后的库号以 `.env` 的 `REDIS_DB` 为准）。
13. /rss-subscriptions 能新建订阅并“预览”到条目；`docker compose logs rsshub` 无代理认证或 403 报错。

Komga 扫描是异步的，确认命中可能需要数分钟。默认每 15 秒轮询一次，最多 40 次；失败记录可在“Komga 入库复核”页面执行“仅重试 Komga”，不会重新下载文件。

图片预览可在有可读本地归档或已关联 Komga 的画廊上检查：列表首次加载不应批量请求封面；停留在一行满 1 秒后出现封面与 GID、评分等信息；点击标题后可按 `10/20/50/100` 张分页，可视区域内的缩略图才加载，点击单张再读取原图；关闭预览后停止未完成加载。即使 EH 源站画廊已经丢失，本地预览仍应可用；本地没有图片时应显示说明，不自动请求源站。已关联 Komga 的记录应能跳转到浏览器可访问的书籍页面。

悬停封面或其他后台图片失败时，应保留当前页面与登录凭据；缺图或 Komga 权限问题不等于系统账号登出。服务端媒体错误应保持 `404/502` 等原状态，正常业务接口返回真正的 `401` 时仍应要求重新登录。预览没有图片时检查诊断列表及“重新检测本地图片”按钮，再确认图库挂载和 Komga API Key，而非反复重新登录。

预览使用前端最多 4 个图片请求、后端最多 6 个并发操作，并限制单张原图为 25 MiB、缩略图最长边为 300px。缩略图和图片源索引采用有界缓存；概览统计同一筛选组合缓存 30 秒。本地存储读取或 Komga 响应速度仍会影响实际等待时间；预览并发已满时 HTTP `429` 可稍后重试。

全部标签由 `/api/dashboard/tag-network?limit=0&offset=0&pageSize=500` 首包创建固定 5 分钟的目录快照。后续页同时传回 `snapshotId` 和 `nextOffset`，保持作品关键词不变，直到 `hasMore=false`；顺序和总数在快照内固定，分页不会续期。缺少快照、过期、被逐出或关键词不符会返回业务 `400` 并要求重新加载，前端会校验分页完整性。单快照估算预算 32 MiB，总快照预算 64 MiB；超过单快照预算会明确提示缩小作品标题范围，不会静默截断标签。

前端采用 Canvas 与视口裁剪，侧栏每页 50 项；点击标签后通过 `/api/dashboard/tag-network/neighbors` 读取直接关联，默认最多返回 100 个并保留 `totalConnections/truncated` 信息。高频网络和按需关联缓存 30 秒，不预先计算全部标签的两两连接。标签很多时初次聚合和传输仍需要时间，可先按作品标题收窄范围；取消加载会保留上一次成功的图谱。

### 刷新数据库中的 Komga 关联 ID

在“Komga 入库复核”页面上方使用“刷新数据库中的 Komga ID”。可输入 `1553036` 等指定 GID（最多 1000 个），留空则检查所有已有关联或已入库的记录；点击“刷新失效 ID”启动后台任务，查看进度、已更新/有效/未找到/多个候选/冲突/失败计数及新旧 ID 明细，也可停止任务。有效关联不逐条列出，变更与异常明细最多显示 200 条，计数仍包含全部结果。

功能使用当前 `KOMGA_URL`、`KOMGA_API_KEY` 和可选 `KOMGA_LIBRARY_ID`，先读取完整物理文件索引，再仅将失效或缺失且唯一匹配的 ID 写回数据库；未找到和歧义保留原值。不会删除文件、修改下载状态、重新下载或请求源站。更新使用原 ID、文件名及目录条件防止覆盖其他任务的并发变更，并清除相应画廊的预览缓存。读取索引失败或不完整时不开始写库；任务中途停止或失败时，已经提交的更新会保留。

此功能无新增数据库迁移；部署需重建前端与后端。任务在用户点击后启动，升级不会自动批量修改关联。当前实例只允许一个任务，进度保存在进程中，重启后清除；数据库中已完成的更新持久保留。

## 6. 可选监控组件

启动 Prometheus、Grafana、Loki、Promtail 和 Zipkin：

~~~bash
docker compose --profile observability up -d
~~~

访问地址：

| 组件 | 地址 |
| --- | --- |
| Grafana | http://10.10.10.175:3000 |
| Prometheus | http://10.10.10.175:9090 |
| Loki | http://10.10.10.175:3100 |
| Zipkin | http://10.10.10.175:9411 |

Prometheus 只抓取 `backend:8001`、`scraper-worker:8081` 与 `ai-service:8082` 的 `/actuator/prometheus`。`main-pixiv` 仅暴露 `health` 和 `info`，因此不在抓取列表中，健康检查使用 `http://127.0.0.1:8003/actuator/health`；Pixiv 的运行状态可在 /pixiv-library 与作品事件中查看。

## 7. 持久卷与备份

查看卷：

~~~bash
docker volume ls | grep -E 'download-cache|redis-data|grafana-data'
~~~

下载缓存上传成功后会删除对应 GID 的工作目录；上传失败或重试时会保留缓存。升级时不要删除 download-cache 卷，否则会失去断点续传和失败重试数据。

可在维护窗口备份下载缓存：

~~~bash
mkdir -p backups
DOWNLOAD_VOLUME=$(docker volume ls --format '{{.Name}}' | awk '/download-cache$/ {print; exit}')
test -n "$DOWNLOAD_VOLUME"
docker run --rm \
  -v "$DOWNLOAD_VOLUME:/data:ro" \
  -v "$PWD/backups:/backup" \
  alpine tar czf /backup/download-cache-$(date +%Y%m%d-%H%M%S).tar.gz -C /data .
~~~

同时备份：

- /opt/GalleryImport/.env（使用受限权限保存，不要上传公共位置）。
- MySQL 数据库，尤其是 eh_galleries、eh_dedupe_reviews、AI 配置相关表（ai_provider_configs、ai_use_case_configs、ai_prompt_versions）、Pixiv 相关表（pixiv_accounts、pixiv_novels、pixiv_collections、pixiv_subscriptions、pixiv_import_events）和两套迁移历史表（flyway_schema_history、pixiv_flyway_schema_history）。
- .env 中的 AI_CONFIG_MASTER_KEY：它丢失后数据库里的供应商 API Key、Pixiv refresh token 以及未结束的 Temporal 加密载荷都无法解密，只能重新录入或重新授权。
- Pixiv 小说书库（`PIXIV_ARCHIVE_HOST_PATH` 指向的宿主机目录）或 SMB/SFTP 远端目录；它不是 Docker 卷，`docker compose down -v` 不会也无法保护它。
- Redis 数据（如果需要保留登录黑名单或 AI 缓存）。

## 8. 常用运维命令

~~~bash
# 查看所有服务状态
docker compose ps

# 实时查看后端日志
docker compose logs -f --tail=200 backend

# 查看 Pixiv 服务与抓取 Worker 日志
docker compose logs -f --tail=200 main-pixiv pixiv-worker

# 重启单个服务
docker compose restart backend
docker compose restart main-pixiv

# 停止服务但保留卷
docker compose stop

# 停止并移除容器、网络，但保留卷
docker compose down --remove-orphans

# 查看资源使用情况
docker stats
~~~

## 9. 常见问题

### 后端反复重启

~~~bash
docker compose logs --tail=300 backend
~~~

优先检查 .env 中 MySQL、Temporal、Nacos、JWT 和管理员密码哈希是否完整；再从容器内确认目标地址和端口可达。

### 前端页面打开但 API 返回 502

确认后端容器运行正常，并检查两个容器在同一个 Compose 网络：

~~~bash
docker compose ps
docker compose logs --tail=100 frontend backend
~~~

前端 Nginx 通过 Compose 服务名 backend:8001 代理 /api/，不要把 Nginx 配置改成宿主机 localhost。

### Komga 长时间没有入库

检查 KOMGA_URL、KOMGA_API_KEY、KOMGA_LIBRARY_ID，确认后端容器可以访问 Komga，并确认目标目录已被 Komga Library 扫描。系统要求文件名精确匹配 [gid] 标题.cbz，目标系列默认是 N8N_Update。失败记录可在 /komga-import-reviews 中查看最近原因和候选 BookID。

### Pixiv 导入一直停在 FETCHING 或 PACKAGING

先确认 `pixiv-worker` 在线并已注册到 `pixiv-crawl-queue`：

~~~bash
docker compose ps pixiv-worker
docker compose logs --tail=200 pixiv-worker
~~~

若容器反复重启，多半是 `AI_CONFIG_MASTER_KEY` 缺失或不足 16 字符、`TEMPORAL_HOST` 不可达。Worker 正常时再检查 /pixiv-accounts 的账号状态与冷却时间，以及 /pixiv-traffic 中的代理是否可用。

### Pixiv 归档失败或 Komga 没有书目

日志中搜索 `Pixiv 归档失败：`。逐个确认：`PIXIV_ARCHIVE_MOUNT_PATH`（或 SMB/SFTP）目录可写、`PIXIV_KOMGA_LIBRARY_ID` 指向 Pixiv 专用库、`KOMGA_API_KEY` 对目标库有写权限、Komga 已扫描到该目录。作品详情页的事件记录会保留最近一次失败原因。

### 8003 返回 401/403

Pixiv 服务与主服务共用管理员 JWT。确认两边的 `JWT_SECRET`、`ADMIN_USERNAME` 完全一致；修改密码后旧令牌的 `credentialVersion` 已失效，需要重新登录获取新令牌。

### 端口被旧容器占用

~~~bash
docker ps --format 'table {{.Names}}\t{{.Ports}}\t{{.Status}}'
~~~

确认是本项目旧容器后，再执行 docker compose down --remove-orphans 或停止对应旧容器。不要为了释放端口执行 docker compose down -v。

## 10. 回滚

先查看可用提交：

~~~bash
git log --oneline --decorate -10
~~~

在确认目标提交后回滚代码并重建镜像：

~~~bash
git switch --detach <已确认的提交号>
docker compose build --pull
docker compose up -d --remove-orphans
~~~

回滚数据库前必须确认 Flyway 迁移是否可逆；本项目迁移默认只向前兼容，不建议直接删除迁移记录或手工修改 flyway_schema_history。

回滚 Pixiv 相关容器时，`main-pixiv` 与 `pixiv-worker` 必须成对回滚到同一提交；`AI_CONFIG_MASTER_KEY` 也不能在回滚中改变，否则新旧代码都无法解密既有 refresh token 与在途 Temporal 载荷。若回滚跨越 Pixiv 迁移版本，先确认旧代码能兼容新的 `pixiv_*` 表结构。

## 11. Pixiv 小说服务部署

`main-pixiv` 与 `pixiv-worker` 随主 Compose 一起启动，但需要额外的外部准备：一个独立的 Komga 书库、可写的归档目录（本地挂载、SMB 或 SFTP），以及至少一个 Pixiv 账号。Pixiv 与 EH 共用 MySQL、Redis、Temporal 和 `AI_CONFIG_MASTER_KEY`。

### 11.1 环境变量

| 变量 | 必填 | 说明 |
| --- | --- | --- |
| `AI_CONFIG_MASTER_KEY` | 是 | ≥16 字符，加密 refresh token、AI 密钥与 Temporal 载荷；`backend`、`main-pixiv`、`pixiv-worker` 三处必须一致 |
| `JWT_SECRET` / `ADMIN_USERNAME` | 是 | 与主服务完全一致，否则 8003 会拒绝所有请求 |
| `PIXIV_KOMGA_LIBRARY_ID` | 是 | 专用 Pixiv 库的 ID，不要填 EH 书库 |
| `PIXIV_KOMGA_SERIES_STRATEGY` | 否 | 默认 `BY_AUTHOR_OR_SERIES`，目前仅支持该值 |
| `PIXIV_ARCHIVE_MOUNT_PATH` | 三选一 | 容器内归档目录，通常为 `/data/archive-pixiv` |
| `SMB_HOST` / `SMB_SHARE` / `SMB_PATH` | 三选一 | 走 SMB 远端归档时的共享与子目录 |
| `PIXIV_SFTP_HOST` / `PIXIV_SFTP_PORT` / `PIXIV_SFTP_USERNAME` / `PIXIV_SFTP_PASSWORD` | 三选一 | 走 SFTP 远端归档时的连接信息；主机指纹校验可选 `PIXIV_SFTP_KNOWN_HOSTS` |
| `PIXIV_MAX_SERIES_CHAPTERS` | 否 | 默认 500，超过该章节数的系列会拒绝导入 |
| `PIXIV_PROXY` / `PIXIV_PROXY_USERNAME` / `PIXIV_PROXY_PASSWORD` | 否 | 代理回退值；在「流量与代理」保存后以 Redis 中的值为准 |
| `KOMGA_URL` / `KOMGA_API_KEY` | 是 | 可与主服务共用同一 Komga 实例 |
| `PIXIV_SYNOLOGY_TARGET_DIR` | 否 | 远端模式下的目标目录，通常为相对路径 |

`AI_CONFIG_MASTER_KEY` 缺失时 `pixiv-worker` 启动即失败（Compose 中该变量带必填校验）。

### 11.2 首次部署

1. 在 Komga 中新建“Pixiv 小说”库，把 Library ID 写入 `PIXIV_KOMGA_LIBRARY_ID`；该库的宿主机路径要与 `PIXIV_ARCHIVE_HOST_PATH` 指向同一目录（容器内对应 `PIXIV_ARCHIVE_MOUNT_PATH`）。
2. 在 `.env` 填好 `AI_CONFIG_MASTER_KEY`、JWT 三件套、MySQL/Redis/Temporal，以及挂载或 SMB/SFTP 之一。
3. 启动相关容器：`docker compose up -d redis backend frontend main-pixiv pixiv-worker`；首次部署也可直接执行 `bash deploy/up.sh`。
4. 登录前端进入 /pixiv-accounts，点“授权新账号”，打开返回的授权地址完成 Pixiv 登录，再把浏览器地址栏中的整段回调 URL 粘贴回页面完成绑定。
5. 在 /pixiv-traffic 确认 Pixiv 速率（默认 12 次/分钟、并发 1）与共享代理可用。
6. 用 /pixiv-search 检索并导入一篇小说做验收，确认归档目录出现 EPUB、Komga Pixiv 库出现书目。

### 11.3 归档目录挂载

只挂载 Pixiv 书库时使用 `docker-compose.pixiv.mount.yml`：

~~~bash
PIXIV_ARCHIVE_HOST_PATH=/mnt/n8n_bot/pixiv_fiction
PIXIV_KOMGA_LIBRARY_ID=已有的 Pixiv 专用 Library ID
COMPOSE_FILE=docker-compose.yml:docker-compose.pixiv.mount.yml
~~~

EH 与 Pixiv 两处书库都直接挂载时改用 `docker-compose.mount.yml`（同时包含两处挂载），不要同时加载两个覆盖文件。远端模式不挂载目录，改由 SMB 或 SFTP 写入，需保证远端目标目录存在，且 Komga 扫描得到同一路径。

### 11.4 队列与排障

- `pixiv-worker` 在 Temporal 队列 `pixiv-crawl-queue` 上提供 `verify_pixiv_token`、`search_pixiv_novels`、`fetch_pixiv_series`、`fetch_pixiv_novel`、`lookup_pixiv_novel` 五个活动；`main-pixiv` 在 `pixiv-service-queue` 上运行导入、校验、订阅等工作流与打包、归档、Komga 确认等本地活动。缺少任一端时，导入会一直重试并最终失败，作品状态停在 `FETCHING` 或 `PACKAGING`。
- 账号全部失效或处于 429 冷却时，导入工作流最多等待 20 轮、每轮 5 分钟；/pixiv-accounts 会显示 `EXPIRED`/`RATE_LIMITED` 与 `lastError`。
- 归档失败先看 `docker compose logs --tail=200 main-pixiv` 中的 `Pixiv 归档失败：…`，再确认挂载目录可写、Komga API Key 对目标库有权限。
- Komga 入库默认等待 40 次 × 15 秒；超时后作品事件里会出现失败记录，排除故障后重新导入即可。
- 前端 Nginx 对 `/api/pixiv/` 的读超时为 1800 秒，检索与导入接口可能长时间等待，属预期行为。

## 12. RSSHub 与关键词订阅部署

RSS 订阅可选“归入画廊合集”，支持选择已有合集或在订阅编辑框内新建，复用“画廊合集”页面的名称、目录及 Komga 系列规则。默认关闭，已有订阅升级后保持原行为。新下载会直接写入目标合集目录；当前订阅已收集且符合处理范围的已入库画廊，由独立任务整理目录、触发 Komga 扫描并确认新的 Book ID。

每个画廊沿用现有的唯一合集归属。已有手工或其他 RSS 合集优先保留，冲突会在订阅记录中显示，不会在多个订阅间反复搬动文件。修改目标、暂停或删除订阅不会移除已有合集成员；如需调整已有归属，使用“画廊合集”页面。重复版本保留现有归档，可在该页面选择已入库的首选版本归组。

合集整理与下载分开记录状态，扫描未完成会继续等待，失败会退避重试；达到重试上限后可使用订阅的“重试失败”。整理失败不会重新下载画廊，也不会启动全库整理。Flyway `V26` 保存合集开关、目标和可恢复的整理任务；此功能升级需重建后端与前端，不涉及共享工作流载荷或抓取 Worker。

RSSHub 已加入默认 Compose 服务，无需另外安装。完整部署入口包含后端、抓取 Worker、AI、前端、Redis 与 RSSHub：

```bash
bash deploy/up.sh
```

Windows PowerShell：

```powershell
powershell -File deploy/up.ps1
```

没有 `.env` 时脚本只创建配置模板并退出；填写后重新运行。已有 `.env` 的升级不覆盖凭据。挂载归档目录的部署可在调用前设置 `COMPOSE_FILE=docker-compose.yml:docker-compose.mount.yml`（Windows 分隔符为分号），或继续使用原有 `docker compose -f ...` 命令，RSSHub 会随默认服务启动。

`deploy/update-java-services.sh` 仍只重建 Java 服务，但会确保 Redis 和 RSSHub 已启动。此次新增前端页面，首次升级请使用完整部署入口。

| 变量 | 默认值 / 用途 |
| --- | --- |
| `RSS_ENABLED` | `true`；关闭后停止新轮询和新派发，已启动的下载继续执行 |
| `RSS_HUB_URL` | `http://rsshub:1200`；Compose 内固定为内部服务地址，直接运行 Java 时按环境配置 |
| `RSS_MAX_ATTEMPTS` | `5`；失败批次的自动重试上限 |
| `RSS_BATCH_SIZE` | `25`；每批最多 25 个画廊 |
| `RSS_MAX_ACTIVE_BATCHES` | `2`；同时未完成批次数，与实际下载并发是不同限制 |
| `RSSHUB_IMAGE` | 官方 `2026-11-16` 镜像的多架构 digest，避免无意跟随 latest 升级 |
| `RSSHUB_REDIS_URL` | `redis://redis:6379/2`，默认与应用 Redis DB 分开；自定义时避免与 `REDIS_DB` 相同 |
| `RSSHUB_PROXY_URI` | 可选完整代理 URI，优先于其他代理字段；用户名和密码中的特殊字符须 URL 编码 |
| `RSSHUB_PROXY_AUTH` | URI 留空时的可选认证覆盖，接受明文 `username:password` 或其标准 Base64，不带 `Basic ` 前缀 |

RSSHub 映射已有 `EH_MEMBER_ID/EH_PASS_HASH/EH_SK/EH_STAR`，不另外把 Cookie 放进订阅 URL。首版针对 EH，勿为该 RSSHub 实例添加 `EH_IGNEOUS` 切换 ExH。缓存固定为 300 秒，最短检查间隔为 5 分钟。若原 Redis 配置了密码，需把 URL 编码后的凭据写入 `RSSHUB_REDIS_URL`。RSSHub 不依赖浏览器容器。

代理默认沿用 `PROXY_HOST/PORT/TYPE/USERNAME/PASSWORD`。分开的用户名和密码填写原始值，启动脚本会自动编码为完整代理 URI，支持 HTTP、HTTPS、SOCKS5（`socks`、`socks5`、`socks5h`）。密码中的冒号、`@`、`%`、空格等字符不需要手工编码。`RSSHUB_PROXY_AUTH` 在 URI 留空时覆盖默认账号，以第一个冒号分隔用户名和密码；也兼容原生 Base64 认证值。若填写 `RSSHUB_PROXY_URI`，它完整覆盖默认地址与认证，脚本不会把其他账号追加到该 URI。没有代理主机和 URI 时使用直连。

此前启动脚本曾把明文 `username:password` 传给 RSSHub 原生 `PROXY_AUTH`，而固定版本会直接将其拼到 `Basic` 请求头后，导致代理认证格式错误；SOCKS 也不使用该字段。现在统一使用 URI 内的认证，由代理客户端生成正确请求头。出现 `Proxy response (403) !== 200 when HTTP Tunneling` 时可先应用此修正；若仍失败，需要继续检查代理账号、出口策略及目标域名许可，不能只根据 403 判断是哪一种。

拉取包含修复的提交后，重新创建 RSSHub 即可加载新的启动脚本挂载；后端错误提示的更新需要同时重建后端：

```bash
git pull --ff-only
docker compose up -d --no-deps --force-recreate rsshub
docker compose build backend
docker compose up -d --no-deps backend
```

使用归档挂载覆盖文件时保留原来的 `COMPOSE_FILE` 或 `-f` 文件组合。代理回归测试不读取 `.env`，可在 Node.js 24.5+ 执行 `node --test deploy/rsshub-start.test.mjs`；包含本机模拟代理的 CONNECT 认证检查，不连接 EH 源站。

后端启动自动执行 Flyway `V23`（去重参数）、`V24`（RSS 表）、`V25`（全局下载许可）、`V26`（RSS 合集归位）和 `V27`（归位匹配）。定时入口为 Temporal Schedule `gallery-rss-tick`，每分钟检查各订阅的到期时间；Temporal 临时不可用时自动重试创建。请同时更新后端、抓取 Worker 和前端，三者分别提供调度、`ScrapeRssSearchPage` Activity 与订阅管理页面。EH 请求速率与共享代理在「流量与代理」页调整，保存后约 2 秒生效，无需重启。

可检查：

```bash
docker compose ps rsshub backend scraper-worker
docker compose logs --tail=100 rsshub
docker compose logs --tail=100 backend
```

RSS 不是完整事件日志。页面会分别显示检查成功时间、完整补查覆盖时间以及未完成扫描页数；源码页面变化、登录失效或限流会记录错误并保留游标，不把异常页面当成历史末尾。

可靠性测试可在一次性 MySQL 数据库 `rss_test` 运行（测试不会读取应用 `.env`）：设置 `RSS_TEST_JDBC_URL=jdbc:mysql://127.0.0.1:<port>/rss_test?serverTimezone=UTC&allowPublicKeyRetrieval=true&useSSL=false`、`RSS_TEST_DB_PASSWORD` 后运行 `mvn -pl main-service,scraper-worker -am test`。未设置测试地址时只跳过 MySQL 集成测试，其余测试正常执行。

<a id="gallery-update"></a>
## 13. 一级菜单「系统更新」

管理员打开 `/system-update` 即可检查更新。浏览器直接访问 `api.github.com` 读取 [GitHub 正式发布](https://github.com/AngelinaLain/TemporalForJavaInEHDownload/releases)，每页 20 条，默认选择 GitHub 标记的最新正式版。当前版本通过运行中的提交编号匹配正式版标签。草稿、预发布、未发布的标签和主分支提交均不触发新版提示。「提交记录」链接仅供查阅。检查更新不会安装任何内容。

### 首次启用

1. 在 Docker 宿主机使用独立、完整的 Git 克隆，切换到 main，保留原来的 `.env`、`.env.image-ai` 和挂载。需要 Git、Docker Compose v2 和 Python 3.10 以上，无需额外 Python 包。更新进程使用有权操作该项目和 Docker 的部署账号。限制其他本地用户对部署目录的写入权限。
2. 首次用包含此功能的代码重新构建和启动应用。默认部署运行 `bash deploy/up.sh`，Windows 使用 `.\deploy\up.ps1`。带挂载覆盖文件的站点继续使用原 Compose 命令和文件组合，先创建可写的 `.gallery-update` 目录，再构建和启动。可在运行 Compose 前设置 `GALLERY_REVISION` 为 `git rev-parse HEAD` 的输出，以显示运行版本。后续页面更新自动设置此值。
3. 在同一部署目录运行 `python3 deploy/updater.py`，Windows 使用 `python deploy/updater.py`。保持进程运行，可以用系统服务或任务计划程序托管。更新进程只轮询本地目录，不监听端口。后端通过 `.gallery-update` 交换任务和进度，无需挂载 Docker 套接字。未连接宿主机时仍可浏览版本。
4. 确认数据库已备份，避开正在执行的导入与归档任务。选择目标版本，核对提交编号，点击「开始更新」。后台重启期间页面会自动重连。成功后刷新管理页面。如果更新了 `deploy/updater.py`，在任务完成后重启宿主机进程以加载新代码。

### 更新范围与恢复

- 支持源码构建的 `docker-compose.yml`，可以叠加同目录的 `docker-compose.mount.yml`、`docker-compose.pixiv.mount.yml`、`docker-compose.comic-v2.yml` 和站点专用的 `docker-compose.site.yml`（已从 Git 和镜像构建上下文排除）。更新进程读取 `eh-backend` 的 Compose 项目名及配置文件列表。独立 Pixiv 部署、其他自定义覆盖文件和 `docker-compose.release.yml` 镜像部署不执行自动更新。
- 只接受项目仓库 main 第一父链上的完整提交编号。可跳过中间版本，也可以先更新至中间版本。存在本地改动、历史分叉或目标落后于部署目录时停止。不会强制重置或清理本地文件。
- 源码快进后先构建全部应用镜像。成功后先切换 `pixiv-worker`、`scraper-worker`、`ai-service`，再切换 `main-pixiv`、`backend`，最后更新 `frontend`。不重建 Redis、RSSHub、监控和可选视觉节点。通过 Compose 实际映射到宿主机的端口检查四个 Java 服务的健康接口和前端，并确认六个容器处于运行状态。
- 构建失败时旧容器继续运行，源码可能已经前移。修复宿主机配置或网络后可选择同一提交重试。切换中断或健康检查失败时可能已有部分服务升级，先查看进程输出、`docker compose ps` 和应用日志，再重试。数据库可能已迁移，更新进程不会自动回退。宿主机进程意外退出后，重启会将遗留请求标记为中断。
