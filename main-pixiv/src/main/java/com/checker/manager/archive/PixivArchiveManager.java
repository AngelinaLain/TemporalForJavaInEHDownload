package com.checker.manager.archive;

import com.checker.archive.ArchiveTargetConfig;
import com.checker.manager.komga.PixivKomgaManager;
import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.hierynomus.msdtyp.AccessMask;
import com.hierynomus.msfscc.FileAttributes;
import com.hierynomus.mssmb2.SMB2CreateDisposition;
import com.hierynomus.mssmb2.SMB2CreateOptions;
import com.hierynomus.mssmb2.SMB2ShareAccess;
import com.hierynomus.smbj.SMBClient;
import com.hierynomus.smbj.auth.AuthenticationContext;
import com.hierynomus.smbj.connection.Connection;
import com.hierynomus.smbj.session.Session;
import com.hierynomus.smbj.share.DiskShare;
import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.JSch;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.EnumSet;
import java.util.List;
import java.util.ArrayList;
import java.util.stream.Stream;

/**
 * Pixiv 归档管理器，把抓取到的小说打包成 EPUB 并写入挂载盘、SMB 或 SFTP。
 *
 * <p>写入完成后统一交由 {@link PixivKomgaManager} 扫描确认；只有全部分卷都被 Komga 确认，
 * 才会清理旧的合并版 EPUB。</p>
 */
@Component
public class PixivArchiveManager {
    /** 归档目标配置，含挂载路径、远端目录与 Komga 库 ID。 */
    private final ArchiveTargetConfig target;
    /** SMB 连接参数：主机、共享名、用户名、密码与域。 */
    private final String smbHost, smbShare, smbUser, smbPassword, smbDomain;
    /** SFTP 连接参数：主机、用户名、密码与 known_hosts 路径。 */
    private final String sftpHost, sftpUser, sftpPassword, knownHosts;
    /** SFTP 端口。 */
    private final int sftpPort;
    /** 系列归档策略。 */
    private final String seriesStrategy;
    /** EPUB 打包器。 */
    private final PixivEpubPackager packager;
    /** 封面与内嵌图片下载器。 */
    private final PixivCoverClient covers;
    /** Komga 扫描确认客户端。 */
    private final PixivKomgaManager komga;

    /**
     * 构造归档管理器，入参均为 Spring 注入的归档配置。
     *
     * @param mount          本地挂载根目录，为空时回退 SMB 或 SFTP
     * @param remote         远端目标目录，SMB 下为共享内相对路径、SFTP 下为绝对路径
     * @param library        Komga 库 ID
     * @param smbHost        SMB 主机
     * @param smbShare       SMB 共享名
     * @param smbUser        SMB 用户名
     * @param smbPassword    SMB 密码
     * @param smbDomain      SMB 域
     * @param sftpHost       SFTP 主机
     * @param sftpPort       SFTP 端口
     * @param sftpUser       SFTP 用户名
     * @param sftpPassword   SFTP 密码
     * @param knownHosts     known_hosts 文件路径
     * @param seriesStrategy 系列归档策略，目前仅支持 BY_AUTHOR_OR_SERIES
     * @param packager       EPUB 打包器
     * @param covers         封面与内嵌图片下载器
     * @param komga          Komga 扫描确认客户端
     * @throws IllegalArgumentException 系列策略不受支持时抛出
     */
    public PixivArchiveManager(@Value("${pixiv.archive.mount-path:}") String mount,
                               @Value("${pixiv.archive.remote-target-dir:}") String remote,
                               @Value("${pixiv.archive.komga-library-id:}") String library,
                               @Value("${pixiv.smb.host:}") String smbHost,
                               @Value("${pixiv.smb.share:}") String smbShare,
                               @Value("${pixiv.smb.username:}") String smbUser,
                               @Value("${pixiv.smb.password:}") String smbPassword,
                               @Value("${pixiv.smb.domain:}") String smbDomain,
                               @Value("${pixiv.sftp.host:}") String sftpHost,
                               @Value("${pixiv.sftp.port:22}") int sftpPort,
                               @Value("${pixiv.sftp.username:}") String sftpUser,
                               @Value("${pixiv.sftp.password:}") String sftpPassword,
                               @Value("${pixiv.sftp.known-hosts:}") String knownHosts,
                               @Value("${pixiv.archive.series-strategy:BY_AUTHOR_OR_SERIES}") String seriesStrategy,
                               PixivEpubPackager packager, PixivCoverClient covers, PixivKomgaManager komga) {
        this.target = new ArchiveTargetConfig(mount, remote, library, "[pixiv-");
        this.smbHost = smbHost; this.smbShare = smbShare; this.smbUser = smbUser;
        this.smbPassword = smbPassword; this.smbDomain = smbDomain;
        this.sftpHost = sftpHost; this.sftpPort = sftpPort; this.sftpUser = sftpUser;
        this.sftpPassword = sftpPassword; this.knownHosts = knownHosts;
        if (!"BY_AUTHOR_OR_SERIES".equals(seriesStrategy)) throw new IllegalArgumentException("不支持的 Pixiv 系列归档策略");
        this.seriesStrategy = seriesStrategy;
        this.packager = packager; this.covers = covers; this.komga = komga;
    }

    /**
     * 以合并模式归档，系列多章合并为单本 EPUB。
     *
     * @param novels         章节列表
     * @param seriesTitle    系列标题，可为 {@code null}
     * @param collectionName 合集名，可为 {@code null}
     * @return 归档结果
     */
    public Result archive(List<PixivCrawlActivity.Novel> novels, String seriesTitle, String collectionName) {
        return archive(novels, seriesTitle, collectionName, false);
    }

    /**
     * 归档并写入配置的存储通道，再由 Komga 扫描确认。
     *
     * @param novels         章节列表
     * @param seriesTitle    系列标题，可为 {@code null}
     * @param collectionName 合集名，可为 {@code null}
     * @param split          是否按卷拆分，{@code true} 时每章一本
     * @return 归档结果，含相对路径、Komga 书目 ID 与合集 ID
     * @throws IllegalArgumentException 章节列表为空时抛出
     * @throws IllegalStateException    打包、写入或 Komga 确认失败时抛出
     */
    public Result archive(List<PixivCrawlActivity.Novel> novels, String seriesTitle, String collectionName, boolean split) {
        if (novels == null || novels.isEmpty()) throw new IllegalArgumentException("没有可归档的小说");
        PixivCrawlActivity.Novel first = novels.get(0);
        boolean series = first.seriesId() != null && seriesTitle != null;
        String title = series && !split ? seriesTitle : first.title();
        if (title == null || title.isBlank()) title = first.title();
        String prefix = series && !split ? "[pixiv-s" + first.seriesId() + "]" : "[pixiv-" + first.novelId() + "]";
        String filename = prefix + " " + safe(title) + ".epub";
        String author = safe(first.authorName() == null ? "Unknown author" : first.authorName());
        String relativeDir = series ? author + "/" + safe(seriesTitle == null ? title : seriesTitle) : author;
        if (collectionName != null) relativeDir = "Collections/" + safe(collectionName) + "/" + relativeDir;
        Path temp = null;
        try {
            PixivCoverClient.Cover cover = covers.download(first.coverUrl());
            temp = packager.packageBook(novels, title, cover.bytes(), cover.type(), covers::downloadEmbedded);
            if (target.localMountPath() != null && !target.localMountPath().isBlank()) {
                writeMounted(temp, relativeDir, filename);
            } else if (smbHost != null && !smbHost.isBlank() && smbShare != null && !smbShare.isBlank()) {
                writeSmb(temp, relativeDir, filename);
            } else {
                writeSftp(temp, relativeDir, filename);
            }
            PixivKomgaManager.ScanResult book = komga.scanAndConfirm(target, relativeDir, filename,
                    prefix, title, PixivBookMetadata.aggregate(novels), collectionName);
            return new Result(relativeDir + "/" + filename, book.bookId(), book.collectionId());
        } catch (Exception e) {
            throw new IllegalStateException("Pixiv 归档失败：" + e.getMessage(), e);
        } finally {
            if (temp != null) try { Files.deleteIfExists(temp); } catch (Exception ignored) { }
        }
    }

    /**
     * 以分卷模式归档，每章单独成书并统一在系列目录下。
     *
     * @param novels         章节列表，必须同属一个系列
     * @param seriesTitle    系列标题，不可为空
     * @param collectionName 合集名，可为 {@code null}
     * @return 每章一条归档结果，顺序与入参一致
     * @throws IllegalArgumentException 章节为空、系列标题缺失或章节系列 ID 不一致时抛出
     * @throws IllegalStateException    打包、写入或 Komga 批量确认失败时抛出
     */
    public List<Result> archiveSplit(List<PixivCrawlActivity.Novel> novels, String seriesTitle, String collectionName) {
        if (novels == null || novels.isEmpty() || seriesTitle == null || seriesTitle.isBlank())
            throw new IllegalArgumentException("需要系列标题与章节");
        List<PixivKomgaManager.BatchBook> books = new ArrayList<>(novels.size());
        List<Path> temporary = new ArrayList<>(novels.size());
        try {
            for (PixivCrawlActivity.Novel novel : novels) {
                if (novel.seriesId() == null || !novel.seriesId().equals(novels.get(0).seriesId()))
                    throw new IllegalArgumentException("章节所属的 Pixiv 系列 ID 不一致");
                String prefix = "[pixiv-" + novel.novelId() + "]";
                String title = novel.title();
                String filename = prefix + " " + safe(title) + ".epub";
                String author = safe(novel.authorName() == null ? "Unknown author" : novel.authorName());
                String directory = author + "/" + safe(seriesTitle);
                if (collectionName != null) directory = "Collections/" + safe(collectionName) + "/" + directory;
                PixivCoverClient.Cover cover = covers.download(novel.coverUrl());
                Path epub = packager.packageBook(List.of(novel), title, cover.bytes(), cover.type(), covers::downloadEmbedded);
                temporary.add(epub);
                if (target.localMountPath() != null && !target.localMountPath().isBlank())
                    writeMounted(epub, directory, filename);
                else if (smbHost != null && !smbHost.isBlank() && smbShare != null && !smbShare.isBlank())
                    writeSmb(epub, directory, filename);
                else writeSftp(epub, directory, filename);
                books.add(new PixivKomgaManager.BatchBook(directory, filename, prefix, title, novel));
            }
            List<PixivKomgaManager.ScanResult> indexed = komga.scanAndConfirmBatch(target, books, collectionName);
            List<Result> results = new ArrayList<>(books.size());
            for (int index = 0; index < books.size(); index++) {
                PixivKomgaManager.BatchBook book = books.get(index);
                PixivKomgaManager.ScanResult scan = indexed.get(index);
                results.add(new Result(book.relativeDir() + "/" + book.filename(), scan.bookId(), scan.collectionId()));
            }
            return results;
        } catch (Exception e) {
            throw new IllegalStateException("Pixiv 分卷归档失败：" + e.getMessage(), e);
        } finally {
            for (Path file : temporary) try { Files.deleteIfExists(file); } catch (Exception ignored) { }
        }
    }

    /**
     * 删除该系列旧的合并版 EPUB，且仅在分卷全部被 Komga 确认后调用。
     *
     * @param seriesId 系列 ID
     * @param path     旧合并版 EPUB 的相对路径
     * @throws IllegalArgumentException 系列 ID 或路径非法、路径越界、缺少目录时抛出
     * @throws IllegalStateException    删除或 Komga 确认失败时抛出
     */
    public void removeMergedSeries(long seriesId, String path) {
        if (seriesId <= 0 || path == null || path.isBlank()) throw new IllegalArgumentException("系列清理路径非法");
        String prefix = "[pixiv-s" + seriesId + "]";
        Path relative = Path.of(path).normalize();
        if (relative.isAbsolute() || relative.startsWith("..")) throw new IllegalArgumentException("系列清理路径越界");
        String name = relative.getFileName().toString();
        Path directory = relative.getParent();
        if (directory == null) throw new IllegalArgumentException("缺少系列目录");
        try {
            if (target.localMountPath() != null && !target.localMountPath().isBlank()) {
                Path root = Path.of(target.localMountPath()).toRealPath();
                Path dir = root.resolve(directory).normalize();
                if (!dir.startsWith(root) || !Files.isDirectory(dir)) return;
                if (name.startsWith(prefix) && name.endsWith(".epub")) {
                    removeMounted(root, dir.resolve(name), prefix);
                } else {
                    try (Stream<Path> files = Files.list(dir)) {
                        for (Path file : files.filter(p -> p.getFileName().toString().startsWith(prefix)
                                && p.getFileName().toString().endsWith(".epub")).toList())
                            removeMounted(root, file, prefix);
                    }
                }
            } else if (name.startsWith(prefix) && name.endsWith(".epub")) {
                // Remote targets use the recorded exact path; directory enumeration is deliberately avoided.
                removeRemote(directory.toString().replace('\\', '/'), name);
                komga.scanAndConfirmRemoved(target, directory.toString().replace('\\', '/'), name, prefix);
            }
        } catch (Exception e) {
            throw new IllegalStateException("无法删除旧的合并版 Pixiv EPUB：" + e.getMessage(), e);
        }
    }

    /**
     * 删除挂载盘内的旧合并版 EPUB，并让 Komga 确认其已消失。
     *
     * @param root   挂载根目录的真实路径
     * @param file   待删除文件
     * @param prefix 文件名前缀（系列标识）
     * @throws IllegalArgumentException 文件越出挂载根目录或不是普通文件时抛出
     * @throws Exception                删除或 Komga 确认失败时抛出
     */
    private void removeMounted(Path root, Path file, String prefix) throws Exception {
        if (!Files.exists(file)) return;
        if (!file.toRealPath().startsWith(root) || !Files.isRegularFile(file))
            throw new IllegalArgumentException("合并版 EPUB 路径越界");
        Files.delete(file);
        Path relative = root.relativize(file);
        komga.scanAndConfirmRemoved(target, relative.getParent().toString().replace('\\', '/'),
                relative.getFileName().toString(), prefix);
    }

    /**
     * 通过 SMB 或 SFTP 删除远端文件，目标通道按配置自动选择。
     *
     * @param directory 相对目录，使用 {@code /} 分隔
     * @param filename  文件名
     * @throws IllegalArgumentException SFTP 目标不是绝对路径时抛出
     * @throws IllegalStateException    既未配置 SMB 也未配置 SFTP 时抛出
     * @throws Exception                连接、鉴权或删除失败时抛出
     */
    private void removeRemote(String directory, String filename) throws Exception {
        if (smbHost != null && !smbHost.isBlank() && smbShare != null && !smbShare.isBlank()) {
            String root = target.remoteTargetDir() == null ? "" : target.remoteTargetDir().replace('/', '\\').replaceAll("^\\\\+|\\\\+$", "");
            String file = (root.isBlank() ? "" : root + "\\") + directory.replace('/', '\\') + "\\" + filename;
            try (SMBClient client = new SMBClient(); Connection connection = client.connect(smbHost)) {
                Session session = connection.authenticate(new AuthenticationContext(smbUser, smbPassword.toCharArray(), smbDomain));
                try (DiskShare share = (DiskShare) session.connectShare(smbShare)) {
                    if (share.fileExists(file)) share.rm(file);
                }
            }
            return;
        }
        if (sftpHost == null || sftpHost.isBlank() || knownHosts == null || knownHosts.isBlank())
            throw new IllegalStateException("未配置任何归档传输通道");
        JSch jsch = new JSch();
        jsch.setKnownHosts(knownHosts);
        com.jcraft.jsch.Session session = jsch.getSession(sftpUser, sftpHost, sftpPort);
        session.setPassword(sftpPassword); session.setConfig("StrictHostKeyChecking", "yes"); session.connect(30_000);
        try {
            ChannelSftp channel = (ChannelSftp) session.openChannel("sftp"); channel.connect(30_000);
            try {
                String root = target.remoteTargetDir();
                if (root == null || !root.startsWith("/")) throw new IllegalArgumentException("SFTP 目标必须是绝对路径");
                String file = root.replaceAll("/+$", "") + "/" + directory + "/" + filename;
                try { channel.rm(file); }
                catch (com.jcraft.jsch.SftpException missing) { if (missing.id != ChannelSftp.SSH_FX_NO_SUCH_FILE) throw missing; }
            } finally { channel.disconnect(); }
        } finally { session.disconnect(); }
    }

    /**
     * 把 EPUB 写入本地挂载盘，先写临时文件再原子移动，避免半成品被 Komga 扫到。
     *
     * @param source   本地 EPUB 临时文件
     * @param directory 目标相对目录
     * @param filename  目标文件名
     * @throws IllegalArgumentException 目标路径越出挂载根目录时抛出
     * @throws Exception                创建目录、复制或移动失败时抛出
     */
    private void writeMounted(Path source, String directory, String filename) throws Exception {
        Path root = Path.of(target.localMountPath()).toAbsolutePath().normalize();
        Path dir = root.resolve(directory).normalize();
        if (!dir.startsWith(root)) throw new IllegalArgumentException("归档路径越出挂载根目录");
        Files.createDirectories(dir);
        Path staged = Files.createTempFile(dir, ".pixiv-", ".uploading");
        try {
            Files.copy(source, staged, StandardCopyOption.REPLACE_EXISTING);
            Files.move(staged, dir.resolve(filename), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(staged); }
    }

    /**
     * 把 EPUB 写入 SMB 共享，逐级建目录后先写临时文件并校验大小，再重命名发布。
     *
     * @param source    本地 EPUB 临时文件
     * @param directory 相对目录，{@code /} 分隔
     * @param filename  目标文件名
     * @throws IllegalArgumentException 目录段非法时抛出
     * @throws IllegalStateException    写入后大小与源文件不一致时抛出
     * @throws Exception                连接、鉴权或读写失败时抛出
     */
    private void writeSmb(Path source, String directory, String filename) throws Exception {
        String path = target.remoteTargetDir() == null ? "" : target.remoteTargetDir().replace('/', '\\');
        path = path.replaceAll("^\\\\+|\\\\+$", "");
        String folder = (path.isEmpty() ? "" : path + "\\") + directory.replace('/', '\\');
        try (SMBClient client = new SMBClient(); Connection connection = client.connect(smbHost)) {
            AuthenticationContext auth = new AuthenticationContext(smbUser, smbPassword.toCharArray(), smbDomain);
            Session session = connection.authenticate(auth);
            try (DiskShare share = (DiskShare) session.connectShare(smbShare)) {
                StringBuilder current = new StringBuilder();
                for (String segment : folder.split("\\\\")) {
                    if (segment.isBlank() || segment.equals(".") || segment.equals("..")) throw new IllegalArgumentException("SMB 路径非法");
                    if (current.length() > 0) current.append('\\');
                    current.append(segment);
                    if (!share.folderExists(current.toString())) share.mkdir(current.toString());
                }
                String destination = folder + "\\" + filename;
                String staged = folder + "\\." + filename + ".uploading";
                try (com.hierynomus.smbj.share.File file = share.openFile(staged,
                        EnumSet.of(AccessMask.FILE_WRITE_DATA, AccessMask.FILE_APPEND_DATA, AccessMask.FILE_READ_ATTRIBUTES, AccessMask.DELETE),
                        EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL), SMB2ShareAccess.ALL,
                        SMB2CreateDisposition.FILE_OVERWRITE_IF, EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE))) {
                    try (InputStream in = Files.newInputStream(source); OutputStream out = file.getOutputStream()) {
                        in.transferTo(out);
                    }
                    file.flush();
                    if (file.getFileInformation().getStandardInformation().getEndOfFile() != Files.size(source))
                        throw new IllegalStateException("SMB 写入大小不一致");
                    file.rename(destination, true);
                }
            }
        }
    }

    /**
     * 把 EPUB 写入 SFTP，逐级建目录后上传临时文件、校验大小并重命名发布。
     *
     * @param source    本地 EPUB 临时文件
     * @param directory 相对目录，{@code /} 分隔
     * @param filename  目标文件名
     * @throws IllegalStateException    缺 SFTP 主机或 known_hosts 时抛出
     * @throws IllegalArgumentException 目标不是绝对路径或目录段非法时抛出
     * @throws Exception                连接、鉴权或传输失败时抛出
     */
    private void writeSftp(Path source, String directory, String filename) throws Exception {
        if (sftpHost == null || sftpHost.isBlank() || sftpUser == null || sftpUser.isBlank()
                || knownHosts == null || knownHosts.isBlank()) {
            throw new IllegalStateException("请配置 Pixiv 挂载、SMB 或带 known_hosts 的 SFTP");
        }
        String root = target.remoteTargetDir();
        if (root == null || !root.startsWith("/")) throw new IllegalArgumentException("SFTP 目标必须是绝对路径");
        String path = root.replaceAll("/+$", "") + "/" + directory;
        JSch jsch = new JSch();
        jsch.setKnownHosts(knownHosts);
        com.jcraft.jsch.Session session = jsch.getSession(sftpUser, sftpHost, sftpPort);
        session.setPassword(sftpPassword);
        session.setConfig("StrictHostKeyChecking", "yes");
        session.connect(30_000);
        try {
            ChannelSftp channel = (ChannelSftp) session.openChannel("sftp");
            channel.connect(30_000);
            try {
                channel.cd("/");
                for (String segment : path.split("/")) {
                    if (segment.isEmpty()) continue;
                    if (segment.equals(".") || segment.equals("..")) throw new IllegalArgumentException("SFTP 路径非法");
                    try { channel.cd(segment); }
                    catch (com.jcraft.jsch.SftpException missing) { channel.mkdir(segment); channel.cd(segment); }
                }
                String staged = "." + filename + ".uploading";
                try (InputStream in = Files.newInputStream(source)) { channel.put(in, staged); }
                if (channel.lstat(staged).getSize() != Files.size(source)) throw new IllegalStateException("SFTP 写入大小不一致");
                try { channel.rename(staged, filename); }
                catch (com.jcraft.jsch.SftpException cannotOverwrite) {
                    String backup = "." + filename + ".previous";
                    try { channel.rm(backup); } catch (com.jcraft.jsch.SftpException ignored) { }
                    channel.rename(filename, backup);
                    try { channel.rename(staged, filename); }
                    catch (Exception publishFailure) { channel.rename(backup, filename); throw publishFailure; }
                    channel.rm(backup);
                }
            } finally { channel.disconnect(); }
        } finally { session.disconnect(); }
    }

    private static String safe(String input) {
        String cleaned = input.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").replaceAll("\\s+", " ").trim();
        if (cleaned.isBlank() || cleaned.equals(".") || cleaned.equals("..")) cleaned = "Untitled";
        return cleaned.length() > 120 ? cleaned.substring(0, 120).trim() : cleaned;
    }
    /**
     * 单次归档（合并版或单卷）的结果。
     *
     * @param path              EPUB 相对路径，{@code /} 分隔
     * @param bookId            Komga 书目 ID
     * @param komgaCollectionId Komga 合集 ID，未归入合集时为 {@code null}
     */
    public record Result(String path, String bookId, String komgaCollectionId) { }
}
