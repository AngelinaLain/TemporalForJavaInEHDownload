package com.checker.service.dedupe;

import com.checker.dedupe.DedupeSettings;
import com.checker.entity.EhGalleriesEntity;
import com.checker.shared.DownloadStatus;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 同一组候选共用评分规则，但审核通过和实际认领是两次不同的状态变化。 */
class DedupeDecisionTest {
    private final DedupeSettings settings = DedupeSettings.defaults();

    @Test
    void reviewReleasesPreferredBeforeClaimStartsDownload() {
        var chosen = member(42L, DownloadStatus.REVIEW_REQUIRED.name());
        var review = DedupeDecision.afterReview(chosen, chosen, settings);
        assertTrue(review.getParamNameValuePairs().containsValue(DownloadStatus.PENDING.getValue()));
        assertTrue(review.getParamNameValuePairs().containsValue("人工审核后的候选组首选版本"));
        var claim = DedupeDecision.forDownload(chosen, chosen, 42L, settings);
        assertTrue(claim.getParamNameValuePairs().containsValue(DownloadStatus.DOWNLOADING.getValue()));
        assertTrue(claim.getParamNameValuePairs().containsValue("候选组首选版本"));
    }

    @Test
    void protectsExistingDownloadsAndCompletedCopies() {
        var chosen = member(42L, DownloadStatus.PENDING.getValue());
        for (var status : new String[]{DownloadStatus.DOWNLOADING.name(), DownloadStatus.IMPORTED.getValue()}) {
            var other = member(43L, status);
            var review = DedupeDecision.afterReview(other, chosen, settings);
            var claim = DedupeDecision.forDownload(other, chosen, 42L, settings);
            assertFalse(review.getSqlSet().contains("download_status"));
            assertFalse(claim.getSqlSet().contains("download_status"));
            assertEquals(review.getParamNameValuePairs(), claim.getParamNameValuePairs());
        }
    }

    @Test
    void onlyReviewIgnoresFailedNonPreferredVersion() {
        var chosen = member(42L, DownloadStatus.IMPORTED.name());
        var other = member(43L, DownloadStatus.DOWNLOAD_FAILED.getValue());
        var review = DedupeDecision.afterReview(other, chosen, settings);
        assertTrue(review.getParamNameValuePairs().containsValue(DownloadStatus.IGNORED.getValue()));
        assertFalse(DedupeDecision.forDownload(other, chosen, null, settings).getSqlSet().contains("download_status"));
    }

    private EhGalleriesEntity member(long gid, String status) {
        var gallery = new EhGalleriesEntity();
        gallery.setGid(gid);
        gallery.setTitle("同一作品");
        gallery.setDownloadStatus(status);
        return gallery;
    }
}
