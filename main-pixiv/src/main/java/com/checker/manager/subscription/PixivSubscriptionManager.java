package com.checker.manager.subscription;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.checker.dao.PixivSubscriptionItemMapper;
import com.checker.dao.PixivSubscriptionMapper;
import com.checker.model.dataobject.PixivSubscription;
import com.checker.model.dataobject.PixivSubscriptionItem;
import com.checker.model.dto.PixivSubscriptionRequest;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;

@Component
public class PixivSubscriptionManager {
    private final PixivSubscriptionMapper mapper;
    private final PixivSubscriptionItemMapper items;
    private final ObjectMapper json;
    public PixivSubscriptionManager(PixivSubscriptionMapper mapper, PixivSubscriptionItemMapper items, ObjectMapper json) {
        this.mapper = mapper; this.items = items; this.json = json;
    }
    public List<PixivSubscription> list() {
        return mapper.selectList(new LambdaQueryWrapper<PixivSubscription>().orderByDesc(PixivSubscription::getCreatedAt));
    }
    public PixivSubscription get(long id) {
        PixivSubscription value = mapper.selectById(id);
        if (value == null) throw new IllegalArgumentException("Pixiv subscription not found");
        return value;
    }
    public PixivSubscription save(Long id, PixivSubscriptionRequest request) {
        if (request.name() == null || request.name().isBlank() || request.name().length() > 120)
            throw new IllegalArgumentException("Invalid subscription name");
        String scope = request.scope() == null ? "SEARCH" : request.scope();
        if (!List.of("SEARCH", "SERIES").contains(scope)) throw new IllegalArgumentException("Invalid scope");
        List<String> tags = request.tags() == null ? List.of() : request.tags().stream()
                .filter(t -> t != null && !t.isBlank()).map(String::trim).distinct().toList();
        String keyword = request.keyword() == null ? "" : request.keyword().trim();
        String authorId = request.authorId() == null ? "" : request.authorId().trim();
        String authorName = request.authorName() == null ? "" : request.authorName().trim();
        if (tags.size() > 10 || tags.stream().anyMatch(t -> t.length() > 64) || keyword.length() > 200
                || authorName.length() > 255 || !authorId.matches("[0-9]{0,20}"))
            throw new IllegalArgumentException("Invalid search filter");
        if ("SEARCH".equals(scope) && keyword.isBlank() && tags.isEmpty() && authorId.isBlank() && authorName.isBlank())
            throw new IllegalArgumentException("Search subscription needs a keyword, tag, or author");
        if ("SERIES".equals(scope) && (request.seriesId() == null || request.seriesId() <= 0))
            throw new IllegalArgumentException("Series ID is required");
        String target = request.searchTarget() == null ? "partial_match_for_tags" : request.searchTarget();
        if (!List.of("partial_match_for_tags", "exact_match_for_tags", "text", "keyword").contains(target))
            throw new IllegalArgumentException("Invalid search target");
        int interval = request.intervalMinutes() == null ? 60 : request.intervalMinutes();
        int pages = request.maxPages() == null ? 3 : request.maxPages();
        if (interval < 15 || interval > 10080 || pages < 1 || pages > 10)
            throw new IllegalArgumentException("Invalid poll interval or page limit");
        String mode = request.initialMode() == null ? "NEW_ONLY" : request.initialMode();
        if (!List.of("NEW_ONLY", "CURRENT").contains(mode)) throw new IllegalArgumentException("Invalid initial mode");
        String seriesMode = request.seriesImportMode() == null ? "MERGED" : request.seriesImportMode();
        if (!List.of("MERGED", "SPLIT").contains(seriesMode)) throw new IllegalArgumentException("Invalid series import mode");
        PixivSubscription value = id == null ? new PixivSubscription() : get(id);
        value.setName(request.name().trim()); value.setScope(scope); value.setKeyword(keyword);
        try { value.setTags(json.writeValueAsString(tags)); }
        catch (JsonProcessingException e) { throw new IllegalArgumentException("Invalid tags", e); }
        value.setAuthorId(authorId); value.setAuthorName(authorName); value.setSearchTarget(target);
        value.setSeriesId(request.seriesId()); value.setSeriesTitle(request.seriesTitle());
        value.setIntervalMinutes(interval); value.setMaxPages(pages);
        value.setEnabled(request.enabled() == null || request.enabled());
        value.setAutoImport(request.autoImport() == null || request.autoImport());
        value.setInitialMode(mode); value.setSeriesImportMode(seriesMode); value.setCollectionId(request.collectionId());
        if (id == null) { value.setInitialScanDone(false); mapper.insert(value); }
        else mapper.updateById(value);
        return value;
    }
    public List<String> tags(PixivSubscription subscription) {
        try { return json.readValue(subscription.getTags(), new TypeReference<>() { }); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Corrupt subscription tags", e); }
    }
    @Transactional
    public PixivSubscription claimDue() {
        PixivSubscription due = mapper.lockNextDue();
        if (due != null) mapper.claim(due.getId());
        return due;
    }
    public void claim(long id) { mapper.claim(id); }
    public void success(long id) { mapper.succeeded(id); }
    public void failure(long id, String error) {
        mapper.failed(id, error == null ? "Unknown failure" : error.substring(0, Math.min(1000, error.length())));
    }
    public int discover(long id, long novelId, Long seriesId, String title) {
        return items.insertIfAbsent(id, novelId, seriesId, title == null ? "" : title);
    }
    public void status(long id, long novelId, String status) { items.status(id, novelId, status); }
    public void statusByNovel(long novelId, String status) { items.statusByNovel(novelId, status); }
    public void statusBySeries(long seriesId, String status) { items.statusBySeries(seriesId, status); }
    public List<PixivSubscriptionItem> items(long id) { get(id); return items.list(id); }
    public boolean hasPending(long id) { return items.pendingCount(id) > 0; }
    public boolean isImporting(long id) { return items.importingCount(id) > 0; }
    public void delete(long id) { get(id); mapper.deleteById(id); }
}
