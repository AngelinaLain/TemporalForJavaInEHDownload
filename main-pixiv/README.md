# main-pixiv

Java 17 / Spring Boot 3.2.4 service on port 8003. It registers workflows and local activities on `pixiv-service-queue`; a separate Python `temporalio` worker must register `verify_pixiv_token`, `search_pixiv_novels`, `fetch_pixiv_series`, `lookup_pixiv_novel`, `stage_pixiv_chapter`, and `fetch_pixiv_novel` on `pixiv-crawl-queue` before requests can run.

## Configuration

- Reuses `DB_NAME` so the service can verify main-service administrator JWT credential versions. Flyway uses the independent `pixiv_flyway_schema_history` table.
- Requires `AI_CONFIG_MASTER_KEY` for AES-GCM token storage, `JWT_SECRET`, `ADMIN_USERNAME`, MySQL, Redis, Temporal, `PIXIV_KOMGA_LIBRARY_ID`, `KOMGA_URL`, and `KOMGA_API_KEY`.
- Mount mode: set `PIXIV_ARCHIVE_HOST_PATH` and launch with `docker-compose.mount.yml`. The Pixiv path must be the root of its dedicated Komga library.
- Remote mode: leave `PIXIV_ARCHIVE_MOUNT_PATH` empty and provide `SMB_HOST` / `SMB_SHARE`, with `PIXIV_SYNOLOGY_TARGET_DIR` relative to that share. Alternatively set `PIXIV_SFTP_HOST`, user, password, known-hosts file, and an absolute `PIXIV_SYNOLOGY_TARGET_DIR`.
- `PIXIV_PROXY` is used for cover and inline illustration downloads in Java. The Python worker uses it for Pixiv API calls and uploaded illustration metadata lookups; it must not set container-wide HTTP proxy variables.
- Set `KOMGA_PUBLIC_URL` to the browser-accessible Komga base URL to show book links in the Pixiv pages; if omitted, the service uses `KOMGA_URL`.
- `deploy/nacos/main-pixiv.yaml` is the optional Nacos Data ID template.

## 小说发现、书架与标签中心

本版本沿用 Komga 和原有的 EPUB 归档位置。发布前备份 Pixiv 表，确认使用 MySQL 8.0（V5 使用 JSON_TABLE、窗口函数和 utf8mb4_0900_as_ci）。在维护窗口内暂停写入和订阅轮询，等旧导入任务完成，先更新 Python Worker，再启动新版 main-pixiv 运行 Flyway V5，最后切换前端。不要让旧实例继续写入新库，以免标签索引与 JSON 不一致。V5 增加存储生成列并回填历史标签，大库应预留表重建时间和磁盘空间。

- **小说发现** 可按综合关键词、正文或标签范围搜索。只填作者名时先选作者，指定 ID 后按作者作品列表顺序检索，关键词仅匹配标题与简介。只填多个标签时，全部满足以首个标签为检索词，任一满足使用 Pixiv 的 OR 表达式。Worker 根据当前页的原始标签、字数、收藏数和类型复筛，无法保证原站未返回的作品也被检索到。查空后交互界面最多连续检查三页，仍有游标时可继续翻页。订阅按最新优先且遵守配置的原站页数上限。常用检索只有点击保存后才写入当前浏览器，可在同一页面移除。
- **我的书架** 按 Komga 书籍 ID 分页，缺少 ID 时按小说区分。包含条件在同一篇上匹配，排除或屏蔽条件覆盖整本书。旧的标签 JSON 保留，标签中心可设置别名、收藏、屏蔽和查找同篇相关标签。翻译使用 Pixiv 返回的译名和人工别名。屏蔽只影响本地书架，不修改 Komga 和订阅。
- **历史作品** 可在单篇详情或展开后的章节点击“从 Pixiv 刷新标签与热度”。只读取元数据，不重新抓正文，不修改导入状态、归档文件、Komga 元数据或阅读位置。原站未返回标签时保留已有标签。缺少热度的旧书默认可见，设置最低收藏数后只保留具备该数据且满足条件的作品。
- **移动端** 应配置手机可以访问的 `KOMGA_PUBLIC_URL`。链接在浏览器打开书籍，登录由 Komga 负责。查看进度时仅查询 `KOMGA_API_KEY` 所属账号，若客户端使用另一个账号，两者进度可能不同。

## 导入失败重试

在「导入任务」点击「重试」，确认原来的单篇、整部合并或按章节分册方式和目标合集。只导入系列中的一篇时，重试也只下载这一篇。原来未指定合集的任务仍使用默认书库。若原合集已删除，请重新选择目标合集或明确选择默认书库。

升级时先更新 main-pixiv 运行 Flyway V8，再更新前端。新失败记录保存原请求的模式、系列 ID 和合集 ID，成功入库后清空。旧失败记录无法从作品所属系列推断原请求，重试时需要手动选择。无需更新 Python Worker。

## 大型系列导入

先更新 Python Worker，再更新 Java 服务。两端需要相同的 Redis 实例、数据库和 `AI_CONFIG_MASTER_KEY`。升级前检查 Redis 可用空间，按并发系列的正文、标签与插图地址 JSON 总大小预留容量。导入期间请保留暂存键和主密钥。

1. Java 获取精简目录，校验分页、总数和章节 ID。分册转换还会核对旧合并本包含的所有章节。
2. 每 50 篇由一个子工作流依次抓取。Worker 将加密后的 JSON 写入 `pixiv:stage:v1:<父运行 ID>:<作品 ID>`，回执只含作品 ID。重复执行复用已验证的暂存。
3. Java 归档活动读取正文，分册每批最多 75 本，合并模式按目录生成一本。全部通过 Komga 确认后，在一个事务中更新元数据、书籍、合集和订阅，再清理暂存和已核对的旧合并本。文件写入和 Komga 请求在事务外，失败时可能留下未登记的 EPUB，重试会复用同一路径。
4. 未完成或清理失败的暂存从各章写入起保留 7 天。过期或内容不匹配会阻止提交，重新发起导入会使用新的运行 ID。合并模式仍需在归档进程中容纳整本正文。

升级时若旧运行已保存章节，且尚未成功调度整套正文的打包活动，工作流可从本次运行的 `SaveNovel` 加密历史恢复。保留原运行并等待新 Worker 重放，避免重复抓取。已成功调度的旧活动继续按原历史重放。单篇导入接口不变。

## 插图检查与补图

在「我的书架」点击单本的「检查与补图」，或勾选多本后点击「插图检查」。不勾选时默认检查全库，包含已屏蔽的书籍。检查结果可按异常筛选，补图可针对单本、选中书籍或本次检查的全部缺图书籍。批次按书架书籍去重，合并本的章节按系列顺序匹配。关闭页面后可重新打开查看最近任务。

- 本地检查只读取挂载目录内由本项目生成的 EPUB，核对正文占位、图片引用、文件 CRC、图片解码和 OPF 声明。统计按正文引用次数计算，同一本有多个副本时展示各项最大值。没有任何标记的章节不与原站逐字对照。
- 修复仅对异常章节请求 Pixiv，经过现有账号池及代理。缺失标记按 ID 匹配，损坏的历史图片按相同数量与位置匹配。无法可靠匹配或下载时保留原件。书籍有合集副本时也会检查数据库关联的同一 Komga 书目路径。
- 替换前先校验内容，原件备份为同目录下的 `.pixiv-<SHA256>.bak`，保留供手工恢复。每个文件独立原子替换，多副本在替换中断时可重新运行。Komga 重新索引后校验文件哈希，必要时按 API 账号未变化的阅读定位恢复进度。重新分页可能改变显示页码。
- 仅支持已配置 `PIXIV_ARCHIVE_MOUNT_PATH` 的挂载模式，要求可写、支持原子移动并留有备份空间。纯远端 SMB / SFTP 导入不受影响。先发布 Python Worker，再发布 Java 服务和前端。Flyway V6 新增独立任务表，后台串行处理，重启后继续未完成书籍。
- 管理 API 为 `POST /api/pixiv/illustrations` 和 `GET /api/pixiv/illustrations`。提交时指定 `scope` 为 `ALL`、`SELECTED`（提供书架 `keys`）或 `ISSUES`（提供 `previous` 批次），`repair` 默认为 false。查询可指定 `id`、`page` 和 `problems`。

### 原站深度检查

在「我的书架 → 插图检查」选择「原站深度检查」。支持单本、勾选多本或全库。检查模式不写入 EPUB。检查结束后可按结果补齐全部待修复书籍，也可直接在深度模式选择补图。批量操作包含已屏蔽书籍的情况会在全库入口提示。

- 逐章读取 Pixiv 正文，Worker 移除插图标记、整理章节标题和空白、保留分页边界，生成正文摘要及按 Unicode 码点计数的插图位置。传回的比对数据不含正文和图片二进制。只检查时无需下载原图。
- 已有图片和占位符按正文位置对齐，缺失标记会在内存中按原顺序重建。只有摘要与位置校验通过才可写回。原文改写、插图移动或相邻图片只剩一部分且无法确定顺序时记为需复核，保留原件。对于无标识的历史插图，比对位置和数量，无法识别同位置的图片内容替换。
- 每次提交会重新读取原站。同一任务在重新启动或账号冷却后可复用两小时内的加密章节记录。原站请求使用既有账号池、代理和流量设置，串行处理并额外限制同账号的深度比对请求间隔至少 10 秒。HTTP 429 时暂停批次 30 分钟，账号不可用或访问受限时手动继续。停止任务不会回退已修复书籍。
- 先发布 Worker，再发布 Java 服务及前端。Flyway V7 扩展原任务表。提交参数增加 `deep: true`，省略时保持本地检查。对 `ISSUES` 补图继承原检查方式。可通过 `POST /api/pixiv/illustrations/{id}/stop` 停止任务，通过 `POST /api/pixiv/illustrations/{id}/resume` 恢复手动暂停的任务，不能提前解除限流冷却。

## API

- `POST /api/pixiv/shelf` returns `{total,books:[{key,chapters}]}`. Each chapter has a `matched` flag. Example request:

```json
{"page":1,"size":20,"field":"all","keyword":"","tags":["日常","旅行"],"options":{"anyTag":false,"excludeTags":["悬疑"],"kind":"series","minLength":200},"showBlocked":false,"sort":"latest"}
```

- `GET /api/pixiv/tags` accepts `term`, `related`, `scope` (favorite or blocked), `page` and `size`. Send the tag object to `PUT /api/pixiv/tags` to edit alias, favorite and blocked.
- `POST /api/pixiv/novels/{id}/refresh-metadata` refreshes one imported chapter. `GET /api/pixiv/shelf/{novelId}/progress` reads its Komga book position. `GET /api/pixiv/cover?url=...` fetches an authenticated preview from i.pximg.net.
- `POST /api/pixiv/novels/search` accepts `searchTarget=users` with `authorName` for candidate lookup. Regular searches and subscriptions accept the same nested `options` object as shelf queries. Additional optional fields include `maxLength` and `minBookmarks`. Each worker response is one upstream page.


All `/api/pixiv/**` routes require the existing administrator Bearer JWT. Account endpoints: `GET/POST /api/pixiv/accounts`, `PUT/DELETE /api/pixiv/accounts/{id}`, and `POST /api/pixiv/accounts/{id}/verify`. `GET /api/pixiv/novels/gallery` pages imported books and accepts `keyword` (title), `tag` (exact JSON tag), `author` (name substring or exact author ID), and `collectionId` (`-1` for uncategorized). Collection books expose tags, caption, author, Pixiv source URL, and Komga book URL. Account responses never include refresh tokens.

`POST /api/pixiv/collections/{id}/books` adds up to 100 uncategorized novels. `PUT /api/pixiv/collections/{id}/books` changes up to 100 novels to the target category, updates Komga series memberships, and replaces their local category links. The archived EPUB remains at its existing path. A Komga series remains in its old collection if another book in that series still belongs there.

`GET/PUT /api/pixiv/traffic-settings` reads and saves the worker's request limit (1–600 requests per minute) and concurrent request limit (1–8) in Redis. Defaults are 12 per minute and 1 concurrent request. The Python worker refreshes these settings every two seconds; its Redis database and credentials must match `main-pixiv`.

`GET/PUT /api/pixiv/proxy-settings` manages the HTTP proxy shared by Pixiv and EH gallery requests from the administrator's top-level “流量与代理” page. The URL and username are stored in Redis; the password is encrypted with `AI_CONFIG_MASTER_KEY` and never returned by the API. A blank password in PUT keeps the existing one; `clearPassword: true` removes it. Existing `PIXIV_PROXY`, `PIXIV_PROXY_USERNAME`, and `PIXIV_PROXY_PASSWORD` environment variables remain fallback values until the first save. Java OAuth and image requests use the latest settings immediately; the Python worker, EH main service and EH scraper refresh every two seconds. These services must use the same Redis database and `AI_CONFIG_MASTER_KEY`. The main Compose file no longer requires `PIXIV_PROXY` at startup, so it can be entered in the UI after deployment.

`GET/PUT /api/eh/traffic-settings` on the main service manages the EH request rate, refresh period, wait timeout, and proxy cooldown in Redis. Changes apply to new EH requests without a container restart. Before the first save, EH uses its existing `eh-config.rate-limit` defaults and the proxy from `PIXIV_PROXY` or its legacy `PROXY_*` configuration.

## Temporal data protection

The specified Java/Python activity contract sends `refresh_token` and fetched novel bodies as Temporal payloads. Temporal history therefore contains sensitive token and content data even though MySQL token storage is encrypted. Restrict Temporal namespace and persistence access; configure a shared Java/Python payload codec before using a shared or externally managed Temporal cluster. History payload encryption is not supplied by this module alone because it must be configured on both worker runtimes.
