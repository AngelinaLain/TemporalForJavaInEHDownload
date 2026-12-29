"""Host-side GalleryImport updater. Run from a dedicated main checkout with Python 3.10+."""
import json
import os
import re
import subprocess
import tempfile
import threading
import time
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
BOX = ROOT / ".gallery-update"
REMOTE = "https://github.com/AngelinaLain/TemporalForJavaInEHDownload.git"
UPSTREAM = "refs/remotes/gallery-update/main"
SERVICES = ("pixiv-worker", "scraper-worker", "ai-service", "main-pixiv", "backend", "frontend")
SUPPORTED = {"docker-compose.yml", "docker-compose.mount.yml", "docker-compose.pixiv.mount.yml",
             "docker-compose.comic-v2.yml", "docker-compose.site.yml"}


class UpdateError(Exception):
    pass


def run(*args, timeout=120, stream=False, revision=""):
    # No shell and no credentials, repository names or filesystem paths from the API.
    env = dict(os.environ, GIT_TERMINAL_PROMPT="0", GALLERY_REVISION=revision)
    result = subprocess.run(args, cwd=ROOT, check=True, env=env, timeout=timeout,
                            stdout=None if stream else subprocess.PIPE, encoding="utf-8", errors="replace")
    return (result.stdout or "").strip()


def write(name, data):
    with tempfile.NamedTemporaryFile(dir=BOX, delete=False, mode="w", encoding="utf-8") as tmp:
        json.dump(data, tmp, ensure_ascii=False)
    os.replace(tmp.name, BOX / name)


def report(stage, message, target="", source=""):
    print(stage, message, flush=True)
    write("state.json", dict(source=source, target=target, stage=stage, message=message, updated=int(time.time())))


def compose_command():
    # Reuse exactly the deployed project and mount overrides. Never take Compose paths from a request.
    labels = json.loads(run("docker", "inspect", "eh-backend", "--format", "{{json .Config.Labels}}"))
    paths = [Path(p) for p in labels["com.docker.compose.project.config_files"].split(",")]
    if any(p.resolve().parent != ROOT for p in paths):
        raise UpdateError("运行中的 Compose 项目与更新目录不一致，请从部署目录启动更新进程。")
    files = [p.name for p in paths]
    if files[0] != "docker-compose.yml" or not set(files) <= SUPPORTED:
        raise UpdateError("当前 Compose 文件组合不支持源码更新，请在宿主机核对部署方式。")
    command = ["docker", "compose", "-p", labels["com.docker.compose.project"]]
    for name in files:
        command.extend(("-f", name))
    return command


def check_checkout():
    if not (ROOT / ".env").is_file():
        raise UpdateError("部署目录缺少 .env，已停止更新。")
    if run("git", "branch", "--show-current") != "main":
        raise UpdateError("更新目录必须位于 main 分支。")
    if run("git", "status", "--porcelain", "--untracked-files=normal"):
        raise UpdateError("部署目录存在本地改动，已停止更新。请先在宿主机处理这些改动。")
    return run("git", "rev-parse", "HEAD")


def published_ports(compose):
    ports = []
    for service, internal in (("backend", 8001), ("main-pixiv", 8003), ("scraper-worker", 8081),
                              ("ai-service", 8082), ("frontend", 8002)):
        address = run(*compose, "port", service, str(internal), timeout=10)
        if not address or not address.splitlines()[0].rsplit(":", 1)[-1].isdigit():
            raise UpdateError("无法确定服务映射端口，请检查 Compose 配置。")
        ports.append((int(address.splitlines()[0].rsplit(":", 1)[-1]), service == "frontend"))
    return ports


def ready(compose):
    # Only test local services, never route health probes via a configured HTTP proxy.
    client = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    for _ in range(45):
        try:
            running = run(*compose, "ps", "--status", "running", "--services", timeout=10).splitlines()
            if set(SERVICES) <= set(running):
                for port, frontend in published_ports(compose):
                    path = "/" if frontend else "/actuator/health"
                    with client.open(f"http://127.0.0.1:{port}{path}", timeout=3) as response:
                        if response.status != 200:
                            raise UpdateError("服务尚未就绪")
                return
        except (OSError, subprocess.SubprocessError, UpdateError):
            pass
        time.sleep(4)
    raise UpdateError("服务启动检查超时，请在宿主机查看 docker compose ps 和服务日志。")


def install(sha):
    if not isinstance(sha, str) or not re.fullmatch("[0-9a-f]{40}", sha):
        raise UpdateError("目标提交格式无效。")
    old = check_checkout()
    report("fetch", "正在从 GitHub 拉取并核对选中的提交", sha, old)
    run("git", "fetch", "--no-tags", "--no-recurse-submodules", REMOTE, f"refs/heads/main:{UPSTREAM}", timeout=300)
    if sha not in run("git", "rev-list", "--first-parent", UPSTREAM).splitlines():
        raise UpdateError("该版本不在 GitHub main 的主线上，已停止更新。")
    if sha != old:
        try:
            run("git", "merge-base", "--is-ancestor", old, sha)
        except subprocess.CalledProcessError as error:
            raise UpdateError("目标版本较旧或与本地历史分叉。为保护数据库，不能自动降级。") from error
    compose = compose_command()
    if check_checkout() != old:
        raise UpdateError("拉取期间本地版本已变化，请重新检查。")
    if sha != old:
        run("git", "merge", "--ff-only", "--no-overwrite-ignore", sha)
    if check_checkout() != sha:
        raise UpdateError("工作目录与目标版本不一致，已停止更新。")
    report("build", "正在校验配置并构建六个应用镜像，现有容器继续运行", sha, sha)
    run(*compose, "config", "--quiet", revision=sha)
    run(*compose, "build", *SERVICES, revision=sha, timeout=7200, stream=True)
    if check_checkout() != sha:
        raise UpdateError("构建期间源码已变化，未切换容器。")
    for stage, batch, message in (
        ("workers", SERVICES[:3], "正在更新 Pixiv 和 E 站采集服务及 AI 服务"),
        ("services", SERVICES[3:5], "正在更新 Pixiv 和画廊后端，页面可能短暂断开"),
        ("frontend", SERVICES[5:], "正在更新管理页面"),
    ):
        report(stage, message, sha, sha)
        run(*compose, "up", "-d", "--no-deps", "--no-build", *batch, revision=sha, stream=True, timeout=600)
    report("verify", "正在检查容器及应用健康状态", sha, sha)
    ready(compose)
    report("success", "应用更新完成，健康检查已通过。请刷新页面。", sha, sha)


def process():
    request = BOX / "request.json"
    target = ""
    try:
        with request.open("rb") as file:
            payload = json.loads(file.read(512))
        target = payload["sha"]
        install(target)
    except (UpdateError, OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError) as error:
        print(error, flush=True)
        state = json.loads((BOX / "state.json").read_text(encoding="utf-8"))
        message = str(error) if isinstance(error, UpdateError) else (
            f"更新未完成（{state['stage']}），请在宿主机检查更新进程日志。")
        report("failed", message, target if isinstance(target, str) else "", state["source"])
    finally:
        request.unlink(missing_ok=True)


def heartbeat():
    while True:
        write("heartbeat", int(time.time()))
        time.sleep(5)


def main():
    BOX.mkdir(exist_ok=True)
    # An OS lock outside the web-writable directory is released even after a crash.
    lock = open(ROOT / ".git" / "gallery-update.lock", "a+b")
    if os.name == "nt":
        import msvcrt
        msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
    else:
        import fcntl
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    head = run("git", "rev-parse", "HEAD")
    request = BOX / "request.json"
    if request.exists():
        request.unlink()
        report("failed", "上次更新进程中断，请检查容器状态后重新提交。", source=head)
    else:
        report("idle", "宿主机已连接", source=head)
    threading.Thread(target=heartbeat, daemon=True).start()
    while True:
        if request.exists():
            process()
        time.sleep(2)


if __name__ == "__main__":
    main()
