# GalleryImport REST API 文档

本文档以当前控制器源码为准，覆盖 `main-service`（端口 8001）、`main-pixiv`（Pixiv 小说服务，端口 8003）的全部 REST 端点，以及 `ai-service`（端口 8082）的内部端点。

## 1. 约定

### 1.1 地址与认证

- 主服务：`http://127.0.0.1:8001`
- Pixiv 服务：`http://127.0.0.1:8003`（`main-pixiv`，承载全部 `/api/pixiv/**` 端点）
- AI 服务：`http://127.0.0.1:8082`
- 管理前端通过同源 `/api` 访问：`/api/pixiv/**` 由 Nginx 转发到 8003，其余 `/api/**` 转发到 8001。
- `POST /api/auth/login` 无需认证；主服务与 Pixiv 服务的其他业务端点均需管理员 JWT。
- 两个 Java 服务共用同一套管理员 JWT。Pixiv 服务额外校验令牌 `sub` 等于 `ADMIN_USERNAME`、包含 `ADMIN` 角色、`credentialVersion` 与 `eh_admin_credentials` 一致，并拒绝 Redis 中已吊销的 `jti`；因此两边的 `JWT_SECRET`、`ADMIN_USERNAME`、MySQL 与 Redis 必须指向同一份数据。
- 请求头：`Authorization: Bearer <jwt-token>`
- JSON 请求应携带：`Content-Type: application/json`
- 交互式文档：主服务 `http://127.0.0.1:8001/swagger-ui.html`，OpenAPI JSON 为 `/v3/api-docs`。页面已定义 JWT Bearer 认证，点击 Authorize 填入 Token 即可直接调用。Pixiv 服务未引入 springdoc，不提供 Swagger 页面，其接口以本文档为准。
- 错误约定：主服务的业务异常统一返回 HTTP 200，由 Body 中的 `code` 表达结果；Pixiv 服务的参数错误返回 HTTP 400、服务状态或上游异常返回 HTTP 503，Body 形如 `{"code":400,"msg":"...","timestamp":1767225600000}`（`timestamp` 为毫秒时间戳），未捕获异常返回 HTTP 500。

### 1.2 主服务响应

主服务的 JSON 业务接口使用统一响应。除 Spring Security 在认证/授权失败时直接返回 HTTP `401/403` 外，控制器中的业务错误通常仍是 HTTP `200`，调用方应以响应体 `code` 判断成功与否。第 4 节的封面和图片接口成功时直接返回图片二进制，不套此 JSON；媒体预览的参数或图片源错误使用实际 HTTP 状态码。

```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {},
  "timestamp": 1790123456789
}
```

| `code` | 含义 | 常见场景 |
| ---: | --- | --- |
| `200` | 成功 | 请求已完成或异步任务已启动 |
| `400` | 参数错误 | 状态、筛选值、请求体不合法 |
| `401` | 未认证 | 凭据错误、Token 缺失/过期/已注销 |
| `403` | 无权限 | 当前身份不是管理员 |
| `404` | 资源不存在 | GID 或审核对象不存在 |
| `409` | 状态冲突 | 任务正在运行、记录已被其他任务认领 |
| `429` | 请求过多 | 登录失败次数超限 |
| `500` | 服务错误 | Temporal、Komga、数据库等下游调用失败 |

一般列表分页接口会把 `page` 修正为至少 `1`，把 `size` 限制在 `1–100`。媒体图片分页单独要求 `page >= 1`，`size` 只能为 `10/20/50/100`。

### 1.3 快速调用

```bash
curl -X POST http://127.0.0.1:8001/api/auth/login \
  -H "Content-Type: application/json" \
  -d '{"username":"admin","password":"your_password"}'

curl http://127.0.0.1:8001/api/dashboard/stats \
  -H "Authorization: Bearer <jwt-token>"
```

## 2. 认证

### `POST /api/auth/login`

请求体：

```json
{ "username": "admin", "password": "your_password" }
```

`username` 必填且最长 64 字符，`password` 必填且最长 256 字符。成功时 `data` 为：

```json
{ "token": "<jwt-token>", "username": "admin" }
```

连续失败可能返回业务码 `429`，封禁周期为 15 分钟。

账号尚未在系统内修改过密码时，使用 `ADMIN_PASSWORD_HASH` 作为初始密码；修改后的 BCrypt 哈希保存在 V22 创建的 `eh_admin_credentials` 表中，重启不会回退到环境变量中的旧密码。签发的 JWT 包含 `credentialVersion`，受保护请求通过用户名主键查询当前版本；改密提交后，所有旧版本会话立即失效，不受 Redis 黑名单降级影响。未带版本声明的历史 Token 仅在初始版本 `0` 时兼容。

### `POST /api/auth/change-password`

要求已登录管理员 JWT，同时有 URL 级和方法级权限校验。请求体：

~~~json
{
  "currentPassword": "current-password",
  "newPassword": "replacement-password",
  "confirmPassword": "replacement-password"
}
~~~

新密码至少 8 个 Unicode 字符，UTF-8 编码后不超过 72 字节；确认输入必须一致，且不能与当前密码相同。当前密码验证、写入哈希与版本递增处于同一事务，通过行锁和版本条件防止并发覆盖。成功的 `data` 为 `{ "message": "密码已修改，请重新登录", "relogin": true }`；前端应立即清除本地登录信息并返回登录页。

当前密码错误或输入无效返回业务码 `400`，当前密码连续失败 5 次后返回 `429`，15 分钟后可重试；该限流与登录失败限流分别计数。并发修改冲突返回 `409`，账号存储不可用返回 `503`，不会退回旧环境密码。未认证请求使用 HTTP `401`，无管理员权限使用 HTTP `403`；哈希和明文密码不出现在响应中。

### `POST /api/auth/logout`

将当前 JWT 的 JTI 加入黑名单，使 Token 立即失效。Redis 不可用时使用本地缓存降级。无需请求体。

## 3. 自动化与 Komga 批处理

### `POST /api/temporal/eh/start`

启动完整抓取和导入工作流。请求体：

```json
{
  "keyword": "language:chinese",
  "filterCats": 0,
  "minimumRating": 1,
  "language": "chinese",
  "pageAtLeast": 10,
  "pageAtMost": 100,
  "searchExpungedGalleries": false,
  "showOnlyWithTorrents": false,
  "disableLanguageFilter": false,
  "disableUploaderFilter": false,
  "disableTagsFilter": false
}
```

`keyword` 与 `galleryUrls` 至少提供其一；其余字段可省略并采用示例中的默认值，页数上下限默认为空。成功时返回 `workflowId` 和 `runId`。

按 GID 直接抓取必须同时携带画廊 token。传入 `galleryUrls`（完整画廊链接，或 `GID/token`）后，系统获取元数据并进入正常的去重、下载与入库流程：

```json
{ "galleryUrls": ["https://e-hentai.org/g/123456/abcdef1234/", "234567/fedcba4321"] }
```

### `POST /api/temporal/eh/retry-failed`

异步重试数据库中的下载失败任务。无请求体，返回 `workflowId` 和 `runId`。

### `POST /api/temporal/eh/test-email`

发送测试邮件。请求体可省略，也可传：

```json
{ "subject": "邮件测试", "content": "测试内容" }
```

接口把测试通知提交到后台发送队列，响应中的成功不等同于邮件已经送达。默认主题为“GalleryImport · 邮件通知测试”，自定义正文按纯文本处理，HTML 标签不会被执行。实际邮件使用统一中文 HTML 模板，并显示通知时间及明确时区。

新批次邮件增加任务发现/计划/启动/入库/需关注/未启动数量、完整状态统计、任务起止时间和耗时、Workflow ID 与 Run ID。画廊明细最多 30 条，异常优先，包含已有的标题、GID、评分、页数、大小、版本与入库说明；不展示源站令牌、内部归档路径或抓取追踪。历史工作流继续兼容原正文。

配置 `NOTIFICATION_APP_URL` 可启用系统及相关处理页面的跳转按钮；`NOTIFICATION_TIME_ZONE` 默认为 `Asia/Shanghai`。测试邮件不会伪造真实批次或画廊结果。可直接查看仓库 `docs/email-previews/` 中的虚构样式示例。

### `POST /api/temporal/eh/collections/build-by-tags`

按标签创建或更新 Komga 合集。该端点是旧的“按标签直接构建”能力；自定义合集管理请使用第 10 节接口。

```json
{
  "collectionName": "纯爱 / Vanilla",
  "tags": ["female:sole female", "male:sole male"],
  "matchAllTags": false
}
```

`collectionName` 和非空 `tags` 必填；`matchAllTags=false` 表示任一标签命中即可。

### Komga 维护端点

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/temporal/eh/sync-tags` | 后台同步数据库标签到 Komga Book 与 Series |
| POST | `/api/temporal/eh/batch-refresh-metadata` | 后台刷新全部已入库书籍的 Komga 元数据 |
| POST | `/api/temporal/eh/batch-update-filesize` | 后台补齐缺失或为 0 的 `file_size_mb` |

以上三个端点均无请求体，并在后台异步执行。

## 4. Dashboard 与画廊查询

### 统计和状态

| 方法 | 路径 | `data` 说明 |
| --- | --- | --- |
| GET | `/api/dashboard/stats` | `total`、`downloaded`、`imported`、`failed`、`pending`、`totalSizeGb` |
| GET | `/api/dashboard/analytics` | 带范围筛选和精确钻取条件的多维统计，见下文 |
| GET | `/api/dashboard/status-distribution` | `[{name, value}]` 状态分布 |
| GET | `/api/dashboard/download-progress` | 下载中项目的 `gid`、`title`、字节数、大小和百分比 |
| GET | `/api/dashboard/db-status` | `connected`、`total`、`totalSizeGb`，失败时含 `error` |
| GET | `/api/dashboard/file-size-distribution` | `{labels, data}` 文件大小分桶 |
| GET | `/api/dashboard/crawl-timeline` | `{dates, counts}` 最近 60 个有数据日期的抓取量 |
| GET | `/api/dashboard/tag-stats` | Top 20 标签命名空间统计 `[{name,nameCn,value}]` |

### `GET /api/dashboard/analytics`

Query：`days=30`、`from`、`to`、`status`、`dedupe=all`、`collectionScope=all`、`collectionId`、`grain=day`。`days=0` 表示全部时间，其他值支持 `1–3650`；`from/to` 为含首尾日期的 `yyyy-MM-dd`。显式 `from` 优先于天数，省略 `to` 时截止今天；仅提供 `to` 且 `days>0` 时向前计算天数。`grain` 支持 `day/week/month`，周以周一为起点。状态、作品版本及合集条件与画廊列表一致。

| `data` 字段 | 内容 |
| --- | --- |
| `overview` | `total`、`size_mb`、`avg_rating`、`avg_pages`、`duplicates`、`imported`、`failed`、`pending`、`linked`、`assigned`、`missing_tags`、`missing_rating`、`missing_pages`、`missing_summary`；平均评分/页数排除未知值 |
| `status/rating/pages/size/dedupe/queries/languages/quality` | `[{name,value,filter}]`；分别为状态、评分、篇幅、体积、版本、来源关键词、语言和缺失元数据分布 |
| `collections` | `[{id,name,value,filter}]`，最多 10 项；未归入合集项的 `id=null` |
| `timeline` | `[{date,value,size_mb,filter}]`，空时间段补零；`filter.from/to` 是该时间段与当前范围相交后的精确日期 |
| `range` | 聚合的实际筛选范围 `{from,to,grain}`；全部时间时日期可为 `null` |
| `timelineRange` | 时间线实际展示范围 `{from,to,grain,truncated}` |
| `generatedAt` | 本次聚合生成时间，ISO 时间字符串 |

`filter` 可直接合并进 `/api/dashboard/galleries` 查询参数；钻取时同时保留 `range` 和当前状态、版本、合集条件。评分/页数/体积使用下文的分桶参数，避免边界记录被重复纳入。语言按完整 `language:...` 标签钻取；多个语言或多个缺失项可同时出现在同一画廊中，计数不是互斥漏斗。

聚合在数据库侧完成，不加载画廊实体或图片；同一筛选组合缓存 30 秒，最多保留 64 组。为限制响应规模，时间线最多展示最近 180 个日段、104 个周段或 120 个月段，超出时 `timelineRange.truncated=true`；其他统计仍使用完整 `range`。

### 标签图谱与全部标签目录

`GET /api/dashboard/tag-network` 支持高频标签网络和全部标签目录两种方式，仍要求管理员 JWT。

| Query 参数 | 默认值 | 说明 |
| --- | --- | --- |
| `limit` | `36` | `0` 表示全部标签目录；其他值限制在 `8–60`，返回高频标签网络 |
| `minWeight` | `2` | 共同出现的最少画廊数，限制在 `1–100`；仅影响连接，不会排除全部目录中的低频标签 |
| `keyword` | 空 | 作品标题包含匹配，最长 500 字符 |
| `offset` | `0` | 全部目录的起始偏移，负数返回业务 `400` |
| `pageSize` | `500` | 全部目录单页标签数，限制在 `50–1000`；普通高频网络不使用此参数 |
| `snapshotId` | 空 | 全部目录首包不传；后续分页必须原样传回首包返回的随机快照标识，与规范化后的 `keyword` 绑定 |

高频网络返回 `nodes`、`links`、`total` 和 `mode=top`；`total` 是当前作品范围内的全部唯一标签数，实际节点最多为 `limit`，连接最多 240 条。空目录时返回空节点、空连接和 `total=0`。节点含 `name`（原始完整标签）、`label`、`namespace`、`value`（标签出现的画廊数）。

`limit=0&offset=0` 首包创建固定 5 分钟的目录快照，返回 `{nodes,links:[],total,hasMore,nextOffset,mode:"all",snapshotId,snapshotSeconds:300}`。客户端使用 `nextOffset` 和同一个 `snapshotId` 请求后续页，并保持 `keyword` 不变，直到 `hasMore=false`。快照内的标签顺序和 `total` 固定，避免加载期间数据更新造成重复或漏项；不会把“全部”替换成一个隐藏的固定数量上限。

后续分页缺少快照标识、快照过期或被逐出、关键词不符时返回业务 `400`，应提示重新加载，不能把不完整结果当作全部标签。单个快照估算内存预算为 32 MiB；首包流式读取并逐行检查预算，超过预算返回业务 `400` 并建议缩小作品标题范围；快照缓存总预算为 64 MiB，空间不足时可能逐出旧快照。5 分钟从首包创建起计算，分页不会续期，标签翻译和分类等元数据也在快照内固定。前端校验快照标识、总数及分页完整性，显示加载进度，可取消；图谱使用 Canvas、空间索引与视口裁剪，侧栏按 50 项分页。全部目录不预先生成连接，点击节点后按需查询直接关联。

`GET /api/dashboard/tag-network/neighbors` 的 Query 为 `tag`（必填，最长 200 字符）、可选 `keyword`、`minWeight=2`（`1–100`）、`limit=100`（`10–200`）。返回 `nodes`、`links`、`totalConnections`、`truncated`；连接的 `value` 为两个标签共同出现的画廊数。`totalConnections` 是当前作品范围和阈值下的全部直接关联数，`truncated=true` 表示仅返回共现最高的 `limit` 个关联，并不表示其余标签不存在。当前前端显示前 100 个关联并提示实际总数。

高频网络和按需关联短缓存 30 秒，分别最多保留 32 组和 128 组；翻译字典统一缓存，避免对每个标签分别发起翻译请求。全部目录分页使用上述固定快照，`snapshotSeconds=300` 表示快照有效期。按需关联仅展开包含目标标签的画廊，不计算全库标签的笛卡尔积；关联统计使用独立短缓存，不与目录快照绑定。

### `GET /api/dashboard/galleries`

分页查询画廊。

| Query 参数 | 默认值 | 说明 |
| --- | --- | --- |
| `page` | `1` | 页码 |
| `size` | `20` | 每页数量，最大 100 |
| `status` | 空 | 英文枚举或中文状态名 |
| `gid` | 空 | 1–1000 个正整数 GID，可用逗号、分号或空格分隔 |
| `keyword` | 空 | 搜索标题、原始标题或文件名，最长 500 字符 |
| `keywordMode` | `contains` | `contains` 连续包含、`all` 全部检索词、`any` 任一检索词、`exact` 整字段精确匹配；`all/any` 支持双引号短语，最多 12 个检索词 |
| `tag` | 空 | 完整标签精确匹配 |
| `tags` / `excludeTags` | 空 | JSON 字符串数组，例如 `["artist:example","language:chinese"]`；各最多 30 项，单项最多 200 字符；标签中的逗号保留为标签本身 |
| `tagMode` | `all` | `tags` 按 `all` 或 `any` 匹配；`excludeTags` 中任一标签命中即排除 |
| `dedupe` | `preferred` | `preferred`、`duplicates` 或 `all` |
| `collectionScope` | `all` | `all`、`assigned`（已归入合集）、`unassigned`（未归入合集） |
| `collectionId` | 空 | 指定正整数合集 ID |
| `minRating/maxRating` | 空 | 含边界的评分范围，取值 `0–5` |
| `minPages/maxPages` | 空 | 含边界的非负页数范围 |
| `minSizeMb/maxSizeMb` | 空 | 含边界的非负 MB 体积范围 |
| `from/to` | 空 | 抓取日期范围，`yyyy-MM-dd`，含首尾日期 |
| `searchQuery` | 空 | 采集时的来源关键词，精确匹配 |
| `komga` | `all` | `all`、`linked`、`unlinked`；按是否有 `komgaBookId` 筛选 |
| `sortBy` | `crawledAt` | `crawledAt`、`gid`、`title`、`downloadStatus`、`fileSizeMb`、`rating`、`pageCount`、`updatedAt` |
| `sortOrder` | `desc` | `asc` 或 `desc`；不支持的排序字段/方向返回业务码 `400` |

用于图表精确钻取的可选条件：

| Query 参数 | 支持值 |
| --- | --- |
| `ratingBucket` | `unrated`、`under3`、`3to4`、`4to4_5`、`4_5plus` |
| `pageBucket` | `unknown`、`under20`、`20to49`、`50to99`、`100plus` |
| `sizeBucket` | `unknown`、`under50`、`50to100`、`100to200`、`200to500`、`500to1024`、`1024plus` |
| `quality` | `missingTags`、`missingRating`、`missingPages`、`missingSummary`、`missingSource` |

分桶上界为不包含，例如 `3to4` 为 `3 <= rating < 4`，`20to49` 为 `20 <= pageCount < 50`；`unrated` 为评分缺失或不大于 0，`unknown` 为相应元数据缺失或不大于 0。筛选条件可组合；上下限倒置、无效日期或标签 JSON 返回业务码 `400`。

响应 `data` 保持分页结构，主要字段为 `records`、`total`、`size`、`current`、`pages`。列表仅查询当前页的轻量元数据，包含标题、评分、页数、标签、摘要、状态、存储位置、去重信息及 `komgaBookId`，不返回源站 token、抓取追踪大 JSON 或内部清理日志。

每条记录额外包含 `collectionId`、`collectionName`、`collectionType`。`collectionType=SERIES` 表示已归入本地自定义合集，`STANDALONE` 表示未归入合集，此时 ID/名称为空；该字段不是 EH 内容题材分类。合集信息按当前页批量补充，不为每行单独查询。V21 为日期排序与首选版本列表增加复合索引；包含匹配和 JSON 标签条件仍可能扫描较多记录，可组合日期、状态、合集等条件收窄范围。

支持的状态为：

`PENDING`、`DOWNLOADING`、`DOWNLOADED`、`WAITING_KOMGA`、`PARTIAL`、`DOWNLOAD_FAILED`、`KOMGA_IMPORT_FAILED`、`IMPORTED`、`REVIEW_REQUIRED`、`BLOCKED`、`IGNORED`。

### 图片分页、封面与 Komga 跳转

以下端点仍要求管理员 JWT：

| 方法 | 路径 | 参数与响应 |
| --- | --- | --- |
| GET | `/api/dashboard/gallery-media/{gid}` | `page=1`、`size=20`、`refresh=false`；`size` 只接受 `10/20/50/100`。返回图片页索引，不下载该页原图 |
| GET | `/api/dashboard/gallery-media/{gid}/cover` | 封面图片二进制 |
| GET | `/api/dashboard/gallery-media/{gid}/images/{index}` | 从 1 开始的图片页码；`thumbnail=false` 返回原图，`true` 返回缩略图二进制 |
| GET | `/api/dashboard/komga-link/{gid}` | JSON `{available,url,message}`；未关联书籍或浏览器地址无效时 `available=false` |

图片分页的 `data` 示例：

~~~json
{
  "gid": 123,
  "page": 1,
  "size": 20,
  "total": 48,
  "source": "KOMGA",
  "available": true,
  "message": "",
  "diagnostics": [],
  "images": [
    {
      "index": 1,
      "name": "第 1 页",
      "thumbnailUrl": "/api/dashboard/gallery-media/123/images/1?thumbnail=true",
      "imageUrl": "/api/dashboard/gallery-media/123/images/1"
    }
  ]
}
~~~

图片源优先使用已挂载且可读的本地 CBZ/ZIP，其次尝试已关联的 Komga 图库，封面采用相同策略。预览索引、缩略图、原图和封面均不请求 EH 源站。`source` 为 `ARCHIVE/KOMGA/NONE`；无可用来源时返回 `available=false`、`total=0`、空 `images`，提示先完成入库或检查归档挂载、Komga 书籍关联。分页超出末页时修正到末页。预览不会为了读取图片而复制 SMB/SFTP 上的整本归档；本地归档只读 ZIP 目录和当前所需条目。

本地定位先检查记录中的目录与文件名；记录路径已迁移或改名时，使用有界、短缓存的图库 GID 索引查找唯一归档，不因每次悬停都递归扫描全库。匹配到多个同 GID 文件、无法读取挂载或达到扫描边界时明确返回诊断，不随意选择候选文件。Komga 保存的 Book ID 返回 `404`，或已入库记录没有可用关联时，会按 GID、标题词召回图库候选，再以物理文件名／URL 中的 GID 或一致文件名确认唯一书籍；标题相似本身不构成匹配。该恢复过程只读，不修改数据库中的书籍关联。

分页响应增加 `diagnostics:[{code,message}]`，用于区分归档未找到、挂载不可读、归档歧义、Komga 未配置、权限不足、旧 Book ID 或书籍无可读页等问题。`NONE` 状态下前端展示具体诊断；恢复找到图库图片时可通过 `message` 显示成功说明。点击“重新检测本地图片”发送 `refresh=true`，仅清除该画廊的预览元数据和来源缓存，同时使本地目录索引失效后重新定位；普通翻页不主动清缓存，不会重新下载或写入归档。

单张原图响应限制为 25 MiB，缩略图最长边 300px；原图仅在点击查看时获取。后端预览并发最多 6 个；缩略图缓存上限 32 MiB / 256 项，图片源索引缓存上限 8 MiB，画廊预览元数据只读取必要字段并短缓存 10 秒。前端图片队列最多并发 4 个，可视区域外图片不加载，离开页面/关闭预览时取消未完成请求。列表悬停满 1 秒才请求一张本地封面，不在列表首次查询时批量预取封面。

图片成功响应按实际格式返回 `Content-Type: image/...`，附 `Cache-Control: private, max-age=300`、`Vary: Authorization` 和 `X-Content-Type-Options: nosniff`。客户端应携带 JWT 请求二进制后创建对象 URL，不把 JWT 写进图片查询参数或外部链接。媒体错误使用 HTTP `400`（参数错误）、`404`（画廊/图片不存在或封面无来源）、`429`（预览并发已满）、`502`（图片源不可用或返回无效图片）、`503`（画廊元数据服务暂不可用）；认证仍使用 `401/403`。

后台封面、缩略图和大图请求的失败只影响图片显示，不清除当前登录凭据或跳转登录页；请求仍携带 JWT，并仍接受服务端权限校验。普通业务接口真正返回 HTTP `401` 或业务 `code=401` 时，前端继续要求重新登录。媒体 `404/502` 等错误保留原有状态，不应在错误分派中被改成认证失败。

Komga 浏览器跳转优先使用 `KOMGA_PUBLIC_URL`，为空时回退 `KOMGA_URL`，保留部署的上下文路径并跳转 `/book/{bookId}`；不回显服务端 API Key，也不携带地址中的凭据、查询参数或片段。浏览器仍需拥有 Komga 自身的访问权限。

### 搜索和标签

| 方法 | 路径 | 参数/说明 |
| --- | --- | --- |
| GET | `/api/dashboard/suggestions` | `q` 必填；`limit=10`，最大 30；`type=all\|title\|tag` |
| GET | `/api/dashboard/tag-translations` | 返回完整的英文标签到中文名称映射 |
| POST | `/api/dashboard/tag-translations/refresh` | 刷新标签翻译缓存，无请求体 |
| GET | `/api/dashboard/tag-detail` | `tag` 必填；返回 `tag`、`name`、`intro` |

## 5. 重复项人工审核

### 全局去重参数

去重审核页的“去重参数”面板对应下列接口，均要求管理员 JWT：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/dedupe-settings` | 读取全局参数；返回 `data.settings` 和 `data.defaults`，查询不写库 |
| PUT | `/api/dedupe-settings` | 完整提交以下七个整数参数；成功返回已保存参数和默认值 |

```json
{
  "reviewScore": 65,
  "autoMatchScore": 85,
  "titleSimilarityPercent": 88,
  "visualPageDistance": 18,
  "visualMinMatchedPages": 3,
  "visualMinCoverage": 70,
  "visualQualityDelta": 3
}
```

| 参数 | 含义与范围 |
| --- | --- |
| `reviewScore` | 人工审核起点，40～94 分；达到此分数且未通过自动判断的候选进入审核 |
| `autoMatchScore` | 自动同作起点，60～100 分，必须严格大于 `reviewScore` |
| `titleSimilarityPercent` | 近似标题获得加分的门槛，70～100% |
| `visualPageDistance` | 页面哈希距离容差，0～24；越低越严格 |
| `visualMinMatchedPages` | 视觉质量推荐所需最少匹配页数，2～16 页 |
| `visualMinCoverage` | 视觉质量推荐所需覆盖率，30～100%，分母为采样较少一侧的有效页数 |
| `visualQualityDelta` | 视觉质量推荐所需最小画质分差，1～30% |

参数保存在数据库，重启后仍保留，多实例在下一次业务操作读取新值。未保存时使用上表默认值；缺字段、额外字段、非整数、越界或分数关系不合法返回业务码 `400`。数据库读取失败不会静默回退到默认策略。

保存参数不自动改写历史分组和审核记录。同一次认领、重整或人工处理使用同一份参数快照；后续判断采用新值。作品键相同不再直接判满分，仍须比较标题、作者、原作、角色及页数。章节编号冲突或页数至少相差一倍时，自动分组会暂缓并按审核起点保留人工确认机会；降低自动阈值也不能绕过这两项保护。人工 `MATCH`、`DIFFERENT`、`VARIANT` 结论始终优先。

视觉参数只影响已保存页面指纹的比较和推荐，不改变指纹算法或采样数，不单独触发自动合并；AI 向量模型和阈值仍在“AI 设置”管理。

### `GET /api/dedupe-reviews`

Query：`page=1`、`size=20`、`decision=PENDING`。`decision` 可使用 `PENDING`、`MATCH`、`DIFFERENT`、`VARIANT` 或 `ALL`。

响应 `data` 包含 `records`、`total`、`page`、`size`、`pendingCount`。记录包含匹配分数/原因、视觉证据、推荐 GID、审核信息，以及完整的 `left`、`right` 画廊对象。

### `POST /api/dedupe-reviews/{id}/resolve`

判定为同一作品：

```json
{ "decision": "MATCH", "preferredGid": 123 }
```

判定为不同作品：

```json
{ "decision": "DIFFERENT" }
```

也可提交 `{"decision":"VARIANT"}`，表示相关但应保留为独立版本。`MATCH` 时 `preferredGid` 必须是审核记录左右两侧之一。响应包含 `reviewId`、`decision`、`dispatchGids`，以及实际启动的 `workflows`。

### `POST /api/dedupe-reviews/{id}/ai-review`

对该审核记录的两个候选版本发起 AI 视觉复核，无需请求体。相同候选对已有 `QUEUED` 或 `RUNNING` 的任务时会复用该任务，避免重复提交。响应包含 `jobId` 和 `workflowId`，后续进度用 `GET /api/visual-dedup/ai-review/{jobId}` 查询。审核记录不存在时返回业务码 `400`，Temporal 工作流启动失败时返回 `503`。

该结果仅作为人工审核证据，**不会自动提交 MATCH / DIFFERENT / VARIANT 结论**。

### `POST /api/dedupe-reviews/{id}/refresh-visual`

无需请求体，按当前去重参数重新比较该审核对已保存的视觉指纹，并返回更新后的审核记录。记录不存在返回业务码 `404`。不读取整本归档、不外发图片、不改人工结论与人工首选版本。证据不足时清除过时的视觉推荐；待审记录的候选推荐同步更新，已人工处理的推荐字段保持原有人工处置结果。

日常下载认领跳过已有审核记录的视觉重算，减少候选桶锁内数据库读写。归档指纹变化时仍自动刷新相关证据；调整参数后可用本接口主动核对效果。

## 6. Komga 入库复核

### `GET /api/komga-import-reviews`

Query：`page=1`、`size=20`、`status=KOMGA_IMPORT_FAILED`。`status` 支持 `KOMGA_IMPORT_FAILED`、`WAITING_KOMGA`、`DOWNLOADED` 或 `ALL`，也接受对应中文状态。

响应包含 `records`、`total`、`page`、`size`、`failedCount`、`waitingCount`。记录字段包括 `gid`、`title`、`filename`、`galleryUrl`、`downloadStatus`、`komgaBookId`、`confirmationAttempts`、`lastConfirmationAt`、`confirmationReason`、`candidateBookIds`。

### `POST /api/komga-import-reviews/{gid}/retry`

仅重新执行 Komga 扫描与入库确认，不重新下载。仅 `KOMGA_IMPORT_FAILED` 或 `DOWNLOADED` 状态可重试；成功时返回 `gid`、`workflowId`、`runId`。

### 刷新数据库中的旧 Komga ID

入口位于“Komga 入库复核”页面上方，所有接口均要求管理员 JWT。此操作会写入数据库中的 `komga_book_id` 和 `updated_at`，不改变下载状态、不重新下载、不修改归档或 Komga 内容，也不访问 EH 源站。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/komga-id-refresh` | 启动后台刷新。请求体可省略或为 `{}`，默认检查已有关联 ID 或已入库的记录；`{"gids":[1553036]}` 指定最多 1000 个正整数 GID |
| GET | `/api/komga-id-refresh/status` | 读取当前实例最近一次任务进度与结果 |
| POST | `/api/komga-id-refresh/cancel` | 可传 `{"jobId":"当前显示的任务ID"}` 停止该任务；ID 已变化时返回业务 `409`，不停止新任务。不传请求体表示显式停止当前任务；已经成功的更新会保留 |

三者的 `data` 均包含 `jobId`、`running`、`status`、`total`、`processed`、`updated`、`unchanged`、`notFound`、`ambiguous`、`conflicts`、`failed`、`currentGid`、`cancelRequested`、`startedAt`、`finishedAt`、`lastError`、`results`、`resultsTotal`、`resultsTruncated`。`status` 为 `IDLE/INDEXING/RUNNING/COMPLETED/CANCELLED/FAILED`。`results` 项包含 `gid/title/oldId/newId/status/message`；仅保留前 200 条变更或异常明细，`resultsTotal` 计入全部变更及异常，有效且无需修改的关联只计入 `unchanged`。

任务先分页读取配置的 Komga Library 的完整物理书籍索引，再按固定 GID 上界、每批 200 条查询数据库。索引不读取图片，限制为 50000 本和估算 16 MiB；分页不完整、重复 ID、总数发生变化或超过容量时中止，不使用部分索引更新数据库。若旧 ID 已不存在，按物理 `[GID]` 唯一匹配；无 GID 命中时可使用唯一完整文件名（兼容 ZIP/CBZ 扩展名）补救。未找到、多候选、当前 ID 存在但物理身份不符时保留原值，不能仅凭相似标题改关联。

更新以原 ID、文件名和存储目录为条件执行比较并更新，其他任务已更改记录时计入 `conflicts`；成功后使该画廊的预览缓存失效。当前实例只允许一个刷新任务，重复启动返回业务 `409`，输入或配置不合法返回 `400`。任务进度保存在当前进程，重启后不保留；已提交的数据库更新仍然保留，多实例访问此组接口应固定到同一实例。

## 7. 视觉去重

| 方法 | 路径 | 请求/响应 |
| --- | --- | --- |
| GET | `/api/visual-dedup/status` | `algorithmVersion=3`，`hashedGalleries` 为 V2 哈希数（按画廊计），`fingerprintedGalleries` 和 `partialGalleries` 分别为完整和待补全的 V3 索引数，另有 `latestJob`、`failedGalleries` |
| GET | `/api/visual-dedup/compare?leftGid=123&rightGid=456` | 只读对照。`baseline` 是 V2，`current` 按可用证据返回 V3 或回退 V2，`galleries` 含两侧模型来源、版本、可选 CLIP 标签和告警 |
| POST | `/api/visual-dedup/refresh` | 可选请求体 `{"force":false}`；启动历史指纹刷新并返回任务 |
| POST | `/api/visual-dedup/refresh/retry` | 请求体 `{"gids":[123,456]}`，仅补全指定归档或重试失败项，允许指定已有重复标记的画廊 |
| POST | `/api/visual-dedup/ai-review` | 请求体 `{"leftGid":123,"rightGid":456}`；发起 AI 视觉复核，返回 `jobId` 与 `workflowId` |
| GET | `/api/visual-dedup/ai-review/{jobId}` | 返回 `{job, result}`；任务不存在时返回业务码 `404` |

已有刷新任务运行时返回业务码 `409`；重试列表非法时返回 `400`。

普通补全跳过已完成的同版本索引，强制刷新会重读归档并复用仍匹配的向量。启用 Image AI 时会发送抽样缩略图。仅 CPU 降级或 CLIP 失败时，已生成的 DINOv2 仍可供同版本比较，该项会列入补全失败记录以便重试。对照不触发 NAS 读取、推理、聚类或审核写入。

### AI 视觉复核任务

`POST /api/visual-dedup/ai-review` 与去重审核页的入口等价：两个 GID 必须不同、均为正数且存在于数据库。相同候选对已有 `QUEUED` 或 `RUNNING` 任务时复用该任务；工作流启动失败会返回 `503` 并把任务标记为 `FAILED`。

任务复用当前版本的页面视觉指纹，缺失时先从归档补算。启用 Image AI 后优先使用远端 DINOv2，失败时两侧均使用本地 ONNX。归档无法提供必要页面、无法生成有效指纹或两种 DINOv2 后端均不可用时任务失败，原因见 `lastError`。

任务状态取值：

| 状态 | 含义 |
| --- | --- |
| `QUEUED` | 已创建，等待 Activity 执行 |
| `RUNNING` | 正在计算向量与比对采样页 |
| `COMPLETED` | 完成，结果已写入 |
| `COMPLETED_WITH_WARNINGS` | DINOv2 判断已完成，CPU 降级、CLIP 或 LLM 异常的原因见 `lastError` |
| `FAILED` | 任务失败，`lastError` 记录原因 |

`GET /api/visual-dedup/ai-review/{jobId}` 的 `data` 包含两个字段：`job` 是任务记录（`id`、`workflowId`、`leftGid`、`rightGid`、`status`、`analysisMode`、阈值、`lastError`、各时间戳），`result` 是结果记录，未完成时为 `null`。`result` 字段：

| 字段 | 说明 |
| --- | --- |
| `decision` | `SAME_CONTENT`、`POSSIBLE_VARIANT`、`DIFFERENT_CONTENT` 或 `INSUFFICIENT_EVIDENCE` |
| `confidence` | `0–1` 置信度；`DIFFERENT_CONTENT` 时取 `1 −` 相似度加权值，表示“不同”的可信度 |
| `embeddingSimilarity` | 采样页向量平均余弦相似度 |
| `perceptualHashSimilarity` | 采样页感知哈希相似度 |
| `matchedPages` / `comparedPages` | 达到模糊下限的页数与参与比对的页数 |
| `pageOrderConsistency` | 页序一致性 |
| `reason` | 中文判断原因，LLM 复核成功时替换为模型给出的原因 |
| `requiresHumanReview` | 本地判断固定为 `true`；LLM 复核模式沿用模型返回值，但仍需管理员处置 |
| `llmUsed` / `imagesTransmitted` | 是否调用 LLM、是否向 LLM 发送图片 |
| `visualEvidence` | V28 新增，历史记录可为空。含 `backend`（`REMOTE_GPU` 或 `LOCAL_CPU`）、`modelVersion`、`dinoCached`（两侧 DINOv2 全部命中缓存）、`remoteImagesAttempted`（尝试请求 GPU 处理缩略图）及可选的 `gpuName` |
| `visualEvidence.clipVersion` / `leftLabels` / `rightLabels` | CLIP 版本及两侧页面推测分类，按标签列出从 1 开始的页码。不可用时省略，不影响判重 |

## 8. AI 配置

端点前缀 `/api/ai/config`，全部要求管理员 JWT。配置保存在数据库（迁移 `V20`），保存后立即生效，不需要重启服务。

### 供应商

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/ai/config/providers` | 返回全部供应商，按名称排序 |
| POST | `/api/ai/config/providers` | 新建供应商 |
| PUT | `/api/ai/config/providers/{id}` | 更新供应商 |
| DELETE | `/api/ai/config/providers/{id}` | 删除供应商；不存在时返回业务码 `404` |
| POST | `/api/ai/config/providers/{id}/models` | 用已保存的凭据探测可用模型列表 |

创建/更新请求体：

```json
{
  "name": "本地 Ollama",
  "scope": "LOCAL",
  "baseUrl": "http://ollama:11434",
  "apiKey": "sk-...",
  "defaultModel": "qwen2.5-vl",
  "allowTextMetadata": true,
  "allowVisualInput": false,
  "requestTimeoutSeconds": 120,
  "maxConcurrency": 2,
  "enabled": true
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `name` | 是 | 全局唯一，重名返回业务码 `400` |
| `scope` | 是 | `LOCAL` 或 `REMOTE` |
| `baseUrl` | 是 | 必须是不带 userinfo 的 HTTP/HTTPS 地址；末尾 `/` 会被去掉 |
| `apiKey` | 否 | 留空表示保持现有密钥；以 AES-GCM 加密后入库，任何接口都不回显明文 |
| `defaultModel` | 否 | 默认模型名 |
| `allowTextMetadata` | 否 | 是否允许把标题/标签发送给该供应商，默认 `true` |
| `allowVisualInput` | 否 | 是否允许发送图片，默认 `false`；`VISION_LLM` 模式必需 |
| `requestTimeoutSeconds` | 否 | `5–600`，默认 `120` |
| `maxConcurrency` | 否 | `1–32`，默认 `2` |
| `enabled` | 否 | 默认 `true`；禁用后不能用于新任务 |

响应中的供应商对象包含 `id`、`name`、`scope`、`protocol`（固定 `OPENAI_COMPATIBLE`）、`baseUrl`、`hasApiKey`、`defaultModel`、`allowTextMetadata`、`allowVisualInput`、`requestTimeoutSeconds`、`maxConcurrency`、`enabled`。

`POST /providers/{id}/models` 成功时返回 `{connected: true, models: [...]}`；供应商不存在或连不上模型服务时返回业务码 `503`。

### 用例

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/ai/config/use-cases` | 返回 `SUMMARY`、`TAG_TRANSLATION`、`VISUAL_DUPLICATE_REVIEW` 三个用例的当前配置 |
| PUT | `/api/ai/config/use-cases/{useCase}` | 更新用例配置 |
| GET | `/api/ai/config/use-cases/{useCase}/default-prompt` | 返回该用例的内置默认提示词 |

更新请求体：

```json
{
  "providerId": 1,
  "model": "qwen2.5-vl",
  "analysisMode": "EMBEDDING_ONLY",
  "allowImageTransmission": false,
  "includeMetadata": false,
  "samplePageCount": 4,
  "ambiguousMinSimilarity": 0.86,
  "highSimilarity": 0.94,
  "prompt": "可选的提示词正文"
}
```

| 字段 | 说明 |
| --- | --- |
| `analysisMode` | 必填，`EMBEDDING_ONLY`、`EMBEDDING_TEXT_LLM` 或 `VISION_LLM` |
| `allowImageTransmission` | 只有 `VISION_LLM` 可设为 `true`，且所选供应商必须允许视觉输入 |
| `includeMetadata` | 是否把标题和标签一并送入 LLM |
| `samplePageCount` | `1–8`，`VISION_LLM` 发送的抽样页上限 |
| `ambiguousMinSimilarity` / `highSimilarity` | 取值 `0–1`，模糊下限必须小于高相似阈值 |
| `prompt` | 非空时生成新的提示词版本，历史版本保留 |

响应在请求字段之外还包含 `promptVersionId`、`promptVersion`（版本号）和 `prompt`（当前生效正文）。参数非法或阈值倒置时返回业务码 `400`。

用例首次访问时自动初始化，不需要手工建表或插入数据。`SUMMARY` 与 `TAG_TRANSLATION` 影响画廊简介生成与标签翻译，`VISUAL_DUPLICATE_REVIEW` 供第 7 节的 AI 视觉复核使用。

### 漫画正文提示词版本

漫画正文提示词独立于本节的通用 AI 用例，位于 `/api/comic-content/prompts`，保存在迁移 `V31` 的 `eh_comic_prompt_versions` 表。读取需要登录；新建和切换版本要求管理员 JWT。版本不可修改或删除，保存修改会创建新的版本号。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/comic-content/prompts` | 返回 `{ active, versions, defaults }` |
| POST | `/api/comic-content/prompts` | 新建提示词版本 |
| POST | `/api/comic-content/prompts/{version}/activate` | 将指定版本设为当前版本 |

新建请求体：

```json
{
  "vision": "描述画面中可见的场景、人物、动作、事件和不确定项，使用指定输出语言。",
  "layout": "按给定阅读方向依次列出分镜 panel、气泡 bubble 和旁白 narration，关联 panelId。",
  "segment": "概括本段事件，保留人物与因果。",
  "finalPrompt": "生成约150字中文无剧透简介 summary，完整剧情单独放入 plot。",
  "note": "2026 冬季实验版",
  "activate": true
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `vision` | 是 | 画面描述任务提示词，1–8000 字符 |
| `layout` | 是 | 分镜分析任务提示词，1–8000 字符 |
| `segment` | 是 | 分段摘要任务提示词，1–8000 字符 |
| `finalPrompt` | 是 | 最终摘要任务提示词，1–8000 字符 |
| `note` | 否 | 版本说明，最多 200 字符 |
| `activate` | 否 | 保存后是否立即设为当前版本，默认 `true` |

提示词字段不能为空白；超长或空白返回业务码 `400`。`versions` 按版本号倒序，每一项包含 `version`、`vision`、`layout`、`segment`、`finalPrompt`、`note`、`active`、`createdAt`；`defaults` 是内置默认文本，用于恢复默认。并发创建发生版本号冲突时返回业务码 `409`。

`POST /api/comic-content/jobs` 的请求体增加可选字段 `promptVersion`；省略时使用任务提交时的当前版本，指定版本不存在或不是正整数时返回业务码 `400`。任务提交后固定版本号，切换当前版本不会改变排队中或执行中的任务。画面/分镜页面缓存键和摘要请求都会携带任务版本与对应提示词文本，不会把旧提示词的证据用于新版本；OCR 缓存与提示词无关。画面和摘要调用仍会追加固定的输出结构、证据约束和防编造规则，管理页只编辑任务提示词部分。自定义提示词需要内网 Image AI 已包含可选 `prompt` 参数；旧镜像会忽略该字段并继续使用内置默认提示词。

### 漫画内容理解 V2

旧调用省略 `algorithm` 时仍用 V1。V2 的语言、排版、阅读方向分别设置。CPU 版面检测使用固定模型，V1 的 layout 提示词只用于旧版分镜流程。

```json
{"gids":[123],"algorithm":2,"mode":"STANDARD","lang":"zh","orientation":"mixed","direction":"auto","retry":false}
```

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/comic-content/capabilities` | `cpu.available` 表示 CPU 工作进程可用，`auditVersion` 表示本地 API 支持语义评估 |
| POST | `/api/comic-content/jobs` | 支持 lang 为 auto、zh、ja、en，orientation 为 auto、mixed、horizontal、vertical，direction 为 auto、rtl、ltr |
| GET | `/api/comic-content/jobs` | 任务包含 `algorithm_version`、`orientation`、`quality`。其中 `quality.score` 可为空，`quality.warnings` 列出风险 |
| GET | `/api/comic-content/{gid}/runs/{run}` | 页号、分段剧情与事件、近期历史草稿 |
| GET | `/api/comic-content/{gid}/runs/{run}/pages/{page}` | 原页的分镜、气泡、识别候选及修订。坐标按左上、右下归一化到 0–1 |
| POST | `/api/comic-content/{gid}/corrections` | 提交 `{"runId":"当前任务 UUID","page":1,"changes":{"t1":"修订文字","t2":""}}`，空串过滤，保存后重新排队 |
| POST | `/api/comic-content/{gid}/accept` | 当 `quality.requiresReview` 为真时，必须先人工核对并附加 `reviewed: true`。任务过期或未确认风险返回业务码 409 |

参见 [V2 部署与评估说明](COMIC_CONTENT.md)。

## 9. 群晖归档同步

### 状态与扫描

| 方法 | 路径 | 请求/响应 |
| --- | --- | --- |
| GET | `/api/archive-sync/status` | 返回扫描任务状态和归档统计 |
| POST | `/api/archive-sync/scan` | 启动归档文件扫描，无请求体 |
| POST | `/api/archive-sync/cover-match` | 可选 `{"gids":[123,456]}`；为空时处理服务选定的待匹配项 |

重复启动同类任务会返回业务码 `409`。

### `GET /api/archive-sync/reviews`

Query：`page=1`、`size=20`、`status=ACTIVE`。`ACTIVE` 包含 `PENDING`、`SYNCING`、`FAILED`；`ALL` 不过滤，其余值按具体状态过滤。

记录主要字段：`gid`、`title`、`expectedFilename`、`selectedFilename`、`matchType`、`status`、`message`、`coverStatus`、`coverMessage`、`coverCheckedAt`、`galleryUrl`、`candidates`。每个候选包含 `filename`、`coverScore`、`databaseGid`。

### 处置端点

| 方法 | 路径 | 请求/说明 |
| --- | --- | --- |
| POST | `/api/archive-sync/{gid}/synchronize` | `{"filename":"实际文件.cbz"}`；确认文件并同步数据库/归档状态 |
| POST | `/api/archive-sync/{gid}/redownload` | 认领记录并启动单画廊重新下载；返回工作流标识 |

## 10. 自定义画廊合集

### 合集 CRUD

| 方法 | 路径 | 请求/响应 |
| --- | --- | --- |
| GET | `/api/collections` | 返回合集摘要：`id`、`name`、`description`、`itemCount`、`updatedAt` |
| POST | `/api/collections` | 创建合集，请求体见下方 |
| PUT | `/api/collections/{id}` | 更新合集，请求体同创建 |
| DELETE | `/api/collections/{id}` | 删除合集 |

创建/更新请求：

```json
{ "name": "合集名称", "description": "可选说明" }
```

`name` 必填且最长 200 字符；`description` 最长 1000 字符。

### 成员与建议

| 方法 | 路径 | 参数/请求 |
| --- | --- | --- |
| GET | `/api/collections/{id}/items` | 返回合集成员 |
| POST | `/api/collections/{id}/items` | `{"gids":[123,456],"source":"MANUAL"}` |
| DELETE | `/api/collections/{id}/items/{gid}` | 移除单个成员 |
| GET | `/api/collections/{id}/suggestions` | `limit=30`，返回标题、封面、元数据综合匹配建议 |
| GET | `/api/collections/gallery-search` | `keyword` 可选，`scope=unassigned\|all`，`limit=30` |

成员/候选字段包括 `gid`、`title`、`originalTitle`、`galleryUrl`、`pageCount`、`rating`、合集信息，以及建议场景下的 `score`、`titleSimilarity`、`coverSimilarity`、`metadataSimilarity`、`reason`。

### Komga Series 同步

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/collections/komga-series-sync/status` | 查询最近或当前同步任务状态 |
| POST | `/api/collections/komga-series-sync` | 启动合集到 Komga Series 的同步 |

同步任务已运行时返回业务码 `409`。

## 11. Temporal 监控

### `GET /api/temporal/monitor/workflows`

读取最近最多 1000 个工作流并按父子关系返回树。节点包含 `workflowId`、`runId`、`type`、`status`、`startTime`、`closeTime`、`historyLength`、`children`。

### `GET /api/temporal/monitor/workflows/{workflowId}/history`

可选 Query：`runId`。返回按事件顺序排列的可读日志：`eventId`、Unix 秒时间戳 `time`、`type`、`level`、`message`。

### `POST /api/temporal/monitor/workflows/{workflowId}/terminate`

可选 Query：`runId`、`reason`。默认原因为“用户在监控页面手动终止”。该操作不可撤销。

## 12. AI 服务内部接口

AI 服务端点不使用主服务的 `Result` 包装，而是直接返回 HTTP 状态和响应体。管理前端不直接调用这些端点，均由 `main-service` 转发。

`/api/ai/dynamic/**` 与 `/api/ai/embedding/**` 需要内部令牌请求头：

```text
X-AI-Internal-Token: <AI_INTERNAL_TOKEN>
```

`AI_INTERNAL_TOKEN` 少于 16 个字符时这两个前缀直接返回 HTTP `503`；令牌缺失或错误返回 `401`。`/api/ai/generate-summary` 与 `/api/ai/batch-translate-tags` 目前不校验该请求头。

### `POST /api/ai/generate-summary`

```json
{ "title": "画廊标题", "tags": ["language:chinese", "female:..."] }
```

成功响应是纯文本中文简介。AI 节点不可用时返回 HTTP `503` 和错误文本，其他内部错误返回 `500`。

### `POST /api/ai/batch-translate-tags`

```json
{ "tags": ["artist:aaa", "language:chinese"] }
```

成功响应为输入标签到中文翻译的 JSON 对象；空列表返回 `{}`。AI 节点不可用时返回 HTTP `503`，内部错误返回 `500`。

### `POST /api/ai/dynamic/models`

向任意 OpenAI 兼容端点探测模型列表：

```json
{ "baseUrl": "http://ollama:11434", "apiKey": "sk-...", "timeoutSeconds": 30 }
```

成功返回 `{"models":["qwen2.5-vl"]}`；参数非法返回 `400`，连接失败返回 `503`。

### `POST /api/ai/dynamic/chat`

```json
{
  "baseUrl": "http://ollama:11434",
  "apiKey": "sk-...",
  "model": "qwen2.5-vl",
  "prompt": "请依据证据判断……",
  "images": [{ "mimeType": "image/jpeg", "base64": "..." }],
  "temperature": 0.2,
  "timeoutSeconds": 120
}
```

`images` 可省略。成功返回 `{"content":"模型输出文本"}`；参数非法返回 `400`，模型调用失败返回 `503`。

### `GET /api/ai/embedding/status`

本地配置包括 `enabled`、`available`、`model`、`modelVersion`、`inputSize`、`modelPath`。`available` 仅表示本地功能已开启且模型文件存在。启用远端推理时，还会返回 `remoteEnabled` 及探测到的 `dinoVersion`、`clipVersion` 或故障说明 `remoteError`。远端 DINOv2 可用时，视觉 V3 与 AI 复核均可在没有本地模型的情况下运行。

### `POST /api/ai/embedding`

`multipart/form-data`，字段名 `image`，单文件上限 20 MB。成功返回：

```json
{ "model": "dinov2-small-int8", "modelVersion": "dinov2-small-int8-v1", "dimensions": 384, "values": [] }
```

`values` 为已做 L2 归一化的浮点向量。图片为空、无法解码或超过像素上限返回 `400`；功能未启用或模型缺失返回 `503`。

### 漫画正文内容理解透传

以下端点位于 `/api/ai/embedding/content`，同样属于需要 `X-AI-Internal-Token` 的前缀，由主服务调用。

- `GET /api/ai/embedding/content`：返回 Image AI `/v1/info` 中的 `content` 能力（OCR、版面、视觉描述、LLM 等是否可用）。
- `POST /api/ai/embedding/content/page`：`multipart/form-data`，字段为 `image`、`kind`（`ocr`、`layout` 或 `vision`）、`pageNumber`、`language`、`direction`、`context`，以及可选的 `prompt`（最多 8000 字符）。`prompt` 非空时会原样透传给 Image AI，用于覆盖默认的任务提示词；OCR 不使用该字段。`kind` 非法或 `prompt` 超过 8000 字符时返回 `400`。
- `POST /api/ai/embedding/content/summary`：JSON 请求包含 `segments`（每段含 `pages` 与 `text`）、`final`、`promptVersion` 和可选的 `prompt`。`segments` 不是数组、`prompt` 不是文本或超过 8000 字符时返回 `400`；下游模型不可用或证据不足时返回对应上游状态码（无法取得时 `503`）。

以上接口不直接暴露给浏览器；管理前端只调用主服务 `/api/comic-content/**`。

## 13. RSS 订阅

RSS 订阅把 EHentai 高级搜索条件固化成一条可轮询的订阅：内置 RSSHub 提供增量列表，主服务再按需在 EH 站内补查历史页，命中项可自动下载并归入画廊合集。全部端点只对管理员开放。

### 13.1 订阅模型

- 订阅主键为字符串，新建时由服务端生成。
- `name` 必填 1–100 字符；`tags` 去空去重后与 `keyword` 合并成一条检索表达式，合并后最长 2000 字符。
- 检索条件会转换成 EH 高级搜索的 `f_search` 查询串，再交给 RSSHub 的 `/ehentai/search` 路由；服务端会用它覆盖 `searchOptions.keyword` 并清空 `galleryUrls`。
- 首次策略：`NEW_ONLY`（默认）只收集订阅创建之后发布的条目；`CURRENT` 先回溯 `historyDays` 天。
- 检查间隔 `intervalMinutes` 为 5–1440 分钟（默认 15）；补查间隔 `backfillIntervalHours` 为 1–168 小时（默认 6）；单轮补查上限 `maxBackfillPages` 为 1–100 页（默认 10）。
- 每轮轮询先在 RSSHub 拉一页；当首次运行、上次失败、距上次成功超过两个检查周期、窗口内容整体变化或到达补查间隔时，再在 EH 搜索页按游标继续补查，直到越过基线时间或页数用尽；补查页之间固定休眠 5 秒。
- 检索条件或回溯窗口变化会提升条件版本 `revision`，旧版本的在途抓取结果不会写回；条目按版本保存检索条件快照。
- 成功轮询写入 `lastSuccessAt` 并按间隔排下次；失败写入 `lastError`、累加 `errorCount`，按 `max(5, intervalMinutes)` 分钟重试，成功后清零。
- `autoDownload=true` 时命中项进入下载队列，按 `RSS_BATCH_SIZE`（默认 25）成批、最多 `RSS_MAX_ACTIVE_BATCHES`（默认 2）个活动批次执行；条目状态最终以画廊下载记录为准。
- `collectionEnabled=true` 时命中项在入库后归入指定画廊合集；与已有画廊重复的条目按 `duplicate_of_gid` 归位到已有画廊。

### `GET /api/rss/subscriptions`

返回 `data`：

```json
{
  "records": [
    {
      "id": "8a1f0c1e-9d5b-4a4e-9d1f-6f0f1f2a3b4c",
      "revision": 2,
      "name": "示例订阅",
      "config": { "name": "示例订阅", "intervalMinutes": 30 },
      "route": "/ehentai/search/artist%3Aexample%24/0/bittorrent=false&embed_thumb=false",
      "collectionId": 3,
      "collectionName": "2026 精选",
      "collectionCounts": [ { "status": "SYNCED", "total": 4 } ],
      "matched": 1,
      "counts": [ { "status": "COLLECTED", "total": 12 } ],
      "enabled": true,
      "autoDownload": true,
      "baselineAt": "2026-01-01T00:00:00",
      "nextPollAt": "2026-01-01T00:15:00",
      "lastSuccessAt": "2026-01-01T00:00:10",
      "coverageAt": null,
      "lastBackfillAt": null,
      "scanCursor": null,
      "scanStartedAt": null,
      "scanBeforeAt": null,
      "scanPages": 0,
      "lastError": null,
      "errorCount": 0,
      "createdAt": "2026-01-01T00:00:00",
      "deleted": false
    }
  ],
  "enabled": true
}
```

`enabled` 为 RSS 总开关（配置项 `rss.enabled`）；`counts` 的 `status` 优先取下载任务状态，未进入下载时为 `BASELINE`（早于基线）或 `COLLECTED`（已收集）；`matched` 为命中重复画廊的条数；`config` 为保存的请求体快照。

### `POST /api/rss/subscriptions`

请求体：

```json
{
  "name": "示例订阅",
  "keyword": "artist:example",
  "tags": [ "language:chinese" ],
  "searchOptions": {
    "filterCats": 0,
    "minimumRating": 4,
    "language": "chinese",
    "pageAtLeast": 20
  },
  "intervalMinutes": 30,
  "enabled": true,
  "autoDownload": true,
  "collectionEnabled": true,
  "collectionId": 3,
  "initialMode": "NEW_ONLY",
  "historyDays": 7,
  "backfillIntervalHours": 6,
  "maxBackfillPages": 10
}
```

字段说明：

| 字段 | 必填 | 默认 | 说明 |
| --- | --- | --- | --- |
| `name` | 是 | — | 1–100 字符 |
| `keyword` | 否 | 空 | 参与合并成检索表达式 |
| `tags` | 否 | 空 | 去重后参与合并，合并表达式总长 ≤2000 字符 |
| `searchOptions` | 否 | 空对象 | 见下表 |
| `intervalMinutes` | 否 | 15 | 5–1440 |
| `enabled` | 否 | true | 是否参与轮询 |
| `autoDownload` | 否 | true | 命中项是否自动下载 |
| `collectionEnabled` | 否 | false | 命中项是否归入画廊合集 |
| `collectionId` | 条件 | — | `collectionEnabled=true` 时必填且必须存在 |
| `initialMode` | 否 | `NEW_ONLY` | `NEW_ONLY` / `CURRENT` |
| `historyDays` | 否 | 7 | 1–365，仅 `CURRENT` 有意义 |
| `backfillIntervalHours` | 否 | 6 | 1–168 |
| `maxBackfillPages` | 否 | 10 | 1–100 |

`searchOptions` 常用字段：`filterCats`（0–1023，分类排除码）、`minimumRating`（1–5）、`pageAtLeast` / `pageAtMost`（页数范围，`pageAtMost>0` 时不能小于 `pageAtLeast`）、`language`（`""`、`chinese`、`japanese`、`english`）、`searchExpungedGalleries`、`showOnlyWithTorrents`、`disableLanguageFilter`、`disableUploaderFilter`、`disableTagsFilter`。

成功返回 `data` 为 `{"id":"<订阅ID>"}`。常见错误（`400`）：名称、间隔、页数、首次策略、分类、评分、语言不合法；`所选画廊合集已不存在，请重新选择或新建`。

### `PUT /api/rss/subscriptions/{id}`

请求体同创建。服务端先锁行读取旧配置：当查询串、`initialMode` 或 `historyDays` 变化时 `revision+1`，并重置基线、补查游标、覆盖率与错误计数，避免旧版本结果污染新条件。订阅不存在返回 `400 订阅不存在`。

### `DELETE /api/rss/subscriptions/{id}`

软删除：置 `deleted=true`、`enabled=false`，返回成功消息。订阅不存在返回 `400 订阅不存在`。

### `POST /api/rss/subscriptions/{id}/enabled`

请求体 `{"enabled": true}`。启用时把 `nextPollAt` 置为当前时间，下一轮调度立即检查；停用只影响后续轮询，不取消在途任务。

### `POST /api/rss/subscriptions/{id}/poll`

立即触发一次检查并返回成功消息（只排队，不等待抓取完成）。订阅不存在或已删除返回 `400`。

### `POST /api/rss/subscriptions/{id}/retry`

手动重试该订阅的滞留条目：归位任务从 `FAILED`/`RETRY`/`CONFLICT`/`SKIPPED_EXISTING` 回到 `WAITING`，被阻断的画廊恢复 `未下载` 并释放下载许可，下载任务从 `FAILED`/`RETRY`/`BLOCKED` 回到 `PENDING` 且清空尝试次数。

### `GET /api/rss/subscriptions/{id}/items`

参数：`page`（默认 1）、`size`（默认 25，服务端限制 1–100）。返回 `data`：

```json
{
  "records": [
    {
      "subscriptionId": "8a1f0c1e-9d5b-4a4e-9d1f-6f0f1f2a3b4c",
      "revision": 2,
      "gid": 2412345,
      "token": "abc123",
      "url": "https://e-hentai.org/g/2412345/abc123/",
      "title": "示例画廊",
      "publishedAt": 1767225600000,
      "discoveredAt": 1767225605000,
      "eligible": true,
      "searchQuery": "artist:example$language:chinese$",
      "status": "IMPORTED",
      "attempts": 1,
      "lastError": null,
      "workflowId": "eh-2412345",
      "downloadStatus": "COMPLETED",
      "duplicateOfGid": null,
      "collectionStatus": "SYNCED",
      "collectionError": null
    }
  ],
  "total": 42
}
```

`total` 为该订阅累计发现的条目数；`status` 优先取下载任务状态，其次是 `COLLECTED` / `BASELINE`；`searchQuery` 为该条件版本保存的关键词快照。

### `GET /api/rss/subscriptions/{id}/runs`

返回最近 100 次轮询记录（按开始时间倒序）：`id`、`subscriptionId`、`revision`、`startedAt`、`finishedAt`、`status`（`RUNNING` / `SUCCESS` / `ERROR`）、`discoveredCount`、`pages`、`message`。

### `POST /api/rss/subscriptions/preview`

用请求体中的检索条件试抓一次 RSSHub，不落库、不下载。请求体字段与创建订阅相同（只使用 `keyword`、`tags`、`searchOptions`）。返回 `data`：

```json
[
  {
    "gid": 2412345,
    "token": "abc123",
    "url": "https://e-hentai.org/g/2412345/abc123/",
    "title": "示例画廊",
    "publishedAt": 1767225600000
  }
]
```

RSS 总开关关闭、RSSHub 不可达或返回非 2xx 时返回 `503`，消息中会带上代理/域名/连接类原因的中文提示。

### `GET /api/rss/analytics`

返回 RSS 维度的聚合统计（14 天趋势），供数据概览页使用：

| 键 | 说明 |
| --- | --- |
| `overview` | 总数与流转：`subscriptions`、`activeSubscriptions`、`collectionSubscriptions`、`discovered`、`eligible`、`imported`、`matched`、`placed`、`pendingReview`、`waitingPlacement`、`conflicts`、`failed`、`skipped`、`unplaced`、`matchRate`、`placementRate` |
| `funnel` | 漏斗：发现 → 满足条件 → 已入库 → 匹配已有 → 已归合集，每项 `{name,value,key}` |
| `placement` | 归位状态分布：每项 `{status,name,value}`，`name` 为中文展示名 |
| `subscriptions` | 按订阅明细，含发现/入库/匹配/归位/冲突/失败计数与最近轮询状态 |
| `daily` | 按天趋势，每项 `{date,discovered,eligible,placed}`，缺失日期补零 |
| `trendDays` | 趋势天数（14） |
| `generatedAt` | 生成时间（ISO-8601） |

## 14. 流量与代理

EH 与 Pixiv 两侧的请求速率和 HTTP 代理都在前端「流量与代理」页维护，保存后写入 Redis，各服务约 2 秒内读取生效。

### `GET /api/eh/traffic-settings`

返回 EH 画廊请求速率设置：

```json
{
  "enabled": true,
  "limitForPeriod": 60,
  "refreshPeriodSeconds": 60,
  "timeoutSeconds": 120,
  "proxyCooldownSeconds": 300
}
```

| 字段 | 范围 | 默认 | 说明 |
| --- | --- | --- | --- |
| `enabled` | — | true | 是否启用限流 |
| `limitForPeriod` | 1–6000 | 60 | 每个刷新周期允许的请求数 |
| `refreshPeriodSeconds` | 1–3600 | 60 | 刷新周期（秒） |
| `timeoutSeconds` | 1–3600 | 120 | 等待许可的最长时间（秒） |
| `proxyCooldownSeconds` | 0–3600 | 300 | 401/403/429/502 时的代理冷却时间（秒） |

设置保存在 Redis 哈希 `eh:traffic:settings:v1`；未保存过时回落到 `eh-config.rate-limit` 的配置值。

### `PUT /api/eh/traffic-settings`

请求体同上，五个字段按 `RateSettings` 解析：任一数值字段越界或缺失（缺省为 0）返回 `400 EH 流量设置超出允许范围`，`enabled` 缺省为 `false`。保存后立即应用到当前实例。

### `GET /api/pixiv/traffic-settings`

返回 Pixiv 请求速率：

```json
{ "requestsPerMinute": 12, "maxConcurrent": 1 }
```

| 字段 | 范围 | 默认 | 说明 |
| --- | --- | --- | --- |
| `requestsPerMinute` | 1–600 | 12 | 每分钟请求数上限，默认约每 5 秒一次 |
| `maxConcurrent` | 1–8 | 1 | 同时进行的请求数 |

该设置同时约束 Pixiv 登录校验、检索、详情与内嵌图元数据请求，由 Java 服务与 `pixiv-worker` 共同读取。

### `PUT /api/pixiv/traffic-settings`

请求体同上，越界返回 `400 Pixiv 流量设置超出允许范围`。

### `GET /api/pixiv/proxy-settings`

返回当前共享 HTTP 代理：

```json
{ "url": "http://10.10.10.32:7893", "username": "user", "passwordConfigured": true, "source": "SAVED" }
```

`source` 为 `SAVED`（Redis 中已保存）或 `ENVIRONMENT`（来自环境变量）；密码永不明文返回，只用 `passwordConfigured` 表示是否已配置。

### `PUT /api/pixiv/proxy-settings`

请求体：

```json
{ "url": "http://10.10.10.32:7893", "username": "user", "password": "secret", "clearPassword": false }
```

- `url` 必须是纯 `http://host:port`，不能带账号密码、路径、查询串或片段，否则返回 `400 代理地址须为不含账号密码的 HTTP URL，如 http://10.10.10.32:7893`。
- `username` 最长 256 字符且不能含换行。
- `password` 为空表示保留旧密码；`clearPassword=true` 时清空密码，且不能与 `password` 同时提供（`400 不能同时设置和清除代理密码`）；只给密码不给用户名返回 `400 代理密码需要用户名`。
- 密码使用 `AI_CONFIG_MASTER_KEY` 加密后写入 Redis，明文不落库；该密钥缺失或少于 16 字符时 `main-pixiv` 启动即失败，部署前必须先配置。

该代理写入 Redis 键 `pixiv:proxy:settings:v1`，EH 与 Pixiv 共用：优先级为 Redis 保存值 → `PIXIV_PROXY`/`PIXIV_PROXY_USERNAME`/`PIXIV_PROXY_PASSWORD`（未设置密码时回退 `PROXY_USERNAME`/`PROXY_PASSWORD`）→ `eh-config.proxy-pool` → `eh-config.proxy`。`PIXIV_PROXY` 同时用于 Pixiv 封面与内嵌图下载。

## 15. Pixiv 小说服务

`main-pixiv` 独立部署在 8003，负责 Pixiv 账号池、小说检索与抓取、EPUB 生成、归档与 Komga 入库，以及订阅轮询。抓取与打包由 Temporal 工作流驱动，实际网络访问由 `pixiv-worker`（Python Activity Worker）执行。

### 15.1 服务约定

- 全部端点挂在 `/api/pixiv` 前缀下（前端同源访问时由 Nginx 转发到 8003），返回统一包装 `Result`，`code=200` 表示成功。
- 参数校验失败返回 HTTP 400，服务未就绪、上游异常或工作流不可用时返回 HTTP 503；这两种情况的 Body 中 `code` 与 HTTP 状态一致，例如 `{"code":400,"msg":"...","timestamp":1767225600000}`。
- 导入类接口只负责启动工作流并立即返回 `workflowId`，真正的抓取、打包、归档是异步的，用 `GET /api/pixiv/novels/{id}/events` 或仪表盘观察进度。
- 所有时间字段为服务端本地时间，JSON 中为 ISO-8601 字符串且不带时区（如 `2026-01-01T10:05:00`）。

### 15.2 账号池

### `GET /api/pixiv/accounts`

返回账号列表，按 `priority` 升序、`id` 升序排序（数值越小越优先被调度）：

```json
[
  {
    "id": 1,
    "accountName": "主账号",
    "pixivUserId": "1234567",
    "pixivUserName": "example",
    "status": "ACTIVE",
    "cooldownUntil": null,
    "priority": 10,
    "totalRequests": 128,
    "lastUsedAt": "2026-01-01T10:00:00",
    "lastError": null
  }
]
```

`status` 取值：`ACTIVE`（可用）、`RATE_LIMITED`（429 冷却中）、`EXPIRED`（refresh token 失效）、`DISABLED`（手动停用）。refresh token 不返回。

### `POST /api/pixiv/accounts/oauth/start`

启动浏览器授权。请求体：

```json
{ "accountName": "主账号", "priority": 10, "enabled": true, "accountId": null }
```

`accountId` 非空时表示给既有账号换绑，服务端会先校验账号存在。返回：

```json
{
  "state": "…",
  "loginUrl": "https://app-api.pixiv.net/web/v1/login?code_challenge=…&code_challenge_method=S256&client=pixiv-android",
  "expiresInSeconds": 300
}
```

打开 `loginUrl` 完成登录后，浏览器会跳转到 `https://app-api.pixiv.net/web/v1/users/auth/pixiv/callback?code=…&state=…`；把整段回调地址或其中的 `code` 交给下一步即可。

### `POST /api/pixiv/accounts/oauth/complete`

请求体：

```json
{ "state": "…", "authorizationCode": "https://app-api.pixiv.net/web/v1/users/auth/pixiv/callback?code=…&state=…" }
```

`authorizationCode` 可以直接粘贴回调地址，服务端会从中提取 `code`；也可以只填纯授权码（`[A-Za-z0-9_-]`，8–512 字符）。服务端用授权码换取 token，保存 refresh token 并回填 `pixivUserId`/`pixivUserName`，返回账号视图。`state` 过期或不存在返回 `400 Pixiv 授权 state 无效`，换取失败返回 `400 Pixiv 授权换取 token 失败`。

### `POST /api/pixiv/accounts`

直接写入 refresh token，适合已有 token 的场景：

```json
{ "accountName": "备用账号", "refreshToken": "…", "priority": 20, "enabled": true }
```

`priority` 空默认 10，`enabled` 空默认 true；名称 1–128 字符，优先级 0–1000。

### `PUT /api/pixiv/accounts/{id}`

请求体同创建；`refreshToken` 为空表示保留原 token，非空会替换并解除冷却。

### `DELETE /api/pixiv/accounts/{id}`

删除账号，不存在返回 `400 Pixiv 账号不存在`。

### `POST /api/pixiv/accounts/{id}/verify`

通过 Temporal 调用 `pixiv-worker` 校验 token 并回填 Pixiv 用户信息。校验结果无效时返回 `503 Pixiv token 校验失败`；若工作流以 `TokenExpiredException` 失败，服务端先把账号置为 `EXPIRED`；以 `RateLimitException` 失败则置为 `RATE_LIMITED` 并冷却 30 分钟，这两种情况会把 Temporal 异常原样抛出，通常落到 HTTP `500`，页面会提示“校验失败”。

账号调度规则：按 `priority` 升序（数字越小越优先，默认 10）、`COALESCE(last_used_at,'1970-01-01')` 升序、`id` 升序选取第一个不在冷却期的启用账号，取用时加行锁 `FOR UPDATE SKIP LOCKED`，多实例不会重复派发；无可用账号时导入工作流等待 5 分钟后重试，最多 20 次。

### 15.3 作品、检索与导入

### `GET /api/pixiv/novels?limit=50`

最近入库的作品（按更新时间倒序），`limit` 默认 50、收敛到 1–200。

### `GET /api/pixiv/novels/gallery?page=1&size=50&keyword=`

分页浏览已抓取的 Pixiv 作品，`page` 从 1 开始，`size` 收敛到 1–100；`keyword` 模糊匹配标题、作者或系列标题。返回 `List<PixivNovel>`，每条附带 `collectionNames`。

### `GET /api/pixiv/novels/{id}`

返回单条作品；不存在返回 HTTP 404、Body `{"code":404,"msg":"Novel not found",…}`。作品字段：

```json
{
  "id": 12,
  "novelId": 987654,
  "seriesId": 4321,
  "seriesTitle": "示例系列",
  "seriesOrder": 1,
  "title": "第一章",
  "authorId": "1111",
  "authorName": "作者名",
  "caption": "简介",
  "tags": "[\"language:chinese\"]",
  "textLength": 12345,
  "coverUrl": "https://i.pximg.net/…",
  "status": "IMPORTED",
  "archivePath": "作者/示例系列/[pixiv-s4321] 示例系列.epub",
  "komgaBookId": "…",
  "lastError": null,
  "createdAt": "2026-01-01T10:00:00",
  "updatedAt": "2026-01-01T10:05:00",
  "sourceUrl": "https://www.pixiv.net/novel/show.php?id=987654",
  "komgaUrl": "https://komga.example.com/book/…",
  "collectionNames": [ "2026 精选" ]
}
```

`status` 流转：`FETCHING`（抓取中）→ `PACKAGING`（生成 EPUB）→ `IMPORTED`（已入库 Komga）或 `FAILED`。

### `GET /api/pixiv/novels/{id}/events`

返回该作品最近 100 条导入事件，按时间倒序：`{ "status": "IMPORTED", "message": "已入库 Komga：…", "createdAt": "…" }`。

### `POST /api/pixiv/novels/import-status`

批量查询入库状态。请求体：

```json
{ "novelIds": [ 987654 ], "seriesIds": [ 4321 ] }
```

两个数组各最多 200 个，且都必须是正整数，否则返回 `400 Pixiv 状态查询参数非法`。返回：

```json
{
  "novels": { "987654": "IMPORTED" },
  "mergedSeriesIds": [ 4321 ]
}
```

`mergedSeriesIds` 表示这些系列当前是按合并模式入库的。

### `GET /api/pixiv/novels/lookup/novel/{id}`

直接调用 Pixiv 查询作品元数据（不落库），返回 `novelId`、`title`、`authorId`、`authorName`、`tags`、`caption`、`seriesId`、`seriesOrder`、`content`、`coverUrl`、`embeddedImages`。`id≤0` 返回 `400 Pixiv 作品 ID 非法`。

### `GET /api/pixiv/novels/lookup/series/{id}?lastOrder=`

按章节游标查询系列。返回 `seriesId`、`seriesTitle`、`totalNovels`、`hasNext`、`nextLastOrder` 与 `chapters`（每项 `novelId`、`seriesOrder`、`title`）。`id≤0` 或 `lastOrder<0` 返回 `400 Pixiv 系列 ID 或游标非法`。

### `GET /api/pixiv/novels/search`

参数：`keyword`（必填，≤200 字符）、`searchTarget`（默认 `partial_match_for_tags`，可选 `partial_match_for_tags`、`exact_match_for_tags`、`text`、`keyword`）、`sort`（默认 `date_desc`，可选 `date_desc`、`date_asc`）、`offset`（默认 0，≥0）。返回：

```json
{
  "hasNext": true,
  "nextOffset": 30,
  "novels": [ { "novelId": 987654, "title": "第一章", "authorName": "作者名" } ]
}
```

### `POST /api/pixiv/novels/search`

结构化检索，请求体：

```json
{
  "keyword": "关键字",
  "tags": [ "language:chinese" ],
  "authorId": "1111",
  "authorName": "作者名",
  "searchTarget": "partial_match_for_tags",
  "sort": "date_desc",
  "offset": 0
}
```

校验：`keyword` ≤200、`tags` ≤10 项且每项 ≤64 字符、`authorName` ≤255、`authorId` 只能由数字组成且 ≤20 位、`searchTarget` 与 `sort` 取值同上，至少提供关键词/标签/作者之一（否则 `400 请输入关键词、标签或 Pixiv 作者`）。

### `POST /api/pixiv/novels/{id}/import`

参数：`seriesId`（长整型，可空）、`collectionId`（长整型，可空）、`seriesImportMode`（默认 `MERGED`，可选 `MERGED`/`SPLIT`）。返回：

```json
{ "workflowId": "pixiv-novel-987654" }
```

工作流 ID 规则：单篇 `pixiv-novel-{novelId}`，系列合并 `pixiv-series-{seriesId}`，系列拆分 `pixiv-series-split-{seriesId}`；同一目标已在运行则直接返回既有 ID。`SPLIT` 必须提供 `seriesId`，否则返回 `400 SPLIT 模式必须指定系列 ID`；`collectionId` 不存在返回 `400 Pixiv 收藏夹不存在`。

导入行为：系列超过 `PIXIV_MAX_SERIES_CHAPTERS`（默认 500）章会拒绝；合并模式生成一个 `[pixiv-s{seriesId}] {系列标题}.epub`，拆分模式每章生成 `[pixiv-{novelId}] {标题}.epub`，拆分完成后删除旧的合并版。归档成功后工作流会调用 Komga 扫描并等待书目确认，把 `komgaBookId` 写回作品记录（可在作品详情与导入事件中看到）；接口本身只返回 `workflowId`。

### 15.4 收藏夹

### `GET /api/pixiv/collections`

返回收藏夹列表：`id`、`name`、`description`、`komgaCollectionId`、`createdAt`、`updatedAt`、`itemCount`。

### `POST /api/pixiv/collections`

请求体 `{"name":"收藏夹名","description":"说明"}`；名称必填 1–120 字符，说明 ≤1000 字符。

### `PUT /api/pixiv/collections/{id}`

请求体同上，会同步修改 Komga 中同名合集。

### `DELETE /api/pixiv/collections/{id}`

删除收藏夹并删除 Komga 侧对应合集。

### `GET /api/pixiv/collections/{id}/books`

返回收藏夹内的作品（`List<PixivNovel>`，按加入顺序）。

### `POST /api/pixiv/collections/{id}/books`

请求体为作品 ID 数组：`[987654, 987655]`，数量 1–100。只有已成功导入（`status=IMPORTED` 且已有 Komga 书目 ID）的作品才能加入，否则返回 `400 作品尚未导入：<id>`。服务端写库并把书目加入 Komga 对应合集。

### 15.5 订阅

Pixiv 订阅按周期检查「检索条件」或「系列」的更新，可自动导入新章节。

### `GET /api/pixiv/subscriptions`

返回订阅列表，主要字段：`id`、`name`、`scope`（`SEARCH`/`SERIES`）、`keyword`、`tags`、`authorId`、`authorName`、`searchTarget`、`seriesId`、`seriesTitle`、`intervalMinutes`、`maxPages`、`enabled`、`autoImport`、`initialMode`（`NEW_ONLY`/`CURRENT`）、`seriesImportMode`（`MERGED`/`SPLIT`）、`initialScanDone`、`collectionId`、`nextPollAt`、`lastPollAt`、`lastSuccessAt`、`lastError`、`createdAt`、`updatedAt`。

### `POST /api/pixiv/subscriptions`

请求体：

```json
{
  "name": "示例订阅",
  "scope": "SEARCH",
  "keyword": "关键字",
  "tags": [ "language:chinese" ],
  "authorName": "作者名",
  "searchTarget": "partial_match_for_tags",
  "seriesId": null,
  "seriesTitle": null,
  "intervalMinutes": 60,
  "maxPages": 3,
  "enabled": true,
  "autoImport": true,
  "initialMode": "NEW_ONLY",
  "seriesImportMode": "MERGED",
  "collectionId": 3,
  "selectedNovelIds": [ 987654 ]
}
```

校验要点：名称 1–120；`scope` 只能是 `SEARCH`/`SERIES`；`tags` ≤10 项且每项 ≤64、`keyword` ≤200、`authorName` ≤255、`authorId` 仅数字 ≤20 位；`SEARCH` 至少提供关键词/标签/作者之一；`SERIES` 必须提供 `seriesId>0`；`intervalMinutes` 15–10080（默认 60）；`maxPages` 1–10（默认 3）；`seriesImportMode` 只能是 `MERGED`/`SPLIT`；`selectedNovelIds` ≤100 且为正整数。`initialMode=CURRENT` 时首次检查会把已有章节全部视为待补。

创建成功时返回完整订阅对象（`data` 为 `PixivSubscription`，含 `id`、`initialScanDone`、`nextPollAt` 等字段），前端一般用 `data.id` 记录新订阅。

### `PUT /api/pixiv/subscriptions/{id}`

请求体同创建。当订阅为 `SERIES` 且 `autoImport=true`、`seriesImportMode` 发生变化时，服务端会用已发现的第一章重新触发一次导入，把既有系列从合并版切成拆分版（或反向）。

### `DELETE /api/pixiv/subscriptions/{id}`

删除订阅及其条目关联。

### `GET /api/pixiv/subscriptions/{id}/items`

返回订阅条目：`subscriptionId`、`novelId`、`seriesId`、`title`、`status`（`DISCOVERED` / `IMPORTING` / `IMPORTED` / `FAILED`）、`discoveredAt`、`updatedAt`。

### `POST /api/pixiv/subscriptions/{id}/poll`

立即检查一次（同步等待本次检查结束）。失败返回 `503`，消息前缀 `Pixiv 订阅检查失败：`，例如 `没有可用的 Pixiv 账号`。

### 15.6 仪表盘

### `GET /api/pixiv/dashboard`

```json
{
  "total": 120,
  "imported": 100,
  "inProgress": 3,
  "failed": 2,
  "discovered": 15,
  "assigned": 12,
  "collections": 4,
  "subscriptions": 3,
  "activeSubscriptions": 2,
  "recent": [
    { "novelId": 987654, "title": "第一章", "authorName": "作者名", "status": "IMPORTED", "updatedAt": "2026-01-01T10:05:00" }
  ]
}
```

### 15.7 归档与 Komga 约定

- 归档目录：系列作品为 `{作者}/{系列标题}/`，单篇为 `{作者}/`；有收藏夹时前面再加 `Collections/{收藏夹名}/`。文件名前缀：单篇 `[pixiv-{novelId}]`，合并系列 `[pixiv-s{seriesId}]`。
- 写入顺序：本地挂载目录（`PIXIV_ARCHIVE_MOUNT_PATH`）→ SMB（`SMB_HOST`/`SMB_SHARE`）→ SFTP（`PIXIV_SFTP_*`），三者都未配置时导入失败。
- Komga 库由 `PIXIV_KOMGA_LIBRARY_ID` 指定，必须是与 EH 分开的 Pixiv 书库；归档后会触发该库扫描并等待书目出现。收藏夹对应 Komga 合集，名称带 `[Pixiv]` 前缀以便与 EH 合集区分。
- 失败会写入 `lastError` 并在作品事件表中留痕；重试前建议先确认归档目录可写、Komga 可访问、`pixiv-worker` 在线。

## 16. Actuator

| 路径 | 认证 | 说明 |
| --- | --- | --- |
| `/actuator/health` | 无 | 健康检查 |
| `/actuator/info` | 无 | 应用信息 |
| `/actuator/prometheus` | 无 | Prometheus 指标 |
| `/actuator/**` 其他端点 | 管理员 JWT | Spring Boot 运维端点 |

Redis 探测也计入健康检查：Redis 不可达时 `/actuator/health` 会变为 `DOWN`。确认不依赖 Redis（已降级为进程内实现）时，可设置 `MANAGEMENT_HEALTH_REDIS_ENABLED=false` 关闭该项。

## 17. 完整端点索引

| 分组 | 方法 | 路径 |
| --- | --- | --- |
| 认证 | POST | `/api/auth/login` |
| 认证 | POST | `/api/auth/logout` |
| 认证 | POST | `/api/auth/change-password` |
| 自动化 | POST | `/api/temporal/eh/start` |
| 自动化 | POST | `/api/temporal/eh/retry-failed` |
| 自动化 | POST | `/api/temporal/eh/test-email` |
| Komga | POST | `/api/temporal/eh/collections/build-by-tags` |
| Komga | POST | `/api/temporal/eh/sync-tags` |
| Komga | POST | `/api/temporal/eh/batch-refresh-metadata` |
| Komga | POST | `/api/temporal/eh/batch-update-filesize` |
| Dashboard | GET | `/api/dashboard/stats` |
| Dashboard | GET | `/api/dashboard/analytics` |
| Dashboard | GET | `/api/dashboard/status-distribution` |
| Dashboard | GET | `/api/dashboard/download-progress` |
| Dashboard | GET | `/api/dashboard/db-status` |
| Dashboard | GET | `/api/dashboard/file-size-distribution` |
| Dashboard | GET | `/api/dashboard/crawl-timeline` |
| Dashboard | GET | `/api/dashboard/tag-stats` |
| Dashboard | GET | `/api/dashboard/tag-network` |
| Dashboard | GET | `/api/dashboard/tag-network/neighbors` |
| Dashboard | GET | `/api/dashboard/galleries` |
| 画廊预览 | GET | `/api/dashboard/gallery-media/{gid}` |
| 画廊预览 | GET | `/api/dashboard/gallery-media/{gid}/cover` |
| 画廊预览 | GET | `/api/dashboard/gallery-media/{gid}/images/{index}` |
| 画廊预览 | GET | `/api/dashboard/komga-link/{gid}` |
| Dashboard | GET | `/api/dashboard/suggestions` |
| Dashboard | GET | `/api/dashboard/tag-translations` |
| Dashboard | POST | `/api/dashboard/tag-translations/refresh` |
| Dashboard | GET | `/api/dashboard/tag-detail` |
| 去重审核 | GET | `/api/dedupe-reviews` |
| 去重参数 | GET | `/api/dedupe-settings` |
| 去重参数 | PUT | `/api/dedupe-settings` |
| 去重审核 | POST | `/api/dedupe-reviews/{id}/resolve` |
| 去重审核 | POST | `/api/dedupe-reviews/{id}/ai-review` |
| 去重审核 | POST | `/api/dedupe-reviews/{id}/refresh-visual` |
| Komga 复核 | GET | `/api/komga-import-reviews` |
| Komga 复核 | POST | `/api/komga-import-reviews/{gid}/retry` |
| Komga 关联刷新 | POST | `/api/komga-id-refresh` |
| Komga 关联刷新 | GET | `/api/komga-id-refresh/status` |
| Komga 关联刷新 | POST | `/api/komga-id-refresh/cancel` |
| 视觉去重 | GET | `/api/visual-dedup/status` |
| 视觉去重 | POST | `/api/visual-dedup/refresh` |
| 视觉去重 | POST | `/api/visual-dedup/refresh/retry` |
| 视觉去重 | POST | `/api/visual-dedup/ai-review` |
| 视觉去重 | GET | `/api/visual-dedup/ai-review/{jobId}` |
| 归档同步 | GET | `/api/archive-sync/status` |
| 归档同步 | POST | `/api/archive-sync/scan` |
| 归档同步 | POST | `/api/archive-sync/cover-match` |
| 归档同步 | GET | `/api/archive-sync/reviews` |
| 归档同步 | POST | `/api/archive-sync/{gid}/synchronize` |
| 归档同步 | POST | `/api/archive-sync/{gid}/redownload` |
| 合集 | GET | `/api/collections` |
| 合集 | POST | `/api/collections` |
| 合集 | PUT | `/api/collections/{id}` |
| 合集 | DELETE | `/api/collections/{id}` |
| 合集 | GET | `/api/collections/{id}/items` |
| 合集 | POST | `/api/collections/{id}/items` |
| 合集 | DELETE | `/api/collections/{id}/items/{gid}` |
| 合集 | GET | `/api/collections/{id}/suggestions` |
| 合集 | GET | `/api/collections/gallery-search` |
| 合集 | GET | `/api/collections/komga-series-sync/status` |
| 合集 | POST | `/api/collections/komga-series-sync` |
| Temporal | GET | `/api/temporal/monitor/workflows` |
| Temporal | GET | `/api/temporal/monitor/workflows/{workflowId}/history` |
| Temporal | POST | `/api/temporal/monitor/workflows/{workflowId}/terminate` |
| AI | POST | `/api/ai/generate-summary` |
| AI | POST | `/api/ai/batch-translate-tags` |
| AI | POST | `/api/ai/dynamic/models` |
| AI | POST | `/api/ai/dynamic/chat` |
| AI | GET | `/api/ai/embedding/status` |
| AI | POST | `/api/ai/embedding` |
| AI 配置 | GET | `/api/ai/config/providers` |
| AI 配置 | POST | `/api/ai/config/providers` |
| AI 配置 | PUT | `/api/ai/config/providers/{id}` |
| AI 配置 | DELETE | `/api/ai/config/providers/{id}` |
| AI 配置 | POST | `/api/ai/config/providers/{id}/models` |
| AI 配置 | GET | `/api/ai/config/use-cases` |
| AI 配置 | PUT | `/api/ai/config/use-cases/{useCase}` |
| AI 配置 | GET | `/api/ai/config/use-cases/{useCase}/default-prompt` |
| 漫画正文提示词 | GET | `/api/comic-content/prompts` |
| 漫画正文提示词 | POST | `/api/comic-content/prompts` |
| 漫画正文提示词 | POST | `/api/comic-content/prompts/{version}/activate` |
| RSS 订阅 | GET | `/api/rss/subscriptions` |
| RSS 订阅 | POST | `/api/rss/subscriptions` |
| RSS 订阅 | PUT | `/api/rss/subscriptions/{id}` |
| RSS 订阅 | DELETE | `/api/rss/subscriptions/{id}` |
| RSS 订阅 | POST | `/api/rss/subscriptions/{id}/enabled` |
| RSS 订阅 | POST | `/api/rss/subscriptions/{id}/poll` |
| RSS 订阅 | POST | `/api/rss/subscriptions/{id}/retry` |
| RSS 订阅 | GET | `/api/rss/subscriptions/{id}/items` |
| RSS 订阅 | GET | `/api/rss/subscriptions/{id}/runs` |
| RSS 订阅 | POST | `/api/rss/subscriptions/preview` |
| RSS 订阅 | GET | `/api/rss/analytics` |
| 流量设置 | GET | `/api/eh/traffic-settings` |
| 流量设置 | PUT | `/api/eh/traffic-settings` |
| Pixiv 账号 | GET | `/api/pixiv/accounts` |
| Pixiv 账号 | POST | `/api/pixiv/accounts/oauth/start` |
| Pixiv 账号 | POST | `/api/pixiv/accounts/oauth/complete` |
| Pixiv 账号 | POST | `/api/pixiv/accounts` |
| Pixiv 账号 | PUT | `/api/pixiv/accounts/{id}` |
| Pixiv 账号 | DELETE | `/api/pixiv/accounts/{id}` |
| Pixiv 账号 | POST | `/api/pixiv/accounts/{id}/verify` |
| Pixiv 作品 | GET | `/api/pixiv/novels` |
| Pixiv 作品 | GET | `/api/pixiv/novels/gallery` |
| Pixiv 作品 | GET | `/api/pixiv/novels/{id}` |
| Pixiv 作品 | GET | `/api/pixiv/novels/{id}/events` |
| Pixiv 作品 | POST | `/api/pixiv/novels/import-status` |
| Pixiv 作品 | GET | `/api/pixiv/novels/lookup/novel/{id}` |
| Pixiv 作品 | GET | `/api/pixiv/novels/lookup/series/{id}` |
| Pixiv 作品 | GET | `/api/pixiv/novels/search` |
| Pixiv 作品 | POST | `/api/pixiv/novels/search` |
| Pixiv 作品 | POST | `/api/pixiv/novels/{id}/import` |
| Pixiv 收藏夹 | GET | `/api/pixiv/collections` |
| Pixiv 收藏夹 | POST | `/api/pixiv/collections` |
| Pixiv 收藏夹 | PUT | `/api/pixiv/collections/{id}` |
| Pixiv 收藏夹 | DELETE | `/api/pixiv/collections/{id}` |
| Pixiv 收藏夹 | GET | `/api/pixiv/collections/{id}/books` |
| Pixiv 收藏夹 | POST | `/api/pixiv/collections/{id}/books` |
| Pixiv 订阅 | GET | `/api/pixiv/subscriptions` |
| Pixiv 订阅 | POST | `/api/pixiv/subscriptions` |
| Pixiv 订阅 | PUT | `/api/pixiv/subscriptions/{id}` |
| Pixiv 订阅 | DELETE | `/api/pixiv/subscriptions/{id}` |
| Pixiv 订阅 | GET | `/api/pixiv/subscriptions/{id}/items` |
| Pixiv 订阅 | POST | `/api/pixiv/subscriptions/{id}/poll` |
| Pixiv 仪表盘 | GET | `/api/pixiv/dashboard` |
| Pixiv 流量 | GET | `/api/pixiv/traffic-settings` |
| Pixiv 流量 | PUT | `/api/pixiv/traffic-settings` |
| Pixiv 代理 | GET | `/api/pixiv/proxy-settings` |
| Pixiv 代理 | PUT | `/api/pixiv/proxy-settings` |
