package com.checker.dedupe;

import com.checker.entity.EhGalleriesEntity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.Matcher;
import java.util.function.BiPredicate;

/**
 * 根据标题、作者、原作、角色和页数识别同一作品的不同画廊版本。
 * 先生成较宽松的候选键缩小比较范围，再用多种信号评分和保守分组，避免把相似作品误合并。
 */
public final class GalleryDeduplication {

    /** 当前去重算法版本号，写入记录后用于识别指纹是否需要重算。 */
    public static final int ALGORITHM_VERSION = 2;
    /** 进入人工复核的最低分数（0-100）。 */
    public static final int REVIEW_MATCH_THRESHOLD = 65;
    /** 允许自动合并的最低分数（0-100）。 */
    public static final int AUTO_MATCH_THRESHOLD = 85;
    /** 参与身份识别的标签命名空间。 */
    private static final Set<String> IDENTITY_NAMESPACES = Set.of("parody", "character", "artist", "group");
    /** 表示实际创作者的标签命名空间。 */
    private static final Set<String> CREATOR_NAMESPACES = Set.of("artist", "group");
    /** 匹配标题中成对括号包裹的修饰片段。 */
    private static final Pattern BRACKETED_SEGMENT = Pattern.compile("[\\[【(（][^\\]】)）]{0,80}[\\]】)）]");
    /** 标记译者、语言等翻译信息的片段。 */
    private static final Pattern TRANSLATION_MARKER = Pattern.compile(
            "(?i)chinese|中文|汉化|漢化|翻译|翻譯|translated|translation|简体|繁体|簡體|繁體");
    /** 匹配不属于身份信息的字符，用于归一化标题。 */
    private static final Pattern NON_IDENTITY_CHARACTER = Pattern.compile(
            "[^\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsLatin}\\p{IsDigit}]+");
    /** 匹配标题中的纯数字。 */
    private static final Pattern TITLE_NUMBER = Pattern.compile("[0-9]+");
    /** 匹配标题中显式写出的章节号。 */
    private static final Pattern EXPLICIT_CHAPTER_NUMBER = Pattern.compile(
            "(?i)(?:\\b(?:ch(?:apter)?|vol(?:ume)?|part)\\.?\\s*|第\\s*)([0-9]+)");

    private GalleryDeduplication() {
    }

    /**
     * 根据现有标题与标签回填作品指纹、候选键和算法版本，信息不足时清除不可靠的识别值。
     */
    public static void populateIdentity(EhGalleriesEntity gallery) {
        calculateIdentity(gallery).ifPresentOrElse(identity -> {
            gallery.setDedupeKey(identity.key());
            gallery.setCandidateKey(identity.candidateKey());
            gallery.setDedupeConfidence(identity.confidence());
            gallery.setDedupeAlgorithmVersion(identity.algorithmVersion());
        }, () -> {
            gallery.setDedupeKey(null);
            gallery.setCandidateKey(null);
            gallery.setDedupeConfidence(null);
            gallery.setDedupeAlgorithmVersion(ALGORITHM_VERSION);
        });
    }

    /**
     * 判断记录是否已有可用于候选召回的作品键，缺少依据的记录不参与自动归组。
     *
     * @return 记录非空且候选键非空白时为 {@code true}
     */
    public static boolean isIdentifiable(EhGalleriesEntity gallery) {
        return gallery != null && gallery.getCandidateKey() != null && !gallery.getCandidateKey().isBlank();
    }

    /**
     * 优先使用原始标题，再提取稳定的作者等身份标签生成严格作品键。
     * 另用标题前缀生成候选键，只负责召回可能相同的作品；候选键相同本身不表示可以合并。
     *
     * @return 作品身份；记录为空、标题过短或缺少识别依据时返回 {@link Optional#empty()}
     */
    public static Optional<Identity> calculateIdentity(EhGalleriesEntity gallery) {
        if (gallery == null) {
            return Optional.empty();
        }

        String originalTitle = normalizeTitle(gallery.getOriginalTitle());
        boolean hasOriginalTitle = !originalTitle.isBlank();
        String title = hasOriginalTitle ? originalTitle : normalizeTitle(gallery.getTitle());
        if (title.length() < 2) {
            return Optional.empty();
        }

        List<String> identityTags = gallery.getTags() == null ? List.of() : gallery.getTags().stream()
                .filter(tag -> tag != null && tag.contains(":"))
                .map(GalleryDeduplication::normalizeTag)
                .filter(tag -> !tag.isBlank())
                .filter(tag -> IDENTITY_NAMESPACES.contains(tag.substring(0, tag.indexOf(':'))))
                .distinct()
                .sorted()
                .toList();

        if (!hasOriginalTitle && identityTags.size() < 2) {
            return Optional.empty();
        }

        List<String> creatorTags = identityTags.stream()
                .filter(tag -> CREATOR_NAMESPACES.contains(namespace(tag)))
                .toList();
        int confidence = hasOriginalTitle ? (creatorTags.isEmpty() ? 90 : 100) : 85;

        // strict key 用标题 + 作者/社团，避免 character/parody 标签抓取数量变化导致完全无法召回。
        String strictPayload = "v=" + ALGORITHM_VERSION + "|title=" + title
                + "|creators=" + String.join(",", creatorTags);
        // candidate key 是较宽松的阻塞键；真正是否同作品由 match() 的多信号评分决定。
        String candidateStem = firstCodePoints(title, 24);
        String candidateKey = sha256("v=" + ALGORITHM_VERSION + "|candidate=" + candidateStem);
        return Optional.of(new Identity(
                sha256(strictPayload), candidateKey, confidence, ALGORITHM_VERSION));
    }

    /**
     * 综合标题、作者、原作、角色及页数计算同作品分数，同时记录每项加减分原因供人工核对。
     *
     * @return 同作品分数及各项加减分原因；任一侧缺少数据时分数为 0
     */
    public static MatchResult match(EhGalleriesEntity left, EhGalleriesEntity right) {
        return match(left, right, DedupeSettings.defaults());
    }

    /**
     * 按指定设置计算同作品分数，章节编号或篇幅明显冲突时保留给人工确认。
     *
     * @param left 左侧画廊
     * @param right 右侧画廊
     * @param settings 去重判定参数
     * @return 同作品分数及各项加减分原因
     * @throws IllegalArgumentException 去重参数为空时抛出
     */
    public static MatchResult match(EhGalleriesEntity left, EhGalleriesEntity right, DedupeSettings settings) {
        if (settings == null) throw new IllegalArgumentException("去重参数不能为空");
        if (left == null || right == null) {
            return new MatchResult(0, "缺少画廊数据");
        }
        if (left.getGid() != null && left.getGid().equals(right.getGid())) {
            return new MatchResult(100, "GID 完全相同");
        }
        int score = 0;
        List<String> reasons = new ArrayList<>();
        String leftOriginal = normalizeTitle(left.getOriginalTitle());
        String rightOriginal = normalizeTitle(right.getOriginalTitle());
        String leftTitle = effectiveTitle(left);
        String rightTitle = effectiveTitle(right);

        if (!leftOriginal.isBlank() && leftOriginal.equals(rightOriginal)) {
            score += 70;
            reasons.add("原始标题相同 +70");
        } else if (!leftTitle.isBlank() && leftTitle.equals(rightTitle)) {
            score += 55;
            reasons.add("标准化标题相同 +55");
        } else {
            double similarity = titleSimilarity(leftTitle, rightTitle);
            if (similarity >= settings.titleSimilarityPercent() / 100D) {
                int points = (int) Math.round(similarity * 50D);
                score += points;
                reasons.add("标题相似 " + Math.round(similarity * 100D) + "% +" + points);
            }
        }

        Set<String> leftCreators = tagsInNamespaces(left, CREATOR_NAMESPACES);
        Set<String> rightCreators = tagsInNamespaces(right, CREATOR_NAMESPACES);
        if (!leftCreators.isEmpty() && !rightCreators.isEmpty()) {
            if (intersectionSize(leftCreators, rightCreators) > 0) {
                score += 20;
                reasons.add("作者/社团重合 +20");
            } else {
                score -= 35;
                reasons.add("作者/社团冲突 -35");
            }
        }

        score += namespaceOverlapScore(left, right, "parody", 10, -10, reasons, "原作");

        Set<String> leftCharacters = tagsInNamespaces(left, Set.of("character"));
        Set<String> rightCharacters = tagsInNamespaces(right, Set.of("character"));
        if (!leftCharacters.isEmpty() && !rightCharacters.isEmpty()) {
            double jaccard = jaccard(leftCharacters, rightCharacters);
            int points = (int) Math.round(jaccard * 10D);
            score += points;
            if (points > 0) reasons.add("角色重合 +" + points);
        }

        if (left.getPageCount() != null && left.getPageCount() > 0
                && right.getPageCount() != null && right.getPageCount() > 0) {
            double ratio = Math.min(left.getPageCount(), right.getPageCount()) * 1D
                    / Math.max(left.getPageCount(), right.getPageCount());
            if (ratio >= 0.95D) {
                score += 5;
                reasons.add("页数接近 +5");
            } else if (ratio >= 0.80D) {
                score += 2;
                reasons.add("页数基本接近 +2");
            }
        }

        int bounded = Math.max(0, Math.min(100, score));
        // 共同作者和角色可能把续篇、单篇与合集的分数抬高，明显矛盾不能只靠加分抵消。
        Set<String> leftNumbers = titleNumbers(left, leftTitle);
        Set<String> rightNumbers = titleNumbers(right, rightTitle);
        if (!leftNumbers.isEmpty() && !rightNumbers.isEmpty() && !leftNumbers.equals(rightNumbers)) {
            reasons.add("标题章节或编号不同，需人工确认");
        }
        if (hasLargePageDifference(left, right)) {
            reasons.add("页数相差一倍或更多，可能为单篇与合集，需人工确认");
        }
        return new MatchResult(bounded, reasons.isEmpty() ? "没有足够的共同信号" : String.join("；", reasons));
    }

    /**
     * 检查两条画廊的综合分数是否达到自动判定同一作品的阈值。
     *
     * @return 达到自动合并分数且章节编号、页数检查通过时为 {@code true}
     */
    public static boolean isAutomaticMatch(EhGalleriesEntity left, EhGalleriesEntity right) {
        return isAutomaticMatch(left, right, DedupeSettings.defaults());
    }

    /**
     * 使用指定的自动合并分数判断两本画廊，供一次任务内共享相同参数。
     *
     * @return 达到指定自动合并分数且章节编号、页数检查通过时为 {@code true}
     */
    public static boolean isAutomaticMatch(EhGalleriesEntity left, EhGalleriesEntity right, DedupeSettings settings) {
        if (match(left, right, settings).score() < settings.autoMatchScore()) return false;
        if (left.getGid() != null && left.getGid().equals(right.getGid())) return true;
        // 分数表示共同证据的多少，自动合并还必须通过章节与篇幅检查，降低阈值也不能绕过。
        Set<String> leftNumbers = titleNumbers(left, effectiveTitle(left));
        Set<String> rightNumbers = titleNumbers(right, effectiveTitle(right));
        return (leftNumbers.isEmpty() || rightNumbers.isEmpty() || leftNumbers.equals(rightNumbers))
                && !hasLargePageDifference(left, right);
    }

    /**
     * 按稳定顺序把候选画廊分组，新成员必须与组内每条记录都被判为同一作品。
     * 这种规则避免只因甲像乙、乙像丙，就把实际上不同的甲和丙连带合并；外部判定器可纳入人工结论。
     *
     * @return 分组后的画廊列表，每组内任意两条都按默认规则判为同一作品；候选为空时返回空列表
     */
    public static List<List<EhGalleriesEntity>> clusterCandidates(List<EhGalleriesEntity> candidates) {
        return clusterCandidates(candidates, GalleryDeduplication::isAutomaticMatch);
    }

    /**
     * 按稳定顺序把候选画廊分组，新成员必须与组内每条记录都被判为同一作品。
     * 这种规则避免只因甲像乙、乙像丙，就把实际上不同的甲和丙连带合并；外部判定器可纳入人工结论。
     *
     * @return 分组后的画廊列表，每组内任意两条都被外部判定器判为同一作品；候选为空时返回空列表
     */
    public static List<List<EhGalleriesEntity>> clusterCandidates(
            List<EhGalleriesEntity> candidates,
            BiPredicate<EhGalleriesEntity, EhGalleriesEntity> matcher) {
        if (candidates == null || candidates.isEmpty()) return List.of();
        if (matcher == null) throw new IllegalArgumentException("候选匹配器不能为空");
        List<EhGalleriesEntity> ordered = candidates.stream()
                .filter(item -> item != null && item.getGid() != null)
                .sorted(Comparator.comparingLong(EhGalleriesEntity::getGid))
                .toList();

        List<List<EhGalleriesEntity>> groups = new ArrayList<>();
        for (EhGalleriesEntity candidate : ordered) {
            List<EhGalleriesEntity> matchingGroup = groups.stream()
                    .filter(group -> group.stream()
                            .allMatch(member -> matcher.test(member, candidate)))
                    .findFirst()
                    .orElse(null);
            if (matchingGroup == null) {
                matchingGroup = new ArrayList<>();
                groups.add(matchingGroup);
            }
            matchingGroup.add(candidate);
        }
        return groups;
    }

    /**
     * 在同作品候选中优先选择评分更高的版本，再按页数和 GID 决定同分记录的顺序。
     *
     * @param candidates 候选画廊列表
     * @return 评分最高的候选画廊
     * @throws IllegalArgumentException 候选画廊为空时抛出
     */
    public static EhGalleriesEntity choosePreferred(List<EhGalleriesEntity> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            throw new IllegalArgumentException("候选画廊不能为空");
        }
        Comparator<EhGalleriesEntity> preference = Comparator
                .comparingDouble((EhGalleriesEntity gallery) -> valueOrZero(gallery.getRating()))
                .thenComparingInt(gallery -> intOrZero(gallery.getPageCount()))
                .thenComparingLong(gallery -> gallery.getGid() == null ? Long.MIN_VALUE : gallery.getGid());
        return candidates.stream().max(preference).orElseThrow();
    }

    /**
     * 统一标签分类和名称的字符形式、大小写与空白，供作品身份计算使用。
     */
    private static String normalizeTag(String tag) {
        if (tag == null || tag.isBlank()) return "";
        String normalized = Normalizer.normalize(tag, Normalizer.Form.NFKC)
                .trim()
                .toLowerCase(Locale.ROOT);
        int separator = normalized.indexOf(':');
        if (separator <= 0 || separator == normalized.length() - 1) {
            return "";
        }
        return normalized.substring(0, separator) + ":" + normalizeTitle(normalized.substring(separator + 1));
    }

    /**
     * 优先选择原始标题，缺少时使用显示标题，并做统一清理。
     */
    private static String effectiveTitle(EhGalleriesEntity gallery) {
        String original = normalizeTitle(gallery.getOriginalTitle());
        return original.isBlank() ? normalizeTitle(gallery.getTitle()) : original;
    }

    /**
     * 只提取指定分类中的有效标签，供作者、原作等不同信号分别比较。
     */
    private static Set<String> tagsInNamespaces(EhGalleriesEntity gallery, Set<String> namespaces) {
        if (gallery == null || gallery.getTags() == null) return Set.of();
        Set<String> result = new HashSet<>();
        for (String raw : gallery.getTags()) {
            String normalized = normalizeTag(raw);
            if (!normalized.isBlank() && namespaces.contains(namespace(normalized))) {
                result.add(normalized);
            }
        }
        return result;
    }

    private static int namespaceOverlapScore(EhGalleriesEntity left, EhGalleriesEntity right,
                                             String namespace, int overlapPoints, int conflictPoints,
                                             List<String> reasons, String label) {
        Set<String> leftTags = tagsInNamespaces(left, Set.of(namespace));
        Set<String> rightTags = tagsInNamespaces(right, Set.of(namespace));
        if (leftTags.isEmpty() || rightTags.isEmpty()) return 0;
        if (intersectionSize(leftTags, rightTags) > 0) {
            reasons.add(label + "重合 +" + overlapPoints);
            return overlapPoints;
        }
        reasons.add(label + "冲突 " + conflictPoints);
        return conflictPoints;
    }

    private static String namespace(String tag) {
        int separator = tag.indexOf(':');
        return separator > 0 ? tag.substring(0, separator) : "";
    }

    private static int intersectionSize(Set<String> left, Set<String> right) {
        int count = 0;
        for (String item : left) if (right.contains(item)) count++;
        return count;
    }

    private static double jaccard(Set<String> left, Set<String> right) {
        int intersection = intersectionSize(left, right);
        int union = left.size() + right.size() - intersection;
        return union == 0 ? 0D : intersection * 1D / union;
    }

    /**
     * 把标题的共同字符与长度关系换算为相似分数，供近似标题的加分判断使用。
     */
    private static double titleSimilarity(String left, String right) {
        if (left == null || right == null || left.isBlank() || right.isBlank()) return 0D;
        if (left.equals(right)) return 1D;
        int[] previous = new int[right.length() + 1];
        int[] current = new int[right.length() + 1];
        for (int j = 0; j <= right.length(); j++) previous[j] = j;
        for (int i = 1; i <= left.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= right.length(); j++) {
                int substitution = previous[j - 1] + (left.charAt(i - 1) == right.charAt(j - 1) ? 0 : 1);
                current[j] = Math.min(Math.min(previous[j] + 1, current[j - 1] + 1), substitution);
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return 1D - previous[right.length()] * 1D / Math.max(left.length(), right.length());
    }

    private static String firstCodePoints(String value, int maxCodePoints) {
        int end = value.offsetByCodePoints(0, Math.min(value.codePointCount(0, value.length()), maxCodePoints));
        return value.substring(0, end);
    }

    /** 提取标题编号，补上会被普通标题清理去掉的括号内明确章节号。 */
    private static Set<String> titleNumbers(EhGalleriesEntity gallery, String normalizedTitle) {
        Set<String> numbers = new HashSet<>();
        Matcher ordinary = TITLE_NUMBER.matcher(normalizedTitle);
        while (ordinary.find()) numbers.add(ordinary.group().replaceFirst("^0+(?!$)", ""));
        String raw = gallery.getOriginalTitle();
        if (raw == null || raw.isBlank()) raw = gallery.getTitle();
        if (raw != null) {
            Matcher explicit = EXPLICIT_CHAPTER_NUMBER.matcher(Normalizer.normalize(raw, Normalizer.Form.NFKC));
            while (explicit.find()) numbers.add(explicit.group(1).replaceFirst("^0+(?!$)", ""));
        }
        return numbers;
    }

    /** 页数至少相差一倍时暂缓自动合并，避免把章节单篇当作完整合集的重复版本。 */
    private static boolean hasLargePageDifference(EhGalleriesEntity left, EhGalleriesEntity right) {
        return left.getPageCount() != null && left.getPageCount() > 0
                && right.getPageCount() != null && right.getPageCount() > 0
                && Math.min(left.getPageCount(), right.getPageCount()) * 2L
                <= Math.max(left.getPageCount(), right.getPageCount());
    }

    /**
     * 统一字符形式、大小写和无关标记，让同一标题的不同展示写法可以比较。
     */
    private static String normalizeTitle(String title) {
        if (title == null || title.isBlank()) {
            return "";
        }
        String normalized = Normalizer.normalize(title, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT);
        normalized = BRACKETED_SEGMENT.matcher(normalized).replaceAll(" ");
        normalized = TRANSLATION_MARKER.matcher(normalized).replaceAll(" ");
        return NON_IDENTITY_CHARACTER.matcher(normalized).replaceAll("");
    }

    /**
     * 把稳定的身份文本压缩成固定长度摘要，便于数据库存储与候选查找。
     */
    private static String sha256(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(hash.length * 2);
            for (byte item : hash) {
                result.append(String.format("%02x", item));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("当前 JRE 不支持 SHA-256", exception);
        }
    }

    private static double valueOrZero(Double value) {
        return value == null ? 0D : value;
    }

    private static int intOrZero(Integer value) {
        return value == null ? 0 : value;
    }

    /**
     * 画廊的作品身份计算结果。
     *
     * @param key              严格作品键，由标题与作者/社团标签生成
     * @param candidateKey     候选召回键，仅用于缩小比较范围，相同不代表同作品
     * @param confidence       身份可信度（0-100）
     * @param algorithmVersion 生成该身份时使用的算法版本
     */
    public record Identity(String key, String candidateKey, int confidence, int algorithmVersion) {
    }

    /**
     * 两本画廊的同作品评分结果。
     *
     * @param score  综合分数（0-100）
     * @param reason 加减分原因说明
     */
    public record MatchResult(int score, String reason) {
    }
}
