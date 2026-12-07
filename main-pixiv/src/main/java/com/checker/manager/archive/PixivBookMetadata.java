package com.checker.manager.archive;

import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 小说章节元数据合并工具，保留首章的作者与稳定标识。
 *
 * <p>用于把同一系列的多章合并成一本 EPUB 时的元数据聚合。</p>
 */
final class PixivBookMetadata {
    /** 工具类，禁止实例化。 */
    private PixivBookMetadata() { }

    /**
     * 合并章节元数据：标题与作者取首章，标签取并集，简介取首个非空值。
     *
     * @param chapters 同一系列的章节列表，不可为空
     * @return 合并后的元数据
     */
    static PixivCrawlActivity.Novel aggregate(List<PixivCrawlActivity.Novel> chapters) {
        PixivCrawlActivity.Novel first = chapters.get(0);
        LinkedHashSet<String> tags = new LinkedHashSet<>();
        String caption = null;
        for (PixivCrawlActivity.Novel chapter : chapters) {
            if (caption == null && chapter.caption() != null && !chapter.caption().isBlank())
                caption = chapter.caption();
            if (chapter.tags() != null) for (String tag : chapter.tags())
                if (tag != null && !tag.isBlank()) tags.add(tag);
        }
        return new PixivCrawlActivity.Novel(first.novelId(), first.title(), first.authorId(), first.authorName(),
                List.copyOf(tags), caption, first.seriesId(), first.seriesOrder(), first.content(), first.coverUrl(),
                first.embeddedImages());
    }
}
