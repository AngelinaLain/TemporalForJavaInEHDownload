package com.checker.archive;

/** Explicit storage and Komga destination; callers cannot accidentally scan the EH library. */
public record ArchiveTargetConfig(String localMountPath, String remoteTargetDir,
                                  String komgaLibraryId, String filePrefixPattern) {
    public ArchiveTargetConfig {
        if (komgaLibraryId == null || komgaLibraryId.isBlank()) {
            throw new IllegalArgumentException("Komga library ID is required");
        }
        if (filePrefixPattern == null || filePrefixPattern.isBlank()) {
            throw new IllegalArgumentException("File prefix pattern is required");
        }
    }

    /** Guard exact book matching against crossing business-domain filename prefixes. */
    public boolean accepts(String filename, String exactPrefix) {
        return filename != null && exactPrefix != null
                && exactPrefix.startsWith(filePrefixPattern)
                && filename.startsWith(exactPrefix);
    }
}
