package com.checker.manager.archive;

import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import java.util.LinkedHashSet;
import java.util.List;

/** Merge series metadata while preserving the first chapter's author and stable identity. */
final class PixivBookMetadata {
    private PixivBookMetadata() { }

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
