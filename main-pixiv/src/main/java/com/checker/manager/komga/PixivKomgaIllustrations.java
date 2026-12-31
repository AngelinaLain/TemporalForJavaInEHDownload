package com.checker.manager.komga;

import com.checker.manager.komga.PixivKomgaManager.IllustrationBook;
import com.fasterxml.jackson.databind.JsonNode;
import okhttp3.MediaType;
import okhttp3.RequestBody;
import okhttp3.Response;

import java.io.IOException;
import java.time.Duration;

/** 核对插图更新后的文件和阅读进度。 */
final class PixivKomgaIllustrations {
    private final PixivKomgaHttp client;

    PixivKomgaIllustrations(PixivKomgaHttp client) {
        this.client = client;
    }

    IllustrationBook illustrationBook(String id, String library) throws IOException {
        if (library.isBlank() || !id.matches("[A-Za-z0-9_-]+") || client.base.isBlank() || client.apiKey.isBlank())
            throw new IOException("请检查 Komga 配置");
        String root = PixivKomgaHttp.physicalPath(client.mapper.readTree(client.execute(client.authorized(client.base + "/api/v1/libraries/" + library)
                .get().build())).path("root").asText());
        if (root == null || root.isBlank()) throw new IOException("未找到 Komga 书库根目录");
        root = root.replaceAll("/+$", "") + "/";
        String url = client.base + "/api/v1/books/" + id;
        JsonNode book = checkedBook(url, id, library);
        String path = PixivKomgaHttp.physicalPath(book.path("url").asText());
        if (path == null || !path.startsWith(root)) throw new IOException("Komga 书籍路径与书库不匹配");
        JsonNode progress = book.path("readProgress");
        JsonNode locator = progress.isObject() && !progress.path("completed").asBoolean()
                ? client.mapper.readTree(client.execute(client.authorized(url + "/progression").get().build())) : null;
        return new IllustrationBook(id, library, path.substring(root.length()), book.path("sizeBytes").asLong(),
                progress, locator, book.path("media").path("status").asText());
    }

    private JsonNode checkedBook(String url, String id, String library) throws IOException {
        JsonNode book = client.mapper.readTree(client.execute(client.authorized(url).get().build()));
        if (!id.equals(book.path("id").asText()) || !library.equals(book.path("libraryId").asText())
                || book.path("deleted").asBoolean()) throw new IOException("Komga 书籍不属于此书库");
        return book;
    }

    void confirmIllustrations(IllustrationBook before, long size, byte[] hash) throws Exception {
        client.execute(client.authorized(client.base + "/api/v1/libraries/" + before.library() + "/scan?deep=true")
                .post(RequestBody.create(new byte[0])).build());
        String url = client.base + "/api/v1/books/" + before.id();
        for (int i = 0; i < 60; i++) {
            Thread.sleep(3000);
            JsonNode book = checkedBook(url, before.id(), before.library());
            if (book.path("sizeBytes").asLong() != size || !"READY".equals(book.path("media").path("status").asText()))
                continue;
            try (Response response = client.http.newBuilder().callTimeout(Duration.ofMinutes(3)).followRedirects(false)
                    .build().newCall(client.authorized(url + "/file").get().build()).execute()) {
                if (!response.isSuccessful() || response.body() == null) throw new IOException("无法校验 Komga 文件");
                var digest = java.security.MessageDigest.getInstance("SHA-256");
                try (var stream = new java.security.DigestInputStream(response.body().byteStream(), digest)) {
                    stream.transferTo(java.io.OutputStream.nullOutputStream());
                }
                if (!java.util.Arrays.equals(hash, digest.digest())) continue;
            }
            JsonNode now = book.path("readProgress");
            // 扫描可能重置摘要页码，原有的阅读位置仍可能有效。
            if (before.locator() != null && now.path("page").asInt() == 1
                    && before.progress().path("page").asInt() > 1 && !now.path("completed").asBoolean()
                    && before.progress().path("readDate").equals(now.path("readDate"))) {
                var current = client.mapper.readTree(client.execute(client.authorized(url + "/progression").get().build()));
                if (before.locator().equals(current) && current.isObject() && current.hasNonNull("modified")) {
                    var saved = (com.fasterxml.jackson.databind.node.ObjectNode) current;
                    saved.put("modified", java.time.Instant.parse(saved.get("modified").asText()).plusMillis(1).toString());
                    client.execute(client.authorized(url + "/progression").put(RequestBody.create(
                            client.mapper.writeValueAsBytes(saved), MediaType.get("application/json"))).build());
                }
            }
            return;
        }
        throw new IOException("Komga 尚未完成文件校验");
    }
}
