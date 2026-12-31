package com.checker.web.ai;

import com.checker.dao.catalog.EhGalleriesMapper;
import com.checker.service.content.*;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ComicControllerCompatibilityTest {
    /** 六组接口同时注册，确保固定路径、画廊路径及继承的异常处理可以并存。 */
    @Test void routesJobsAndPagesAndRetainsConflictResponse() throws Exception {
        var tasks = mock(ComicTaskQueries.class);
        var pages = mock(ComicPages.class);
        var benchmarks = mock(ComicBenchmarks.class);
        var mvc = MockMvcBuilders.standaloneSetup(
                new ComicAnalysisController(pages, mock(ComicArchive.class), mock(EhGalleriesMapper.class), tasks),
                new ComicJobController(mock(ComicQueue.class), tasks),
                new ComicMetadataController(mock(ComicProfiles.class), mock(ComicMetadata.class)),
                new ComicPromptController(mock(ComicPromptService.class)),
                new ComicModelController(benchmarks, mock(ComicEvidence.class), tasks),
                new ComicBenchmarkController(benchmarks, tasks)).build();
        when(tasks.list(2, 42L)).thenReturn(List.of(Map.of("gid", 42L)));
        when(pages.overview(42L, "old")).thenThrow(new IllegalArgumentException("记录已变化"));

        mvc.perform(get("/api/comic-content/jobs?page=2&gid=42"))
                .andExpect(status().isOk())
                .andExpect(handler().handlerType(ComicJobController.class))
                .andExpect(jsonPath("$.data[0].gid").value(42));
        mvc.perform(get("/api/comic-content/42/runs/old"))
                .andExpect(status().isOk())
                .andExpect(handler().handlerType(ComicAnalysisController.class))
                .andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.msg").value("记录已变化"));
        mvc.perform(get("/api/comic-content/42/preview/0")).andExpect(status().isNotFound());
        verify(tasks, never()).hasPage(anyLong(), anyInt());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    @Test void anonymousCallsCannotChangeModelsOrPromptsOrStartBenchmarks() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(MethodSecurity.class, ComicModelController.class, ComicPromptController.class,
                    ComicBenchmarkController.class);
            context.registerBean(ComicTaskQueries.class, () -> mock(ComicTaskQueries.class));
            context.registerBean(ComicBenchmarks.class, () -> mock(ComicBenchmarks.class));
            context.registerBean(ComicEvidence.class, () -> mock(ComicEvidence.class));
            context.registerBean(ComicPromptService.class, () -> mock(ComicPromptService.class));
            context.refresh();
            assertThrows(AuthenticationCredentialsNotFoundException.class,
                    () -> context.getBean(ComicModelController.class).configure(null));
            assertThrows(AuthenticationCredentialsNotFoundException.class,
                    () -> context.getBean(ComicPromptController.class).activatePrompt(1));
            assertThrows(AuthenticationCredentialsNotFoundException.class,
                    () -> context.getBean(ComicBenchmarkController.class).benchmark(null));
        }
    }
}
