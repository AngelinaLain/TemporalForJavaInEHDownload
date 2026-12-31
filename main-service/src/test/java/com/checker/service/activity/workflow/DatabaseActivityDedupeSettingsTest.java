package com.checker.service.activity.workflow;

import com.checker.dao.catalog.EhGalleriesMapper;
import com.checker.dedupe.DedupeSettings;
import com.checker.entity.EhGalleriesEntity;
import com.checker.service.dedupe.DedupeReviewService;
import com.checker.service.dedupe.GalleryDownloadClaimService;
import com.checker.shared.DownloadStatus;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DatabaseActivityDedupeSettingsTest {
    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class Transactions {}

    /** 通过真实的 Spring 代理调用服务，验证候选锁与画廊行锁都在同一事务中。 */
    @Test void rollsBackClaimIfReviewFailsAfterLocking() {
        var galleries = mock(EhGalleriesMapper.class);
        var reviews = mock(DedupeReviewService.class);
        var manager = mock(PlatformTransactionManager.class);
        var transaction = mock(TransactionStatus.class);
        when(manager.getTransaction(any())).thenReturn(transaction);
        var gallery = new EhGalleriesEntity();
        gallery.setGid(42L);
        gallery.setCandidateKey("bucket");
        gallery.setDownloadStatus(DownloadStatus.PENDING.getValue());
        when(galleries.selectById(42L)).thenReturn(gallery);
        when(galleries.selectGalleryForUpdate(42L)).thenReturn(gallery);
        var failure = new IllegalStateException("模拟读取审核配置失败");
        when(reviews.settingsSnapshot()).thenThrow(failure);

        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(Transactions.class, GalleryDownloadClaimService.class);
            context.registerBean(EhGalleriesMapper.class, () -> galleries);
            context.registerBean(DedupeReviewService.class, () -> reviews);
            context.registerBean(PlatformTransactionManager.class, () -> manager);
            context.refresh();
            var claims = context.getBean(GalleryDownloadClaimService.class);
            var activity = new DatabaseActivityImpl(null, null, claims, null);
            assertSame(failure, assertThrows(IllegalStateException.class, () -> activity.claimGalleryForDownload(42L)));
            var order = inOrder(manager, galleries, reviews);
            order.verify(manager).getTransaction(any());
            order.verify(galleries).selectById(42L);
            order.verify(galleries).ensureDedupeLock("bucket");
            order.verify(galleries).lockDedupeCandidate("bucket");
            order.verify(galleries).selectGalleryForUpdate(42L);
            order.verify(reviews).settingsSnapshot();
            order.verify(manager).rollback(transaction);
            verify(manager, never()).commit(any());
        }
    }

    @Test void oneDownloadClaimUsesOneSnapshotForReviewHoldingClusteringAndScores() {
        EhGalleriesMapper galleries = mock(EhGalleriesMapper.class);
        DedupeReviewService reviews = mock(DedupeReviewService.class);
        var claims = new GalleryDownloadClaimService(galleries, reviews);
        DatabaseActivityImpl activity = new DatabaseActivityImpl(null, null, claims, null);
        EhGalleriesEntity gallery = new EhGalleriesEntity();
        gallery.setGid(42L); gallery.setCandidateKey("bucket"); gallery.setDownloadStatus(DownloadStatus.PENDING.getValue());
        List<EhGalleriesEntity> bucket = List.of(gallery);
        DedupeSettings snapshot = new DedupeSettings(70, 92, 90, 12, 5, 85, 8);
        when(galleries.selectById(42L)).thenReturn(gallery);
        when(galleries.selectGalleryForUpdate(42L)).thenReturn(gallery);
        when(galleries.selectList(any())).thenReturn(bucket);
        when(reviews.settingsSnapshot()).thenReturn(snapshot)
                .thenThrow(new AssertionError("本次认领不能再次读取变化中的配置"));
        when(reviews.findByCandidateKey("bucket")).thenReturn(List.of());
        when(reviews.heldGids(eq(bucket), eq(List.of()), same(snapshot))).thenReturn(Set.of());
        when(reviews.cluster(eq(bucket), eq(List.of()), same(snapshot))).thenReturn(List.of(bucket));
        when(reviews.choosePreferred(eq(bucket), eq(List.of()))).thenReturn(gallery);

        assertTrue(activity.claimGalleryForDownload(42L));
        verify(reviews).settingsSnapshot();
        verify(reviews).ensureGrayZoneReviews(eq("bucket"), eq(bucket), same(snapshot));
        verify(reviews).heldGids(eq(bucket), eq(List.of()), same(snapshot));
        verify(reviews).cluster(eq(bucket), eq(List.of()), same(snapshot));
        verify(galleries).update(isNull(), any());
    }
}
