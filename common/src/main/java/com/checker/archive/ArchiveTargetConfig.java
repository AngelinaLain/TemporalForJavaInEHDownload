package com.checker.archive;

/**
 * 显式声明归档文件的存储位置与 Komga 目标库，确保调用方不会误扫描 EH 库。
 *
 * @param localMountPath    归档文件在群晖上的本地挂载路径
 * @param remoteTargetDir   归档文件在远端目标目录中的存放路径
 * @param komgaLibraryId    Komga 目标库 ID，不能为空
 * @param filePrefixPattern 文件名前缀规则（例如 {@code EH-}），不能为空
 */
public record ArchiveTargetConfig(String localMountPath, String remoteTargetDir,
                                  String komgaLibraryId, String filePrefixPattern) {
    /**
     * 校验必填的 Komga 库 ID 与文件名前缀规则。
     *
     * @throws IllegalArgumentException Komga 库 ID 或文件名前缀规则为空时抛出
     */
    public ArchiveTargetConfig {
        if (komgaLibraryId == null || komgaLibraryId.isBlank()) {
            throw new IllegalArgumentException("Komga 库 ID 不能为空");
        }
        if (filePrefixPattern == null || filePrefixPattern.isBlank()) {
            throw new IllegalArgumentException("文件前缀规则不能为空");
        }
    }

    /**
     * 判断文件名是否匹配指定的完整前缀，用于精确匹配同一本书籍，避免跨业务域误判。
     *
     * @param filename    待匹配的文件名
     * @param exactPrefix 期望的完整前缀
     * @return 文件名与前缀都匹配时返回 {@code true}
     */
    public boolean accepts(String filename, String exactPrefix) {
        return filename != null && exactPrefix != null
                && exactPrefix.startsWith(filePrefixPattern)
                && filename.startsWith(exactPrefix);
    }
}
