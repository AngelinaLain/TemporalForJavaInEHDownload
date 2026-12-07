package com.checker.service;

import com.checker.model.dataobject.PixivNovel;
import okhttp3.HttpUrl;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 为作品补充 Pixiv 原文链接与 Komga 阅读链接。
 */
@Component
public class PixivNovelLinks {
    /** Komga 基础 URL，未配置或包含凭证时为空。 */
    private final HttpUrl komgaBase;

    /**
     * 解析 Komga 基础 URL，优先使用对外地址。
     *
     * @param publicUrl   Komga 对外地址，可为空
     * @param internalUrl Komga 内部地址，可为空
     */
    public PixivNovelLinks(@Value("${pixiv.komga.public-url:}") String publicUrl,
                           @Value("${pixiv.komga.url:}") String internalUrl) {
        String address = publicUrl == null || publicUrl.isBlank() ? internalUrl : publicUrl;
        HttpUrl parsed = null;
        try {
            if (address != null && !address.isBlank()) {
                parsed = HttpUrl.parse(address.replaceAll("/+$", "") + "/");
                if (parsed != null && (!parsed.username().isEmpty() || !parsed.password().isEmpty())) parsed = null;
            }
        } catch (IllegalArgumentException ignored) { }
        komgaBase = parsed;
    }

    /**
     * 为单个作品补充原文链接与 Komga 阅读链接。
     *
     * @param novel 作品实体
     * @return 补充链接后的作品实体，入参为空时返回空
     */
    public PixivNovel add(PixivNovel novel) {
        if (novel == null) return null;
        novel.setSourceUrl("https://www.pixiv.net/novel/show.php?id=" + novel.getNovelId());
        if (komgaBase != null && novel.getKomgaBookId() != null && !novel.getKomgaBookId().isBlank())
            novel.setKomgaUrl(komgaBase.newBuilder().query(null).fragment(null)
                    .addPathSegment("book").addPathSegment(novel.getKomgaBookId()).build().toString());
        return novel;
    }

    /**
     * 批量为作品补充链接。
     *
     * @param novels 作品列表
     * @return 补充链接后的作品列表
     */
    public List<PixivNovel> addAll(List<PixivNovel> novels) {
        novels.forEach(this::add);
        return novels;
    }
}
