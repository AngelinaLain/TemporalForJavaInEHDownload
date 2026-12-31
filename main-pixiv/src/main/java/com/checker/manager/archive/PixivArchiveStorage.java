package com.checker.manager.archive;

import com.checker.archive.ArchiveTargetConfig;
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

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.EnumSet;

/** 对单篇与分卷使用相同的挂载盘、SMB 或 SFTP 写入策略。 */
final class PixivArchiveStorage {
    /** 归档目标配置，含挂载路径、远端目录与 Komga 库 ID。 */
    private final ArchiveTargetConfig target;
    /** SMB 连接参数：主机、共享名、用户名、密码与域。 */
    private final String smbHost, smbShare, smbUser, smbPassword, smbDomain;
    /** SFTP 连接参数：主机、用户名、密码与 known_hosts 路径。 */
    private final String sftpHost, sftpUser, sftpPassword, knownHosts;
    /** SFTP 端口。 */
    private final int sftpPort;

    PixivArchiveStorage(ArchiveTargetConfig target, String smbHost, String smbShare, String smbUser,
                        String smbPassword, String smbDomain, String sftpHost, int sftpPort,
                        String sftpUser, String sftpPassword, String knownHosts) {
        this.target = target;
        this.smbHost = smbHost; this.smbShare = smbShare; this.smbUser = smbUser;
        this.smbPassword = smbPassword; this.smbDomain = smbDomain;
        this.sftpHost = sftpHost; this.sftpPort = sftpPort; this.sftpUser = sftpUser;
        this.sftpPassword = sftpPassword; this.knownHosts = knownHosts;
    }

    void write(Path source, String directory, String filename) throws Exception {
        if (target.localMountPath() != null && !target.localMountPath().isBlank()) {
            writeMounted(source, directory, filename);
        } else if (smbHost != null && !smbHost.isBlank() && smbShare != null && !smbShare.isBlank()) {
            writeSmb(source, directory, filename);
        } else {
            writeSftp(source, directory, filename);
        }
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
    void removeRemote(String directory, String filename) throws Exception {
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
}
