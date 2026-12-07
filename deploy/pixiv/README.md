# Pixiv 小说部署

在默认分支 `main` 中，`build-pixiv-worker.yml` 每周一 02:00 UTC 无缓存构建并推送 `ghcr.io/angelinalain/galleryimport-pixiv-worker:latest`。Pixiv Watchtower 每天检查新镜像。

`main-pixiv` 使用现有 GalleryImport `.env` 中的 `AI_CONFIG_MASTER_KEY`。Pixiv Python Worker 的独立环境文件也必须包含**相同值**的 `AI_CONFIG_MASTER_KEY`，以及 `TEMPORAL_HOST`、`TEMPORAL_PORT`、`TEMPORAL_NAMESPACE`。代理地址、用户名与密码可在管理员前端“流量与代理”页保存；环境文件中的 `PIXIV_PROXY` 等变量仅作首次保存前的兜底。流量控制与代理设置由 `main-pixiv` 写入现有 Redis，worker 通过容器网络的 `redis` 主机读取；worker 环境文件还需提供与主服务一致的 `REDIS_DB`，若 Redis 设置了密码或非默认端口，还需提供 `REDIS_PASSWORD`、`REDIS_PORT`。不要设置容器级 `HTTP_PROXY` 或 `HTTPS_PROXY`。Worker 只把 Pixiv HTTP 流量送到专用代理，Temporal gRPC 仍直连局域网。

Java 与 Python 的 Temporal Payload Codec 使用该密钥加密对象和数组参数，包括刷新令牌、小说正文与元数据。Java 对现有 EH 通知 Activity 的纯字符串参数保持兼容。更换密钥前需处理已有账号密文与未结束的 Temporal 工作流；否则旧数据无法解密。

小说目录只挂载 `PIXIV_ARCHIVE_HOST_PATH`，Komga 使用 `PIXIV_KOMGA_LIBRARY_ID`。`pixiv_iamges` 保留给后续图片功能，不参与小说归档。

新部署推荐把 Pixiv 服务归入主项目 `galleryimport`：在主项目 `.env` 设置 `PIXIV_ARCHIVE_HOST_PATH` 与 `COMPOSE_FILE=docker-compose.yml:docker-compose.pixiv.mount.yml`，然后使用 `bash deploy/up.sh`。本目录的独立 Compose 文件用于已有 `galleryimport-pixiv` 项目；迁移前请阅读仓库根目录 `DEPLOYMENT.md` 的“从独立 Pixiv 项目迁移”一节。
