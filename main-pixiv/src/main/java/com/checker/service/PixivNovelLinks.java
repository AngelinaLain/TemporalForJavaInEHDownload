package com.checker.service;

import com.checker.model.dataobject.PixivNovel;
import okhttp3.HttpUrl;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class PixivNovelLinks {
    private final HttpUrl komgaBase;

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

    public PixivNovel add(PixivNovel novel) {
        if (novel == null) return null;
        novel.setSourceUrl("https://www.pixiv.net/novel/show.php?id=" + novel.getNovelId());
        if (komgaBase != null && novel.getKomgaBookId() != null && !novel.getKomgaBookId().isBlank())
            novel.setKomgaUrl(komgaBase.newBuilder().query(null).fragment(null)
                    .addPathSegment("book").addPathSegment(novel.getKomgaBookId()).build().toString());
        return novel;
    }

    public List<PixivNovel> addAll(List<PixivNovel> novels) {
        novels.forEach(this::add);
        return novels;
    }
}
