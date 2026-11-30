package com.checker.model.dto;

import java.util.List;

/** Search criteria shared by the interactive search and persistent Pixiv subscriptions. */
public record PixivSearchFilterRequest(String keyword, List<String> tags, String authorId,
                                       String authorName, String searchTarget, String sort, int offset) { }
