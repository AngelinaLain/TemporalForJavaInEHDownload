# main-pixiv

Java 17 / Spring Boot 3.2.4 service on port 8003. It registers workflows and local activities on `pixiv-service-queue`; a separate Python `temporalio` worker must register `verify_pixiv_token`, `search_pixiv_novels`, `fetch_pixiv_series`, and `fetch_pixiv_novel` on `pixiv-crawl-queue` before requests can run.

## Configuration

- Reuses `DB_NAME` so the service can verify main-service administrator JWT credential versions. Flyway uses the independent `pixiv_flyway_schema_history` table.
- Requires `AI_CONFIG_MASTER_KEY` for AES-GCM token storage, `JWT_SECRET`, `ADMIN_USERNAME`, MySQL, Redis, Temporal, `PIXIV_KOMGA_LIBRARY_ID`, `KOMGA_URL`, and `KOMGA_API_KEY`.
- Mount mode: set `PIXIV_ARCHIVE_HOST_PATH` and launch with `docker-compose.mount.yml`. The Pixiv path must be the root of its dedicated Komga library.
- Remote mode: leave `PIXIV_ARCHIVE_MOUNT_PATH` empty and provide `SMB_HOST` / `SMB_SHARE`, with `PIXIV_SYNOLOGY_TARGET_DIR` relative to that share. Alternatively set `PIXIV_SFTP_HOST`, user, password, known-hosts file, and an absolute `PIXIV_SYNOLOGY_TARGET_DIR`.
- `PIXIV_PROXY` is used only for cover requests in Java. The Python worker must apply the same proxy only to `AppPixivAPI` requests and must not set container-wide HTTP proxy variables.
- `deploy/nacos/main-pixiv.yaml` is the optional Nacos Data ID template.

## API

All `/api/pixiv/**` routes require the existing administrator Bearer JWT. Account endpoints: `GET/POST /api/pixiv/accounts`, `PUT/DELETE /api/pixiv/accounts/{id}`, and `POST /api/pixiv/accounts/{id}/verify`. Novel endpoints: `GET /api/pixiv/novels/search`, `POST /api/pixiv/novels/{id}/import?seriesId=...`, `GET /api/pixiv/novels`, and `GET /api/pixiv/novels/{id}`. Account responses never include refresh tokens.

## Temporal data protection

The specified Java/Python activity contract sends `refresh_token` and fetched novel bodies as Temporal payloads. Temporal history therefore contains sensitive token and content data even though MySQL token storage is encrypted. Restrict Temporal namespace and persistence access; configure a shared Java/Python payload codec before using a shared or externally managed Temporal cluster. History payload encryption is not supplied by this module alone because it must be configured on both worker runtimes.
