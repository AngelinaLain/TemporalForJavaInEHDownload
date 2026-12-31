package com.checker.service.archive;

import com.checker.entity.EhGalleriesEntity;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 按画廊编号、标题和相似度匹配旧归档，并识别已有归档的重复组。 */
final class ArchiveFilenameMatcher {
    private static final Pattern LEADING_GID = Pattern.compile("^\\[(\\d+)](?:\\s|$)");
    private static final Pattern EXTENSION = Pattern.compile("(?i)\\.(?:cbz|zip)$");
    private static final int MAX_FUZZY_CANDIDATES = 8;
    private static final Set<String> FRAGMENT_STOP_WORDS = Set.of(
            "chinese", "english", "japanese", "translated", "translation", "digital",
            "rewrite", "decensored", "uncensored", "complete", "ongoing");

    private ArchiveFilenameMatcher() {}

    static MatchResult findCandidates(EhGalleriesEntity gallery, List<String> archives) {
        if (gallery == null || gallery.getGid() == null || archives == null) {
            return new MatchResult("MISSING", List.of(), "未找到候选文件");
        }
        String gidPrefix = "[" + gallery.getGid() + "]";
        List<String> gidMatches = archives.stream()
                .filter(name -> name.regionMatches(true, 0, gidPrefix, 0, gidPrefix.length()))
                .filter(name -> name.length() == gidPrefix.length()
                        || Character.isWhitespace(name.charAt(gidPrefix.length())))
                .toList();
        if (!gidMatches.isEmpty()) {
            return new MatchResult("GID", gidMatches,
                    gidMatches.size() == 1 ? "按 GID 找到唯一旧文件" : "按 GID 找到多个候选文件，需人工确认");
        }

        List<String> titles = new ArrayList<>();
        addNormalized(titles, gallery.getTitle());
        addNormalized(titles, gallery.getOriginalTitle());
        List<String> fragments = new ArrayList<>();
        addFragments(fragments, gallery.getTitle());
        addFragments(fragments, gallery.getOriginalTitle());
        List<String> titleMatches = archives.stream()
                .filter(name -> {
                    String normalized = normalizeArchiveName(name);
                    return titles.stream().anyMatch(title -> title.length() >= 6
                            && (normalized.contains(title) || title.contains(normalized)));
                }).toList();
        if (!titleMatches.isEmpty()) {
            return new MatchResult("TITLE", titleMatches,
                    titleMatches.size() == 1 ? "按完整画廊名称找到唯一旧文件" : "按完整画廊名称找到多个候选文件，需人工确认");
        }

        List<ScoredFilename> scored = new ArrayList<>();
        for (String archive : archives) {
            String normalized = normalizeArchiveName(archive);
            double score = titles.stream().mapToDouble(title -> diceSimilarity(title, normalized)).max().orElse(0);
            double fragmentScore = fragments.stream().filter(normalized::contains)
                    .mapToDouble(fragment -> Math.min(0.78, 0.42 + fragment.length() / 80D))
                    .max().orElse(0);
            score = Math.max(score, fragmentScore);
            if (score >= 0.35) scored.add(new ScoredFilename(archive, score));
        }
        scored.sort(Comparator.comparingDouble(ScoredFilename::score).reversed()
                .thenComparing(ScoredFilename::filename, String.CASE_INSENSITIVE_ORDER));
        if (!scored.isEmpty()) {
            double floor = Math.max(0.35, scored.get(0).score() - 0.12);
            List<String> fuzzy = scored.stream().filter(item -> item.score() >= floor)
                    .limit(MAX_FUZZY_CANDIDATES).map(ScoredFilename::filename).toList();
            return new MatchResult("FUZZY", fuzzy,
                    fuzzy.size() == 1 ? "按标题片段模糊匹配到唯一候选" : "按标题片段找到多个候选文件，需人工确认");
        }
        return new MatchResult("MISSING", List.of(), "GID、完整标题和标题片段均未匹配到文件");
    }

    private static void addNormalized(List<String> values, String value) {
        String normalized = normalize(value);
        if (normalized.length() >= 4 && !values.contains(normalized)) values.add(normalized);
    }

    private static void addFragments(List<String> values, String value) {
        if (value == null) return;
        String normalizedValue = Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        for (String part : normalizedValue.split("[\\p{P}\\p{S}\\s]+")) {
            String fragment = normalize(part);
            if (fragment.length() >= 6 && !FRAGMENT_STOP_WORDS.contains(fragment)
                    && !values.contains(fragment)) values.add(fragment);
        }
    }

    private static String normalizeArchiveName(String filename) {
        String withoutExtension = EXTENSION.matcher(filename == null ? "" : filename).replaceFirst("");
        return normalize(LEADING_GID.matcher(withoutExtension).replaceFirst(""));
    }

    private static String normalize(String value) {
        if (value == null) return "";
        return Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[\\p{P}\\p{S}\\s]+", "");
    }

    private static double diceSimilarity(String left, String right) {
        if (left.isEmpty() || right.isEmpty()) return 0;
        if (left.equals(right)) return 1;
        if (left.length() < 2 || right.length() < 2) return left.equals(right) ? 1 : 0;
        Map<String, Integer> leftPairs = bigrams(left);
        Map<String, Integer> rightPairs = bigrams(right);
        int overlap = 0;
        for (Map.Entry<String, Integer> entry : leftPairs.entrySet()) {
            overlap += Math.min(entry.getValue(), rightPairs.getOrDefault(entry.getKey(), 0));
        }
        return 2D * overlap / ((left.length() - 1) + (right.length() - 1));
    }

    private static Map<String, Integer> bigrams(String value) {
        Map<String, Integer> result = new HashMap<>();
        for (int i = 0; i < value.length() - 1; i++) result.merge(value.substring(i, i + 2), 1, Integer::sum);
        return result;
    }

    static boolean isArchive(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".cbz") || lower.endsWith(".zip");
    }

    static Long canonicalGid(EhGalleriesEntity gallery) {
        return gallery.getDuplicateOfGid() == null ? gallery.getGid() : gallery.getDuplicateOfGid();
    }

    static Set<Long> findArchivedGroups(List<EhGalleriesEntity> galleries, List<String> archives) {
        if (galleries == null || archives == null) return Set.of();
        Set<Long> archiveGids = new HashSet<>();
        Set<String> archiveNames = new HashSet<>();
        Set<String> archiveBases = new HashSet<>();
        for (String archive : archives) {
            if (archive == null) continue;
            archiveNames.add(archive.toLowerCase(Locale.ROOT));
            archiveBases.add(EXTENSION.matcher(archive).replaceFirst("").toLowerCase(Locale.ROOT));
            var matcher = LEADING_GID.matcher(archive);
            if (matcher.find()) {
                try {
                    archiveGids.add(Long.parseLong(matcher.group(1)));
                } catch (NumberFormatException ignored) {
                    // 超出整数范围的文件名前缀不能作为数据库中的 GID。
                }
            }
        }
        Set<Long> result = new HashSet<>();
        for (EhGalleriesEntity gallery : galleries) {
            String filename = gallery.getFilename();
            String lower = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
            String base = EXTENSION.matcher(lower).replaceFirst("");
            if (archiveGids.contains(gallery.getGid()) || archiveNames.contains(lower) || archiveBases.contains(base)) {
                result.add(canonicalGid(gallery));
            }
        }
        return result;
    }

    /**
     * 归档文件名匹配结果。
     *
     * @param type      匹配类型
     * @param filenames 候选归档文件名
     * @param message   附加提示信息
     */
    record MatchResult(String type, List<String> filenames, String message) {
    }

    /**
     * 带相似度分值的归档文件名候选。
     *
     * @param filename 归档文件名
     * @param score    相似度分值，越高越接近
     */
    private record ScoredFilename(String filename, double score) {
    }
}
