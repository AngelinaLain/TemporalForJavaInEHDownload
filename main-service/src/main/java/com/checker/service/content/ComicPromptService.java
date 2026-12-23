package com.checker.service.content;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

/**
 * 漫画正文提示词版本：一个版本包含画面、分镜、分段和最终摘要四条任务提示词。
 * 版本不可覆盖，任务提交时固定版本号，修改提示词只能创建新版本。
 */
@Service
@RequiredArgsConstructor
public class ComicPromptService {
    public static final int MAX_PROMPT_LENGTH = 8000;
    public static final int MAX_NOTE_LENGTH = 200;
    private static final String DEFAULT_NOTE = "系统内置默认提示词";
    private static final String DEFAULT_VISION = "描述画面中可见的场景、人物、动作、事件和不确定项，使用指定输出语言。";
    private static final String DEFAULT_LAYOUT = "按给定阅读方向依次列出分镜 panel、气泡 bubble 和旁白 narration，关联 panelId。";
    private static final String DEFAULT_SEGMENT = "概括本段事件，保留人物与因果。";
    private static final String DEFAULT_FINAL = "生成约150字中文无剧透简介 summary，完整剧情单独放入 plot。";
    private static final String COLUMNS = "version, vision_prompt, layout_prompt, segment_prompt, final_prompt, note, active, created_at";

    private final JdbcTemplate db;

    /** 对外展示的提示词版本，version 是任务固定和页面切换使用的编号。 */
    public record PromptSet(int version, String vision, String layout, String segment, String finalPrompt,
                            String note, boolean active, String createdAt) { }

    /** 新建版本请求；activate 为空时默认设为当前版本。 */
    public record PromptRequest(String vision, String layout, String segment, String finalPrompt,
                                String note, Boolean activate) { }

    /** 内置默认提示词，用于“恢复默认”和首次播种 v1。 */
    public record Defaults(String vision, String layout, String segment, String finalPrompt) { }

    /** 版本列表和当前版本，供管理页与内容页共用。 */
    public record Overview(int active, List<PromptSet> versions, Defaults defaults) { }

    private record Values(String vision, String layout, String segment, String finalPrompt, String note) { }

    /** 提示词版本不可变；创建即新增，只有活动版本标记可以切换。 */
    @Transactional
    public PromptSet create(PromptRequest request) {
        Values values = validate(request);
        ensureDefault();
        Integer latest = db.queryForObject("SELECT COALESCE(MAX(version),0) FROM eh_comic_prompt_versions", Integer.class);
        int version = (latest == null ? 0 : latest) + 1;
        try {
            db.update("""
                INSERT INTO eh_comic_prompt_versions
                    (version, vision_prompt, layout_prompt, segment_prompt, final_prompt, note, active)
                VALUES (?,?,?,?,?,?,0)
                """, version, values.vision(), values.layout(), values.segment(), values.finalPrompt(), values.note());
        } catch (DuplicateKeyException race) {
            throw new IllegalStateException("提示词版本创建冲突，请重试");
        }
        if (request.activate() == null || request.activate()) activateInternal(version);
        return require(version);
    }

    /** 切换新任务默认使用的提示词版本；已有任务仍使用自己的版本号。 */
    @Transactional
    public PromptSet activate(int version) {
        ensureDefault();
        require(version);
        activateInternal(version);
        return require(version);
    }

    /** 读取某一版本，执行任务前用它拿到固定提示词文本。 */
    public PromptSet require(int version) {
        ensureDefault();
        List<PromptSet> rows = db.query("SELECT " + COLUMNS
                + " FROM eh_comic_prompt_versions WHERE version=?", this::map, version);
        if (rows.isEmpty()) throw new IllegalArgumentException("提示词版本不存在");
        return rows.get(0);
    }

    /** 当前默认版本；新任务未显式选择版本时使用它。 */
    public PromptSet active() {
        ensureDefault();
        List<PromptSet> rows = db.query("SELECT " + COLUMNS
                + " FROM eh_comic_prompt_versions WHERE active=1 ORDER BY version DESC LIMIT 1", this::map);
        if (rows.isEmpty()) throw new IllegalStateException("未配置漫画正文提示词");
        return rows.get(0);
    }

    /** 返回全部版本、当前版本和内置默认文本。 */
    public Overview overview() {
        ensureDefault();
        List<PromptSet> versions = db.query("SELECT " + COLUMNS
                + " FROM eh_comic_prompt_versions ORDER BY version DESC", this::map);
        return new Overview(active().version(), versions, defaults());
    }

    public static Defaults defaults() {
        return new Defaults(DEFAULT_VISION, DEFAULT_LAYOUT, DEFAULT_SEGMENT, DEFAULT_FINAL);
    }

    private void activateInternal(int version) {
        // 一条更新同时归零其他版本，并发切换时最后一个提交生效。
        db.update("UPDATE eh_comic_prompt_versions SET active=(version=?)", version);
    }

    /** 首次访问时播种与旧硬编码一致的 v1，并修复没有活动版本的异常状态。 */
    private void ensureDefault() {
        Integer count = db.queryForObject("SELECT COUNT(*) FROM eh_comic_prompt_versions", Integer.class);
        if (count == null || count == 0) {
            try {
                db.update("""
                    INSERT INTO eh_comic_prompt_versions
                        (version, vision_prompt, layout_prompt, segment_prompt, final_prompt, note, active)
                    VALUES (1,?,?,?,?,?,1)
                    """, DEFAULT_VISION, DEFAULT_LAYOUT, DEFAULT_SEGMENT, DEFAULT_FINAL, DEFAULT_NOTE);
            } catch (DuplicateKeyException race) {
                // 另一个请求已完成播种，保持已有版本不变。
            }
            return;
        }
        Integer active = db.queryForObject("SELECT COUNT(*) FROM eh_comic_prompt_versions WHERE active=1", Integer.class);
        if (active == null || active == 0) {
            Integer latest = db.queryForObject(
                    "SELECT version FROM eh_comic_prompt_versions ORDER BY version DESC LIMIT 1", Integer.class);
            if (latest != null) activateInternal(latest);
        }
    }

    private PromptSet map(ResultSet rs, int rowNum) throws SQLException {
        return new PromptSet(rs.getInt("version"), rs.getString("vision_prompt"), rs.getString("layout_prompt"),
                rs.getString("segment_prompt"), rs.getString("final_prompt"), rs.getString("note"),
                rs.getBoolean("active"), rs.getString("created_at"));
    }

    private static Values validate(PromptRequest request) {
        if (request == null) throw new IllegalArgumentException("提示词内容不能为空");
        String vision = required(request.vision(), "画面描述提示词");
        String layout = required(request.layout(), "分镜提示词");
        String segment = required(request.segment(), "分段摘要提示词");
        String finalPrompt = required(request.finalPrompt(), "最终简介提示词");
        String note = request.note() == null ? null : request.note().trim();
        if (note != null && note.isEmpty()) note = null;
        if (note != null && note.length() > MAX_NOTE_LENGTH) {
            throw new IllegalArgumentException("版本说明不能超过 " + MAX_NOTE_LENGTH + " 字符");
        }
        return new Values(vision, layout, segment, finalPrompt, note);
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(label + "不能为空");
        String trimmed = value.trim();
        if (trimmed.length() > MAX_PROMPT_LENGTH) {
            throw new IllegalArgumentException(label + "不能超过 " + MAX_PROMPT_LENGTH + " 字符");
        }
        return trimmed;
    }
}
