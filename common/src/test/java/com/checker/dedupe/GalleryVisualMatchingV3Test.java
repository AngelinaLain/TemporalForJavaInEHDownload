package com.checker.dedupe;

import com.checker.dto.GalleryPageFingerprint;
import com.checker.dto.GalleryVisualMatch;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class GalleryVisualMatchingV3Test {
    private static final String HASH = "aaaaaaaaaaaaaaaa";
    private static final String INVERTED = "5555555555555555";

    private GalleryPageFingerprint page(int index, String hash) {
        return GalleryPageFingerprint.builder().pageIndex(index).perceptualHash(hash).centerHash(hash).build();
    }

    private float[] unit(int axis) {
        float[] vector = new float[384];
        vector[axis] = 1;
        return vector;
    }

    private GalleryVisualMatch compare(String hash, GalleryVisualMatching.Vectors right) {
        return GalleryVisualMatching.matchV3(1L, List.of(page(2, HASH)), 2L, List.of(page(3, hash)),
                DedupeSettings.defaults(), new GalleryVisualMatching.Vectors("v", Map.of(2, unit(0))), right);
    }

    @Test
    void rejectsHashCollisionsAndRecoversStrongDinoMatchesWithoutRecommendingSinglePages() {
        var collision = compare(HASH, new GalleryVisualMatching.Vectors("v", Map.of(3, unit(1))));
        assertEquals(3, collision.getAlgorithmVersion());
        assertEquals(0, collision.getMatchedPages());
        var recovered = compare(INVERTED, new GalleryVisualMatching.Vectors("v", Map.of(3, unit(0))));
        assertEquals(1, recovered.getMatchedPages());
        assertTrue(recovered.getReason().contains("找回 1 页"));
        assertNull(recovered.getRecommendedGid());
    }

    @Test
    void fallsBackAsAPairForIncompatibleMissingOrDamagedEvidence() {
        for (var right : List.of(new GalleryVisualMatching.Vectors("cpu", Map.of(3, unit(1))),
                new GalleryVisualMatching.Vectors("v", Map.of(2, unit(1))),
                new GalleryVisualMatching.Vectors("v", Map.of(3, new float[]{1})),
                new GalleryVisualMatching.Vectors("v", Map.of(3, new float[384])))) {
            var match = compare(HASH, right);
            assertEquals(2, match.getAlgorithmVersion());
            assertEquals(1, match.getMatchedPages());
        }
    }

    @Test
    void cannotMatchCrossingPagesOrReuseASinglePage() {
        var pages = List.of(page(1, HASH), page(2, HASH), page(2, HASH));
        var match = GalleryVisualMatching.matchV3(1L, pages, 2L, pages, DedupeSettings.defaults(),
                new GalleryVisualMatching.Vectors("v", Map.of(1, unit(1), 2, unit(2))),
                new GalleryVisualMatching.Vectors("v", Map.of(1, unit(2), 2, unit(1))));
        assertEquals(1, match.getMatchedPages());
        assertEquals(50, match.getSampleCoverage());
    }
}
