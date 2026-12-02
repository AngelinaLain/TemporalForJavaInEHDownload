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

@Component
public class PixivArchiveManager {
    private final ArchiveTargetConfig target;
    private final String smbHost, smbShare, smbUser, smbPassword, smbDomain;
    private final String sftpHost, sftpUser, sftpPassword, knownHosts;
    private final int sftpPort;
    private final String seriesStrategy;
    private final PixivEpubPackager packager;
    private final PixivCoverClient covers;
    private final PixivKomgaManager komga;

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
        if (!"BY_AUTHOR_OR_SERIES".equals(seriesStrategy)) throw new IllegalArgumentException("Unsupported Pixiv series strategy");
        this.seriesStrategy = seriesStrategy;
        this.packager = packager; this.covers = covers; this.komga = komga;
    }

    public Result archive(List<PixivCrawlActivity.Novel> novels, String seriesTitle, String collectionName) {
        return archive(novels, seriesTitle, collectionName, false);
    }

    public Result archive(List<PixivCrawlActivity.Novel> novels, String seriesTitle, String collectionName, boolean split) {
        if (novels == null || novels.isEmpty()) throw new IllegalArgumentException("No novels to archive");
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
            throw new IllegalStateException("Pixiv archive failed: " + e.getMessage(), e);
        } finally {
            if (temp != null) try { Files.deleteIfExists(temp); } catch (Exception ignored) { }
        }
    }

    public List<Result> archiveSplit(List<PixivCrawlActivity.Novel> novels, String seriesTitle, String collectionName) {
        if (novels == null || novels.isEmpty() || seriesTitle == null || seriesTitle.isBlank())
            throw new IllegalArgumentException("A series title and chapters are required");
        List<PixivKomgaManager.BatchBook> books = new ArrayList<>(novels.size());
        List<Path> temporary = new ArrayList<>(novels.size());
        try {
            for (PixivCrawlActivity.Novel novel : novels) {
                if (novel.seriesId() == null || !novel.seriesId().equals(novels.get(0).seriesId()))
                    throw new IllegalArgumentException("Mixed Pixiv series IDs");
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
            throw new IllegalStateException("Pixiv split archive failed: " + e.getMessage(), e);
        } finally {
            for (Path file : temporary) try { Files.deleteIfExists(file); } catch (Exception ignored) { }
        }
    }

    /** Deletes only this series' old combined EPUB, after every split book was confirmed by Komga. */
    public void removeMergedSeries(long seriesId, String path) {
        if (seriesId <= 0 || path == null || path.isBlank()) throw new IllegalArgumentException("Invalid series cleanup path");
        String prefix = "[pixiv-s" + seriesId + "]";
        Path relative = Path.of(path).normalize();
        if (relative.isAbsolute() || relative.startsWith("..")) throw new IllegalArgumentException("Unsafe series cleanup path");
        String name = relative.getFileName().toString();
        Path directory = relative.getParent();
        if (directory == null) throw new IllegalArgumentException("Missing series directory");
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
            throw new IllegalStateException("Cannot remove old combined Pixiv EPUB: " + e.getMessage(), e);
        }
    }

    private void removeMounted(Path root, Path file, String prefix) throws Exception {
        if (!Files.exists(file)) return;
        if (!file.toRealPath().startsWith(root) || !Files.isRegularFile(file))
            throw new IllegalArgumentException("Unsafe combined EPUB path");
        Files.delete(file);
        Path relative = root.relativize(file);
        komga.scanAndConfirmRemoved(target, relative.getParent().toString().replace('\\', '/'),
                relative.getFileName().toString(), prefix);
    }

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
            throw new IllegalStateException("No configured archive transport");
        JSch jsch = new JSch(); jsch.setKnownHosts(knownHosts);
        com.jcraft.jsch.Session session = jsch.getSession(sftpUser, sftpHost, sftpPort);
        session.setPassword(sftpPassword); session.setConfig("StrictHostKeyChecking", "yes"); session.connect(30_000);
        try {
            ChannelSftp channel = (ChannelSftp) session.openChannel("sftp"); channel.connect(30_000);
            try {
                String root = target.remoteTargetDir();
                if (root == null || !root.startsWith("/")) throw new IllegalArgumentException("SFTP target must be absolute");
                String file = root.replaceAll("/+$", "") + "/" + directory + "/" + filename;
                try { channel.rm(file); }
                catch (com.jcraft.jsch.SftpException missing) { if (missing.id != ChannelSftp.SSH_FX_NO_SUCH_FILE) throw missing; }
            } finally { channel.disconnect(); }
        } finally { session.disconnect(); }
    }

    private void writeMounted(Path source, String directory, String filename) throws Exception {
        Path root = Path.of(target.localMountPath()).toAbsolutePath().normalize();
        Path dir = root.resolve(directory).normalize();
        if (!dir.startsWith(root)) throw new IllegalArgumentException("Archive path escaped mount");
        Files.createDirectories(dir);
        Path staged = Files.createTempFile(dir, ".pixiv-", ".uploading");
        try {
            Files.copy(source, staged, StandardCopyOption.REPLACE_EXISTING);
            Files.move(staged, dir.resolve(filename), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(staged); }
    }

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
                    if (segment.isBlank() || segment.equals(".") || segment.equals("..")) throw new IllegalArgumentException("Invalid SMB path");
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
                        throw new IllegalStateException("SMB size mismatch");
                    file.rename(destination, true);
                }
            }
        }
    }

    private void writeSftp(Path source, String directory, String filename) throws Exception {
        if (sftpHost == null || sftpHost.isBlank() || sftpUser == null || sftpUser.isBlank()
                || knownHosts == null || knownHosts.isBlank()) {
            throw new IllegalStateException("Configure Pixiv mount, SMB, or SFTP with known_hosts");
        }
        String root = target.remoteTargetDir();
        if (root == null || !root.startsWith("/")) throw new IllegalArgumentException("SFTP target must be absolute");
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
                    if (segment.equals(".") || segment.equals("..")) throw new IllegalArgumentException("Invalid SFTP path");
                    try { channel.cd(segment); }
                    catch (com.jcraft.jsch.SftpException missing) { channel.mkdir(segment); channel.cd(segment); }
                }
                String staged = "." + filename + ".uploading";
                try (InputStream in = Files.newInputStream(source)) { channel.put(in, staged); }
                if (channel.lstat(staged).getSize() != Files.size(source)) throw new IllegalStateException("SFTP size mismatch");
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
    public record Result(String path, String bookId, String komgaCollectionId) { }
}
