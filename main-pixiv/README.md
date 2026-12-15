# main-pixiv

Java 17 / Spring Boot 3.2.4 service on port 8003. It registers workflows and local activities on `pixiv-service-queue`; a separate Python `temporalio` worker must register `verify_pixiv_token`, `search_pixiv_novels`, `fetch_pixiv_series`, and `fetch_pixiv_novel` on `pixiv-crawl-queue` before requests can run.

## Configuration

- Reuses `DB_NAME` so the service can verify main-service administrator JWT credential versions. Flyway uses the independent `pixiv_flyway_schema_history` table.
- Requires `AI_CONFIG_MASTER_KEY` for AES-GCM token storage, `JWT_SECRET`, `ADMIN_USERNAME`, MySQL, Redis, Temporal, `PIXIV_KOMGA_LIBRARY_ID`, `KOMGA_URL`, and `KOMGA_API_KEY`.
- Mount mode: set `PIXIV_ARCHIVE_HOST_PATH` and launch with `docker-compose.mount.yml`. The Pixiv path must be the root of its dedicated Komga library.
- Remote mode: leave `PIXIV_ARCHIVE_MOUNT_PATH` empty and provide `SMB_HOST` / `SMB_SHARE`, with `PIXIV_SYNOLOGY_TARGET_DIR` relative to that share. Alternatively set `PIXIV_SFTP_HOST`, user, password, known-hosts file, and an absolute `PIXIV_SYNOLOGY_TARGET_DIR`.
- `PIXIV_PROXY` is used for cover and inline illustration downloads in Java. The Python worker uses it for Pixiv API calls and uploaded illustration metadata lookups; it must not set container-wide HTTP proxy variables.
- Set `KOMGA_PUBLIC_URL` to the browser-accessible Komga base URL to show book links in the Pixiv pages; if omitted, the service uses `KOMGA_URL`.
- `deploy/nacos/main-pixiv.yaml` is the optional Nacos Data ID template.

## API

All `/api/pixiv/**` routes require the existing administrator Bearer JWT. Account endpoints: `GET/POST /api/pixiv/accounts`, `PUT/DELETE /api/pixiv/accounts/{id}`, and `POST /api/pixiv/accounts/{id}/verify`. `GET /api/pixiv/novels/gallery` pages imported books and accepts `keyword` (title), `tag` (exact JSON tag), `author` (name substring or exact author ID), and `collectionId` (`-1` for uncategorized). Collection books expose tags, caption, author, Pixiv source URL, and Komga book URL. Account responses never include refresh tokens.

`POST /api/pixiv/collections/{id}/books` adds up to 100 uncategorized novels. `PUT /api/pixiv/collections/{id}/books` changes up to 100 novels to the target category, updates Komga series memberships, and replaces their local category links. The archived EPUB remains at its existing path. A Komga series remains in its old collection if another book in that series still belongs there.

`GET/PUT /api/pixiv/traffic-settings` reads and saves the worker's request limit (1–600 requests per minute) and concurrent request limit (1–8) in Redis. Defaults are 12 per minute and 1 concurrent request. The Python worker refreshes these settings every two seconds; its Redis database and credentials must match `main-pixiv`.

`GET/PUT /api/pixiv/proxy-settings` manages the HTTP proxy shared by Pixiv and EH gallery requests from the administrator's top-level “流量与代理” page. The URL and username are stored in Redis; the password is encrypted with `AI_CONFIG_MASTER_KEY` and never returned by the API. A blank password in PUT keeps the existing one; `clearPassword: true` removes it. Existing `PIXIV_PROXY`, `PIXIV_PROXY_USERNAME`, and `PIXIV_PROXY_PASSWORD` environment variables remain fallback values until the first save. Java OAuth and image requests use the latest settings immediately; the Python worker, EH main service and EH scraper refresh every two seconds. These services must use the same Redis database and `AI_CONFIG_MASTER_KEY`. The main Compose file no longer requires `PIXIV_PROXY` at startup, so it can be entered in the UI after deployment.

`GET/PUT /api/eh/traffic-settings` on the main service manages the EH request rate, refresh period, wait timeout, and proxy cooldown in Redis. Changes apply to new EH requests without a container restart. Before the first save, EH uses its existing `eh-config.rate-limit` defaults and the proxy from `PIXIV_PROXY` or its legacy `PROXY_*` configuration.

## Temporal data protection

The specified Java/Python activity contract sends `refresh_token` and fetched novel bodies as Temporal payloads. Temporal history therefore contains sensitive token and content data even though MySQL token storage is encrypted. Restrict Temporal namespace and persistence access; configure a shared Java/Python payload codec before using a shared or externally managed Temporal cluster. History payload encryption is not supplied by this module alone because it must be configured on both worker runtimes.
