package com.checker.service.dedupe;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.checker.dao.dedupe.EmbeddingCodec;
import com.checker.dao.dedupe.GalleryPageEmbeddingMapper;
import com.checker.dedupe.VectorSimilarity;
import com.checker.dedupe.VisualThumbnail;
import com.checker.dto.GalleryPageFingerprint;
import com.checker.dto.VisualBatch;
import com.checker.dto.VisualEmbedding;
import com.checker.entity.EhGalleriesEntity;
import com.checker.manager.ai.AiInternalClient;
import com.checker.manager.archive.ArchiveSampleImageExtractor.SampleImage;
import com.checker.model.dataobject.dedupe.GalleryPageEmbeddingEntity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** 只在一次复核内共享状态。两侧的 DINOv2 必须使用同一个后端及同一个预处理版本。 */
final class ReviewVectors {
    private static final List<String> PROMPTS = List.of(
            "a manga book cover with large stylized title lettering", "a manga comic strip page in black and white",
            "a colorful anime drawing without text or panels", "a recruitment flyer with a QR code and contact details",
            "a plain page containing only a list of credits in small text", "a solid blank page with no text");
    private static final List<String> LABELS = List.of("封面", "漫画正文", "整页插画", "广告或招募", "制作人员页", "空白页");

    @FunctionalInterface
    interface Samples {
        Map<Integer, SampleImage> read(EhGalleriesEntity gallery, Set<Integer> pages) throws Exception;
    }

    record Side(EhGalleriesEntity gallery, List<GalleryPageFingerprint> pages) {}
    record Pair(Map<Integer, GalleryPageEmbeddingEntity> left, Map<Integer, GalleryPageEmbeddingEntity> right,
                Map<String, Object> details, List<String> warnings) {}

    record Model(String name, String version, int dimension) {
        boolean local() { return name.equals("local"); }
        boolean clip() { return name.equals("clip"); }
        String cacheKey() {
            if (local()) return version;
            return (clip() ? "gpu-clip512-v1:" : "gpu-dino224-v1:") + version;
        }
    }

    private final AiInternalClient ai;
    private final GalleryPageEmbeddingMapper mapper;
    private final Samples samples;
    private final Runnable heartbeat;
    private final Map<String, Object> details = new LinkedHashMap<>();
    private final List<String> warnings = new ArrayList<>();
    private boolean sentImages;
    private boolean dinoComputed;

    ReviewVectors(AiInternalClient ai, GalleryPageEmbeddingMapper mapper, Samples samples, Runnable heartbeat) {
        this.ai = ai;
        this.mapper = mapper;
        this.samples = samples;
        this.heartbeat = heartbeat;
    }

    Pair load(Side left, Side right) throws Exception {
        return loadSides(left, Objects.requireNonNull(right));
    }

    /** 单本建索引沿用复核的版本校验、缓存与 CPU 回退。 */
    Pair index(Side gallery) throws Exception {
        return loadSides(gallery, null);
    }

    private Pair loadSides(Side left, Side right) throws Exception {
        var status = ai.embeddingStatus();
        boolean local = Boolean.TRUE.equals(status.get("available"));
        String dino = (String) status.get("dinoVersion");
        String clip = (String) status.get("clipVersion");
        if (dino != null) {
            Model gpu = new Model("dinov2", dino, 384);
            try {
                var first = remoteSide(left, gpu, clip);
                var second = right == null ? new RemoteSide(null, null) : remoteSide(right, gpu, clip);
                if (clip != null) describe(first.clip(), second.clip(), clip);
                else if (Boolean.TRUE.equals(status.get("clipEnabled"))) warnings.add("未发现兼容的 CLIP 模型");
                details.put("gpuName", status.get("gpuName"));
                return result(first.dino(), second.dino(), gpu);
            } catch (GpuFailure failure) {
                if (!local) throw new IllegalStateException("远端 DINOv2 推理失败，且本地 ONNX 不可用");
                warnings.add("远端 DINOv2 推理失败，已使用本地 CPU");
            }
        } else if (Boolean.TRUE.equals(status.get("remoteEnabled"))) {
            warnings.add(status.getOrDefault("remoteError", "GPU 不可用") + "，已使用本地 CPU");
        }
        if (!local || !(status.get("modelVersion") instanceof String version) || version.isBlank()) {
            throw new IllegalStateException("远端 GPU 和本地 DINOv2 均不可用，请检查 Image AI 和 ONNX 配置");
        }
        dinoComputed = false;
        Model cpu = new Model("local", version, 0);
        return result(localSide(left, cpu), right == null ? null : localSide(right, cpu), cpu);
    }

    private Pair result(Cache left, Cache right, Model model) {
        details.put("backend", model.local() ? "LOCAL_CPU" : "REMOTE_GPU");
        details.put("modelVersion", model.version());
        details.put("dinoCached", !dinoComputed);
        details.put("remoteImagesAttempted", sentImages);
        return new Pair(left.rows, right == null ? Map.of() : right.rows, details, warnings);
    }

    private record RemoteSide(Cache dino, Cache clip) {}

    private RemoteSide remoteSide(Side side, Model gpu, String clipVersion) throws Exception {
        Cache dino = new Cache(side, gpu);
        Cache clip = clipVersion == null ? null : new Cache(side, new Model("clip", clipVersion, 512));
        var missing = new TreeSet<>(dino.missing);
        if (clip != null) missing.addAll(clip.missing);
        if (!missing.isEmpty()) {
            Map<Integer, SampleImage> images;
            try {
                images = samples.read(side.gallery(), missing);
            } catch (Exception failure) {
                if (!dino.missing.isEmpty()) throw failure;
                warnings.add("无法读取 CLIP 抽样页，已保留 DINOv2 缓存");
                return new RemoteSide(dino, null);
            }
            // 按升序生成两批缩略图。单页原始像素仅解码一次，不持有整本解码后的图片。
            var dinoPages = new ArrayList<byte[]>();
            var clipPages = new ArrayList<byte[]>();
            for (int index : missing) {
                boolean dinoPending = dino.missing.contains(index);
                if (!dinoPending && clip == null) continue;
                try {
                    var sample = images.get(index);
                    if (sample == null) throw new IllegalStateException("归档中缺少采样页 " + index);
                    var source = VisualThumbnail.decode(sample.bytes(), 40_000_000L);
                    if (dinoPending) {
                        dinoPages.add(VisualThumbnail.png(source, false));
                        dinoPending = false;
                    }
                    if (clip != null && clip.missing.contains(index)) clipPages.add(VisualThumbnail.png(source, true));
                } catch (Exception failure) {
                    if (dinoPending) throw failure;
                    warnings.add("无法生成 CLIP 缩略图，已跳过该画廊的语义识别");
                    clip = null;
                }
            }
            if (!dino.missing.isEmpty()) {
                remoteBatch(dino, dinoPages);
                dinoComputed = true;
            }
            if (clip != null && !clip.missing.isEmpty()) {
                try {
                    remoteBatch(clip, clipPages);
                } catch (GpuFailure failure) {
                    warnings.add("GID " + side.gallery().getGid() + " 的 CLIP 识别失败");
                    clip = null;
                }
            }
        }
        return new RemoteSide(dino, clip);
    }

    private void remoteBatch(Cache cache, List<byte[]> pages) {
        Model model = cache.model;
        for (int start = 0; start < pages.size(); start += 16) {
            List<byte[]> chunk = pages.subList(start, Math.min(start + 16, pages.size()));
            VisualBatch batch;
            heartbeat.run();
            try {
                sentImages = true;
                batch = ai.embedBatch(model.name(), model.version(), chunk);
                batch.validate(model.version(), model.dimension(), chunk.size());
            } catch (Exception failure) {
                throw new GpuFailure(failure);
            }
            for (int i = 0; i < chunk.size(); i++) {
                cache.save(cache.missing.get(start + i), batch.model(), batch.vectors()[i]);
            }
        }
    }

    private Cache localSide(Side side, Model cpu) throws Exception {
        Cache cache = new Cache(side, cpu);
        if (cache.missing.isEmpty()) return cache;
        var images = samples.read(side.gallery(), new LinkedHashSet<>(cache.missing));
        for (int index : cache.missing) {
            heartbeat.run();
            SampleImage image = images.get(index);
            if (image == null) throw new IllegalStateException("归档中缺少采样页 " + index);
            VisualEmbedding value = ai.embed(image.bytes(), image.pageName());
            if (value == null || !cpu.version().equals(value.getModelVersion()) || value.getDimensions() <= 0
                    || value.getValues() == null || value.getValues().length != value.getDimensions()) {
                throw new IllegalStateException("本地 DINOv2 版本或维度异常");
            }
            cache.save(index, value.getModel(), value.getValues());
        }
        return cache;
    }

    /** CLIP 文本和图片只在同一版本内比较。标签仅供人工参考，不进入判重和 LLM 提示词。 */
    private void describe(Cache left, Cache right, String version) {
        if (left == null && right == null) return;
        heartbeat.run();
        try {
            var texts = ai.embedTexts(version, PROMPTS);
            texts.validate(version, 512, PROMPTS.size());
            if (left != null) details.put("leftLabels", labels(left, texts.vectors()));
            if (right != null) details.put("rightLabels", labels(right, texts.vectors()));
            details.put("clipVersion", version);
        } catch (RuntimeException failure) {
            warnings.add("CLIP 语义分析不可用，已保留 DINOv2 结果");
        }
    }

    private static Map<String, List<Integer>> labels(Cache cache, float[][] prompts) {
        Map<String, List<Integer>> result = new LinkedHashMap<>();
        cache.rows.forEach((index, row) -> {
            float[] image = EmbeddingCodec.decode(row.getEmbedding(), row.getDimensions());
            result.computeIfAbsent(classify(image, prompts), ignored -> new ArrayList<>()).add(index + 1);
        });
        return result;
    }

    static String classify(float[] image, float[][] prompts) {
        double best = Double.NEGATIVE_INFINITY, second = Double.NEGATIVE_INFINITY;
        int label = 0;
        for (int i = 0; i < prompts.length; i++) {
            double similarity = VectorSimilarity.cosine(image, prompts[i]);
            if (similarity > best) {
                second = best;
                best = similarity;
                label = i;
            } else second = Math.max(second, similarity);
        }
        // 两个候选过于接近时不强行分类。余弦差不是置信概率。
        return best - second < 0.005 ? "待确认" : LABELS.get(label);
    }

    static String fingerprint(GalleryPageFingerprint page) {
        String source = page.getPerceptualHash() + ":" + page.getCenterHash() + ":" + page.getAlgorithmVersion();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** 只返回本次抽样中指纹仍然有效的向量，避免旧页干扰覆盖率。 */
    private final class Cache {
        final Model model;
        final long gid;
        final Map<Integer, String> fingerprints = new HashMap<>();
        final Map<Integer, GalleryPageEmbeddingEntity> rows = new TreeMap<>();
        final List<Integer> missing = new ArrayList<>();

        Cache(Side side, Model model) throws Exception {
            this.model = model;
            gid = side.gallery().getGid();
            var persisted = mapper.selectList(new QueryWrapper<GalleryPageEmbeddingEntity>()
                    .eq("gid", gid).eq("model_version", model.cacheKey()).eq("crop_type", "FULL"));
            for (var page : side.pages()) {
                fingerprints.put(page.getPageIndex(), fingerprint(page));
            }
            for (var row : persisted) {
                if (model.cacheKey().equals(row.getModelVersion()) && fingerprints.containsKey(row.getPageIndex())
                        && fingerprints.get(row.getPageIndex()).equals(row.getSourceFingerprint())
                        && (model.local() || row.getDimensions() == model.dimension())
                        && row.getEmbedding() != null && row.getEmbedding().length == row.getDimensions() * Float.BYTES) {
                    rows.put(row.getPageIndex(), row);
                }
            }
            fingerprints.keySet().stream().sorted().filter(i -> !rows.containsKey(i)).forEach(missing::add);
        }

        void save(int index, String name, float[] vector) {
            var row = new GalleryPageEmbeddingEntity();
            row.setGid(gid);
            row.setPageIndex(index);
            row.setCropType("FULL");
            row.setModelName(name);
            row.setModelVersion(model.cacheKey());
            row.setDimensions(vector.length);
            row.setEmbedding(EmbeddingCodec.encode(vector));
            row.setSourceFingerprint(fingerprints.get(index));
            mapper.upsert(row);
            rows.put(index, row);
        }
    }

    private static final class GpuFailure extends RuntimeException {
        GpuFailure(Exception cause) { super(cause); }
    }
}
