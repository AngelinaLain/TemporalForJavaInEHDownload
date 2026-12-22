package com.checker.service.dedupe;

import com.checker.dao.dedupe.GalleryPageEmbeddingMapper;
import com.checker.dao.dedupe.VisualIndexMapper;
import com.checker.dedupe.DedupeSettings;
import com.checker.dedupe.GalleryVisualMatching;
import com.checker.dto.GalleryPageFingerprint;
import com.checker.dto.VisualBatch;
import com.checker.dto.VisualEmbedding;
import com.checker.entity.EhGalleriesEntity;
import com.checker.manager.ai.AiInternalClient;
import com.checker.manager.archive.ArchiveSampleImageExtractor.SampleImage;
import com.checker.manager.dedupe.ArchiveVisualFingerprintExtractor.Samples;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.checker.model.dataobject.dedupe.GalleryPageEmbeddingEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReviewVectorsTest {
    private final AiInternalClient ai = mock(AiInternalClient.class);
    private final GalleryPageEmbeddingMapper mapper = mock(GalleryPageEmbeddingMapper.class);
    private final ReviewVectors.Samples images = mock(ReviewVectors.Samples.class);
    private final ReviewVectors.Side left = side(1L);
    private final ReviewVectors.Side right = side(2L);

    private static ReviewVectors.Side side(long gid) {
        var gallery = new EhGalleriesEntity();
        gallery.setGid(gid);
        var page = new GalleryPageFingerprint();
        page.setPageIndex(4);
        return new ReviewVectors.Side(gallery, List.of(page));
    }

    private static VisualBatch batch(String version, int dim, int count) {
        float[][] vectors = new float[count][dim];
        for (int i = 0; i < count; i++) vectors[i][i] = 1;
        return new VisualBatch(version, version, dim, vectors);
    }

    private ReviewVectors.Pair load() throws Exception {
        return new ReviewVectors(ai, mapper, images, () -> {}).load(left, right);
    }

    @BeforeEach
    void setup() throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(300, 600, BufferedImage.TYPE_INT_RGB), "png", out);
        when(images.read(any(), anySet())).thenReturn(Map.of(4, new SampleImage(4, "input.png", "image/png", out.toByteArray())));
        when(ai.embeddingStatus()).thenReturn(Map.of("remoteEnabled", true, "available", true, "modelVersion", "cpu",
                "dinoVersion", "dino", "clipVersion", "clip"));
        when(ai.embed(any(), anyString())).thenReturn(VisualEmbedding.builder().model("int8").modelVersion("cpu")
                .dimensions(2).values(new float[]{0, 1}).build());
        when(ai.embedBatch(anyString(), anyString(), anyList())).thenAnswer(invocation -> {
            boolean clip = invocation.getArgument(0).equals("clip");
            List<byte[]> thumbnails = invocation.getArgument(2);
            var png = ImageIO.read(new ByteArrayInputStream(thumbnails.get(0)));
            assertEquals(clip ? 256 : 224, png.getWidth());
            assertEquals(clip ? 512 : 224, png.getHeight());
            return batch(invocation.getArgument(1), clip ? 512 : 384, 1);
        });
        when(ai.embedTexts(eq("clip"), anyList())).thenReturn(batch("clip", 512, 6));
    }

    @Test
    void publishedIndexReadsOnlyTheSameArchivePagesAndStopsUsingChangedEvidence() throws Exception {
        var indexes = mock(VisualIndexMapper.class);
        var service = new VisualIndexService(indexes, mapper, ai, new ObjectMapper());
        var page = left.pages().get(0);
        page.setAlgorithmVersion(2);
        page.setSource("ARCHIVE");
        page.setPerceptualHash("aaaaaaaaaaaaaaaa");
        page.setCenterHash("aaaaaaaaaaaaaaaa");
        List<GalleryPageEmbeddingEntity> rows = new ArrayList<>();
        when(mapper.upsert(any())).thenAnswer(call -> { rows.add(call.getArgument(0)); return 1; });
        var samples = new Samples(left.pages(), images.read(left.gallery(), Set.of(4)));
        var index = service.generate(left.gallery(), samples, () -> {});
        assertTrue(index.isComplete());
        assertEquals("gpu-dino224-v1:dino", index.getDinoVersion());
        assertEquals("gpu-clip512-v1:clip", index.getClipVersion());
        verify(indexes).publish(index);
        when(indexes.selectById(1L)).thenReturn(index);
        when(mapper.selectList(any())).thenReturn(rows);
        assertTrue(service.summary(1L).get("labels").toString().contains("封面"));
        var stored = service.vectors(1L, left.pages());
        assertEquals(384, stored.pages().get(4).length);
        page.setCenterHash("0000000000000000");
        var changed = service.vectors(1L, left.pages());
        assertTrue(changed.pages().isEmpty());
        assertEquals(2, GalleryVisualMatching.matchV3(1L, left.pages(), 2L, left.pages(),
                DedupeSettings.defaults(), changed, stored).getAlgorithmVersion());
        page.setSource("PREVIEW");
        assertNull(service.vectors(1L, left.pages()));
    }

    @Test
    void offlineGpuPublishesRetryableCpuIndexWithoutClipLabels() throws Exception {
        var indexes = mock(VisualIndexMapper.class);
        var service = new VisualIndexService(indexes, mapper, ai, new ObjectMapper());
        when(ai.embeddingStatus()).thenReturn(Map.of("available", true, "remoteEnabled", true, "modelVersion", "cpu"));
        when(ai.embed(any(), anyString())).thenReturn(VisualEmbedding.builder().model("int8").modelVersion("cpu")
                .dimensions(384).values(batch("cpu", 384, 1).vectors()[0]).build());
        var samples = new Samples(left.pages(), images.read(left.gallery(), Set.of(4)));
        var index = service.generate(left.gallery(), samples, () -> {});
        verify(indexes).publish(index);
        assertFalse(index.isComplete());
        assertEquals("LOCAL_CPU", index.getBackend());
        assertEquals("cpu", index.getDinoVersion());
        assertNull(index.getLabels());
        assertNotNull(index.getWarning());
    }

    @Test
    void indexesOneArchiveAndAbstainsWhenLabelsTie() throws Exception {
        var result = new ReviewVectors(ai, mapper, images, () -> {}).index(left);
        assertEquals(Map.of("封面", List.of(5)), result.details().get("leftLabels"));
        assertFalse(result.details().containsKey("rightLabels"));
        assertTrue(result.right().isEmpty());
        assertEquals("待确认", ReviewVectors.classify(new float[]{1, 0}, new float[][]{{1, 0}, {1, 0}}));
        verify(images).read(any(), anySet());
        verify(mapper, times(2)).upsert(any());
    }

    @Test
    void usesGpuAndReusesOnlyCurrentPageAndModelCaches() throws Exception {
        List<GalleryPageEmbeddingEntity> rows = new ArrayList<>();
        when(mapper.upsert(any())).thenAnswer(i -> { rows.add(i.getArgument(0)); return 1; });
        var pair = load();
        assertTrue(pair.warnings().isEmpty());
        assertEquals("REMOTE_GPU", pair.details().get("backend"));
        assertEquals(Map.of("封面", List.of(5)), pair.details().get("leftLabels"));
        assertEquals(384, pair.left().get(4).getDimensions());
        assertEquals(4, rows.size());
        verify(images, times(2)).read(any(), anySet());
        verify(ai, never()).embed(any(), anyString());
        when(mapper.selectList(any())).thenReturn(rows);
        var cached = load();
        assertEquals(true, cached.details().get("dinoCached"));
        assertEquals(false, cached.details().get("remoteImagesAttempted"));
        verify(images, times(2)).read(any(), anySet());
        verify(ai, times(4)).embedBatch(anyString(), anyString(), anyList());
    }

    @Test
    void failedSecondDinoBatchSwitchesBothSidesToLocalAndDiscardsSemanticEvidence() throws Exception {
        doReturn(batch("dino", 384, 1)).doThrow(new IllegalStateException("offline"))
                .when(ai).embedBatch(eq("dinov2"), anyString(), anyList());
        var result = load();
        assertEquals("LOCAL_CPU", result.details().get("backend"));
        assertEquals("cpu", result.left().get(4).getModelVersion());
        assertEquals("cpu", result.right().get(4).getModelVersion());
        assertFalse(result.details().containsKey("clipVersion"));
        assertTrue((boolean) result.details().get("remoteImagesAttempted"));
        assertFalse(result.warnings().isEmpty());
        verify(ai, times(2)).embed(any(), anyString());
    }

    @Test
    void clipFailureLeavesGpuDinoIntact() throws Exception {
        doThrow(new IllegalStateException()).when(ai).embedBatch(eq("clip"), anyString(), anyList());
        var result = load();
        assertEquals("REMOTE_GPU", result.details().get("backend"));
        assertFalse(result.warnings().isEmpty());
        assertFalse(result.details().containsKey("leftLabels"));
        verify(ai, never()).embed(any(), anyString());
    }

    @Test
    void wrongClipTextVersionCannotLabelImages() throws Exception {
        when(ai.embedTexts(eq("clip"), anyList())).thenReturn(batch("other", 512, 6));
        var result = load();
        assertEquals("REMOTE_GPU", result.details().get("backend"));
        assertFalse(result.details().containsKey("leftLabels"));
        assertFalse(result.warnings().isEmpty());
    }

    @Test
    void offlineGpuDoesNotTransmitImages() throws Exception {
        when(ai.embeddingStatus()).thenReturn(Map.of("available", true, "remoteEnabled", true, "modelVersion", "cpu"));
        var result = load();
        assertEquals("LOCAL_CPU", result.details().get("backend"));
        assertEquals(false, result.details().get("remoteImagesAttempted"));
        verify(ai, never()).embedBatch(anyString(), anyString(), anyList());
    }

    @Test
    void invalidGpuOutputWithoutLocalBackendFailsClearly() {
        when(ai.embeddingStatus()).thenReturn(Map.of("dinoVersion", "dino", "available", false));
        doReturn(batch("wrong", 384, 1)).when(ai).embedBatch(anyString(), anyString(), anyList());
        assertThrows(IllegalStateException.class, this::load);
        verify(mapper, never()).upsert(any());
    }
}
