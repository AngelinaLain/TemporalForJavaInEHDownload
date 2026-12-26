package com.checker.service;

import com.checker.common.temporal.pixiv.PixivCrawlActivity.Illustration;
import com.checker.common.temporal.pixiv.PixivTasks;
import com.checker.manager.archive.PixivCoverClient;
import com.checker.manager.archive.PixivIllustrationEpub;
import com.checker.manager.komga.PixivKomgaManager;
import com.checker.service.workflow.PixivIllustrationLookup;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.*;
import java.nio.file.*;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;

@Service
public class PixivIllustrationService {
    private final JdbcTemplate jdbc;
    private final PixivIllustrationEpub epub;
    private final WorkflowClient client;
    private final PixivCoverClient covers;
    private final PixivKomgaManager komga;
    private final String mount, library;

    public PixivIllustrationService(JdbcTemplate jdbc, PixivIllustrationEpub epub, WorkflowClient client,
            PixivCoverClient covers, PixivKomgaManager komga, @Value("${pixiv.archive.mount-path:}") String mount,
            @Value("${pixiv.archive.komga-library-id:}") String library) {
        this.jdbc = jdbc;
        this.epub = epub;
        this.client = client;
        this.covers = covers;
        this.komga = komga;
        this.mount = mount;
        this.library = library;
    }

    public record Outcome(String status, int images, int missing, int chapters, String message) {}
    private record Chapter(long id, String path, String book) {}
    private record Change(Path file, Path temp, byte[] original, byte[] updated) {}

    private List<Chapter> chapters(String key) {
        return jdbc.query("""
                SELECT novel_id,archive_path,komga_book_id FROM pixiv_novels
                WHERE book_key=? AND status='IMPORTED' ORDER BY series_order IS NULL,series_order,novel_id
                """, (r,n) -> new Chapter(r.getLong(1), r.getString(2), r.getString(3)), key);
    }

    static Path resolve(Path root, String path) throws IOException {
        if (path == null || path.isBlank() || !path.endsWith(".epub") || Path.of(path).isAbsolute())
            throw new IOException("没有可用的归档路径");
        Path file = root.resolve(path).normalize();
        if (!file.startsWith(root) || !file.getFileName().toString().startsWith("[pixiv-")
                || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || !file.toRealPath().equals(file))
            throw new IOException("归档不存在或路径异常");
        return file;
    }

    private List<Illustration> fetch(long novelId) {
        var workflow = client.newWorkflowStub(PixivIllustrationLookup.class, WorkflowOptions.newBuilder()
                .setTaskQueue(PixivTasks.JAVA_QUEUE).setWorkflowExecutionTimeout(Duration.ofMinutes(12)).build());
        return workflow.resolve(novelId);
    }

    private static byte[] digest(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var in = new DigestInputStream(Files.newInputStream(file), digest)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return digest.digest();
    }

    private static void verify(Path file, byte[] expected) throws Exception {
        if (!Arrays.equals(expected, digest(file))) throw new IOException("检测到文件变更");
    }

    public Outcome process(String key, boolean repair) {
        int images = 0, missing = 0, affected = 0;
        List<Path> temps = new ArrayList<>();
        List<Change> changes = new ArrayList<>();
        String failure = "无法读取归档，请检查挂载和文件路径";
        boolean published = false;
        try {
            if (mount.isBlank()) return new Outcome("ERROR",0,0,0,"需要为 Pixiv 服务配置书库挂载目录");
            Path root = Path.of(mount).toRealPath();
            List<Chapter> chapters = chapters(key);
            if (chapters.isEmpty()) return new Outcome("ERROR",0,0,0,"书籍已移除或正在导入");
            List<Long> ids = chapters.stream().map(Chapter::id).toList();
            String book = chapters.get(0).book();
            Set<Path> paths = new LinkedHashSet<>();
            for (var c : chapters) {
                if (c.path() == null) throw new IOException();
                paths.add(Path.of(c.path()));
            }
            for (String path : jdbc.queryForList("""
                    SELECT DISTINCT ci.archive_path FROM pixiv_collection_items ci
                    JOIN pixiv_novels n ON n.novel_id=ci.novel_id AND n.komga_book_id=ci.komga_book_id
                    WHERE n.book_key=? AND ci.archive_path IS NOT NULL
                    """, String.class, key)) paths.add(Path.of(path));
            if (paths.isEmpty()) throw new IOException();
            Map<Path, byte[]> damaged = new LinkedHashMap<>();
            for (Path relative : paths) {
                Path file = resolve(root, relative.toString().replace('\\','/'));
                failure = "无法检查 EPUB，请核对章节顺序、资源清单和文件结构";
                byte[] original = repair ? digest(file) : null;
                var report = epub.inspect(file, ids);
                images = Math.max(images, report.images());
                missing = Math.max(missing, report.missing());
                affected = Math.max(affected, report.chapters());
                if (report.missing() > 0) damaged.put(file, original);
            }
            if (missing == 0) return new Outcome("OK",images,0,0,images == 0 ? "正文未引用插图" : "插图完整");
            if (!repair) return new Outcome("MISSING",images,missing,affected,"发现占位符、损坏图片或无效引用");

            failure = "无法确认 Komga 书籍和归档路径，请检查书库";
            var snapshot = book == null || book.isBlank() ? null : komga.illustrationBook(book, library);
            Path reading = snapshot == null ? null : resolve(root, snapshot.path());
            if (reading != null && !paths.contains(root.relativize(reading))) throw new IOException();
            Map<Long,List<Illustration>> sources = new HashMap<>();
            for (var entry : damaged.entrySet()) {
                Path file = entry.getKey();
                failure = "补图失败，请检查原作插图、代理、章节匹配或图片格式";
                Path temp = Files.createTempFile(file.getParent(), ".pixiv-repair-", ".part");
                temps.add(temp);
                epub.repair(file, ids, temp, id -> sources.computeIfAbsent(id, this::fetch), covers::downloadEmbedded);
                failure = "文件发生变化或备份校验失败";
                verify(file, entry.getValue());
                Path backup = file.resolveSibling(".pixiv-" + HexFormat.of().formatHex(entry.getValue()) + ".bak");
                if (Files.notExists(backup)) {
                    Path staging = Files.createTempFile(file.getParent(), ".pixiv-backup-", ".part");
                    temps.add(staging);
                    Files.copy(file, staging, StandardCopyOption.REPLACE_EXISTING);
                    verify(staging, entry.getValue());
                    Files.move(staging, backup, StandardCopyOption.ATOMIC_MOVE);
                }
                if (!Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS)) throw new IOException();
                verify(backup, entry.getValue());
                changes.add(new Change(file,temp,entry.getValue(),digest(temp)));
            }
            failure = "归档发生变化或替换失败，请重新检查";
            if (!chapters.equals(chapters(key))) throw new IOException();
            for (Change change : changes) {
                verify(change.file(),change.original());
                Files.move(change.temp(), change.file(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                published = true;
                verify(change.file(),change.updated());
            }
            for (Change change : changes) {
                if (change.file().equals(reading)) {
                    failure = "文件已补图，Komga 索引或阅读位置尚未确认，请复核";
                    komga.confirmIllustrations(snapshot, Files.size(reading), change.updated());
                }
            }
            return new Outcome("FIXED",images,missing,affected,"原文件已备份，补图校验通过");
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            if (ex instanceof io.temporal.client.WorkflowException) failure = "无法获取插图地址，请检查 Pixiv 账号或稍后重试";
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("Pixiv 插图维护 {} {} {}",key,failure,ex.getClass().getSimpleName());
            return new Outcome(published ? "WARNING" : "ERROR",images,missing,affected,failure);
        } finally {
            for (Path path : temps) try { Files.deleteIfExists(path); } catch (IOException ignored) { }
        }
    }
}
