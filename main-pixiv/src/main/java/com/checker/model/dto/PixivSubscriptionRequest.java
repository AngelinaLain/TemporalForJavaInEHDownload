package com.checker.model.dto;

import java.util.List;

/** SEARCH polls matching novels; SERIES polls the ordered series catalogue. */
public record PixivSubscriptionRequest(String name, String scope, String keyword, List<String> tags,
        String authorId, String authorName, String searchTarget, Long seriesId, String seriesTitle,
        Integer intervalMinutes, Integer maxPages, Boolean enabled, Boolean autoImport,
        String initialMode, String seriesImportMode, Long collectionId, List<Long> selectedNovelIds) { }
