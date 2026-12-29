package com.checker.web.update;

import com.checker.shared.Result;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;

/** The host owns Git and Compose. The web process can only request one pinned revision. */
@RestController
@RequestMapping("/api/system/update")
@PreAuthorize("hasRole('ADMIN')")
public class SystemUpdateController {
    private final Path directory;
    private final String revision;
    private final ObjectMapper json;

    public SystemUpdateController(@Value("${GALLERY_UPDATE_DIR:}") String directory,
                                  @Value("${GALLERY_REVISION:}") String revision, ObjectMapper json) {
        this.directory = directory.isBlank() ? null : Path.of(directory);
        this.revision = revision;
        this.json = json;
    }

    public record Agent(String source, String target, String stage, String message, long updated) {}
    public record Status(String revision, boolean online, boolean pending, Agent agent) {}
    public record Request(String sha) {}

    private Status read() throws IOException {
        if (directory == null) return new Status(revision, false, false, null);
        Path state = directory.resolve("state.json");
        Agent agent = Files.exists(state) ? json.readValue(state.toFile(), Agent.class) : null;
        Path heartbeat = directory.resolve("heartbeat");
        boolean online = agent != null && Files.exists(heartbeat)
                && Files.getLastModifiedTime(heartbeat).toInstant().isAfter(Instant.now().minusSeconds(30));
        return new Status(revision, online, Files.exists(directory.resolve("request.json")), agent);
    }

    @GetMapping
    public Result<Status> status() throws IOException {
        return Result.success(read());
    }

    @PostMapping
    public synchronized Result<Status> install(@RequestBody Request request) throws IOException {
        if (request.sha() == null || !request.sha().matches("[0-9a-f]{40}"))
            return Result.error(400, "请选择有效的 GitHub 版本");
        Status status = read();
        if (!status.online()) return Result.error(503, "宿主机更新进程未连接");
        if (status.pending()) return Result.error(409, "已有更新任务正在执行");
        Path tmp = Files.createTempFile(directory, "request-", ".tmp");
        try {
            json.writeValue(tmp.toFile(), request);
            // The updater may run under a different UID than the container.
            if (!tmp.toFile().setReadable(true, false)) return Result.error("无法设置更新请求读取权限");
            Files.move(tmp, directory.resolve("request.json"), StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
        }
        return Result.success(read());
    }
}
