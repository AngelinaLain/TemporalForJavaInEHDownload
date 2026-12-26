package com.checker.service.activity;

import io.temporal.activity.ActivityInterface;
import java.util.List;

/** All arguments and results are references. Chapter content stays inside workers. */
@ActivityInterface
public interface PixivSeriesActivity {
    record Ref(long novelId, Integer order) {}
    record Batch(long seriesId, String title, Long collectionId, boolean split, boolean history, List<Ref> chapters) {}

    List<String> checkSplitCoverage(long seriesId, int expected, List<Ref> chapters);
    void seriesProgress(long novelId, long seriesId, String title, boolean failed);
    String archiveChapters(Batch batch);
    void discardChapters(List<Ref> chapters);
}
