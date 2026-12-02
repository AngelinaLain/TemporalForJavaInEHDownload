package com.checker.common.temporal.pixiv;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;
import java.util.List;
import java.util.Map;

/** Java/Python payloads are JSON with snake_case field names. */
@ActivityInterface
public interface PixivCrawlActivity {
    @ActivityMethod(name = PixivTasks.VERIFY_TOKEN)
    VerifyResult verify(VerifyRequest request);
    @ActivityMethod(name = PixivTasks.SEARCH_NOVELS)
    SearchResult search(SearchRequest request);
    @ActivityMethod(name = PixivTasks.FETCH_SERIES)
    SeriesResult fetchSeries(SeriesRequest request);
    @ActivityMethod(name = PixivTasks.FETCH_NOVEL)
    Novel fetchNovel(NovelRequest request);
    @ActivityMethod(name = PixivTasks.LOOKUP_NOVEL)
    Novel lookupNovel(NovelRequest request);

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record VerifyRequest(String refreshToken) { }
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonIgnoreProperties(ignoreUnknown = true)
    record VerifyResult(boolean valid, String userId, String userName) { }
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record SearchRequest(String keyword, String searchTarget, String sort, int offset,
                         List<String> tags, String authorId, String authorName, String refreshToken) { }
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonIgnoreProperties(ignoreUnknown = true)
    record SearchResult(boolean hasNext, int nextOffset, List<Novel> novels) { }
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record SeriesRequest(long seriesId, Integer lastOrder, String refreshToken) { }
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonIgnoreProperties(ignoreUnknown = true)
    record SeriesResult(long seriesId, String seriesTitle, int totalNovels, boolean hasNext,
                        Integer nextLastOrder, List<Chapter> chapters) { }
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Chapter(long novelId, Integer seriesOrder, String title) { }
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Novel(long novelId, String title, String authorId, String authorName, List<String> tags,
                 String caption, Long seriesId, Integer seriesOrder, String content, String coverUrl,
                 Map<String, String> embeddedImages) {
        public Novel(long novelId, String title, String authorId, String authorName, List<String> tags,
                     String caption, Long seriesId, Integer seriesOrder, String content, String coverUrl) {
            this(novelId, title, authorId, authorName, tags, caption, seriesId, seriesOrder,
                    content, coverUrl, Map.of());
        }
    }
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record NovelRequest(long novelId, String refreshToken) { }
}
