package com.checker.manager.subscription;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.checker.dao.PixivSubscriptionMapper;
import com.checker.model.dataobject.PixivSubscription;
import com.checker.model.dto.PixivSubscriptionRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PixivSubscriptionManagerTest {
    @Test void clearingCollectionAndSeriesWritesNullsInUpdateSql() {
        var mapper = mock(PixivSubscriptionMapper.class);
        var row = new PixivSubscription();
        row.setId(1L);
        row.setCollectionId(7L);
        row.setSeriesId(99L);
        row.setSeriesTitle("Old");
        when(mapper.selectById(1L)).thenReturn(row);
        var manager = new PixivSubscriptionManager(mapper, null, new ObjectMapper());
        var request = new PixivSubscriptionRequest("Search", "SEARCH", "keyword", List.of(),
                "", "", null, null, "Old", 60, 3, true, true, "CURRENT", "MERGED", null, List.of());
        var saved = manager.save(1L, request);
        verify(mapper).updateById(saved);
        assertNull(saved.getCollectionId());
        assertNull(saved.getSeriesId());
        assertNull(saved.getSeriesTitle());
        var config = new MybatisConfiguration();
        config.addMapper(PixivSubscriptionMapper.class);
        var sql = config.getMappedStatement(PixivSubscriptionMapper.class.getName() + ".updateById")
                .getBoundSql(Map.of("et", saved)).getSql().replace(" ", "");
        assertTrue(sql.contains("collection_id=?"), sql);
        assertTrue(sql.contains("series_id=?"), sql);
        assertTrue(sql.contains("series_title=?"), sql);
    }
}
