package com.checker.service.archive;

/** 统一后台任务的错误摘要及数据库字段长度限制。 */
final class ArchiveSyncErrors {
    private ArchiveSyncErrors() {}

    static String rootMessage(Throwable failure) {
        Throwable current = failure;
        while (current.getCause() != null && current.getCause() != current) current = current.getCause();
        String message = current.getMessage();
        return current.getClass().getSimpleName() + (message == null || message.isBlank() ? "" : ": " + message);
    }

    static String truncate(String value) {
        return value == null ? "unknown" : value.substring(0, Math.min(950, value.length()));
    }
}
