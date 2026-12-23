package com.checker.service.content;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ComicPromptVersionTest {
    private static ComicPromptService.PromptSet promptSet(int version) {
        return new ComicPromptService.PromptSet(version, "vision", "layout", "segment", "final", null, version == 4, null);
    }

    @Test
    void defaultsMatchImageAiFallbacks() {
        var defaults = ComicPromptService.defaults();
        assertEquals("描述画面中可见的场景、人物、动作、事件和不确定项，使用指定输出语言。", defaults.vision());
        assertEquals("按给定阅读方向依次列出分镜 panel、气泡 bubble 和旁白 narration，关联 panelId。", defaults.layout());
        assertEquals("概括本段事件，保留人物与因果。", defaults.segment());
        assertEquals("生成约150字中文无剧透简介 summary，完整剧情单独放入 plot。", defaults.finalPrompt());
    }

    @Test
    void rejectsInvalidPromptVersions() {
        var service = new ComicPromptService(mock(JdbcTemplate.class));
        assertThrows(IllegalArgumentException.class, () -> service.create(null));
        assertThrows(IllegalArgumentException.class, () -> service.create(
                new ComicPromptService.PromptRequest(" ", "layout", "segment", "final", null, true)));
        assertThrows(IllegalArgumentException.class, () -> service.create(
                new ComicPromptService.PromptRequest("vision", "layout", "segment", "final", "x".repeat(201), true)));
        assertThrows(IllegalArgumentException.class, () -> service.create(
                new ComicPromptService.PromptRequest("x".repeat(8001), "layout", "segment", "final", null, true)));
    }

    @Test
    void queueUsesActiveVersionWhenNotSelected() {
        var db = mock(JdbcTemplate.class);
        var prompts = mock(ComicPromptService.class);
        when(prompts.active()).thenReturn(promptSet(4));
        when(db.update(anyString(), any(Object[].class))).thenReturn(1);

        var queue = new ComicQueue(db, null, prompts);
        queue.submit(42L, "FAST", "auto", "rtl", false);

        var args = ArgumentCaptor.forClass(Object[].class);
        verify(db).update(anyString(), args.capture());
        assertEquals("4", args.getValue()[4]);
        verify(prompts, never()).require(4);
    }

    @Test
    void queueUsesRequestedVersion() {
        var db = mock(JdbcTemplate.class);
        var prompts = mock(ComicPromptService.class);
        when(prompts.require(7)).thenReturn(promptSet(7));
        when(db.update(anyString(), any(Object[].class))).thenReturn(1);

        var queue = new ComicQueue(db, null, prompts);
        queue.submit(42L, "FAST", "auto", "rtl", false, 7);

        var args = ArgumentCaptor.forClass(Object[].class);
        verify(db).update(anyString(), args.capture());
        assertEquals("7", args.getValue()[4]);
        verify(prompts, never()).active();
    }

    @Test
    void queueRejectsUnknownVersionBeforeWriting() {
        var db = mock(JdbcTemplate.class);
        var prompts = mock(ComicPromptService.class);
        when(prompts.require(999)).thenThrow(new IllegalArgumentException("提示词版本不存在"));

        var queue = new ComicQueue(db, null, prompts);
        assertThrows(IllegalArgumentException.class,
                () -> queue.submit(42L, "FAST", "auto", "rtl", false, 999));
        assertThrows(IllegalArgumentException.class,
                () -> queue.submit(42L, "FAST", "auto", "rtl", false, 0));
        verify(db, never()).update(anyString(), any(Object[].class));
    }
}
