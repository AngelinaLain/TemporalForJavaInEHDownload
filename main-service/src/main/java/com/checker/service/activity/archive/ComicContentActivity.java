package com.checker.service.activity.archive;

import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;

@ActivityInterface
public interface ComicContentActivity {
    @ActivityMethod void generateComicDraft(long gid, String runId);
}
