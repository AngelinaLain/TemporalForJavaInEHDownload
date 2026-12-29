$ErrorActionPreference = 'Stop'
$previousRevision = $env:GALLERY_REVISION
Push-Location (Join-Path $PSScriptRoot '..')
try {
    if (-not (Test-Path -LiteralPath '.env')) {
        Copy-Item -LiteralPath '.env.example' -Destination '.env'
        throw '已创建 .env，请填写数据库、Temporal、EH、Pixiv、群晖与 Komga 配置后重新运行。'
    }
    New-Item -Path .gallery-update -ItemType Directory -Force | Out-Null
    if ((Test-Path -LiteralPath '.git') -and (Get-Command git -ErrorAction SilentlyContinue)) {
        $env:GALLERY_REVISION = git rev-parse HEAD 2>$null
    }
    docker compose config --quiet
    if ($LASTEXITCODE -ne 0) { throw 'Docker Compose 配置校验失败' }
    docker compose pull rsshub redis
    if ($LASTEXITCODE -ne 0) { throw 'RSSHub / Redis 镜像拉取失败' }
    docker compose --progress plain build backend scraper-worker ai-service main-pixiv pixiv-worker frontend
    if ($LASTEXITCODE -ne 0) { throw '应用镜像构建失败' }
    docker compose up -d redis rsshub backend scraper-worker ai-service main-pixiv pixiv-worker frontend
    if ($LASTEXITCODE -ne 0) { throw '服务启动失败' }
    docker compose ps
} finally {
    $env:GALLERY_REVISION = $previousRevision
    Pop-Location
}
