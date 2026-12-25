package com.checker.web.embedding;

import com.checker.service.embedding.ImageAiClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.MultiValueMap;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ComicContentControllerTest {
    @Test
    void runtimeSettingsUseFixedInternalRoutes() throws Exception {
        var client=mock(ImageAiClient.class);
        var data=new ObjectMapper().createObjectNode().put("revision","rev");
        data.putObject("config").putObject("cosmo").put("device","gpu");
        when(client.comic("content/runtime",null)).thenReturn(data);
        when(client.comic("content/runtime/apply",data)).thenReturn(data);
        var controller=new ComicContentController(client);
        assertEquals(data,controller.runtimeSettings());
        assertEquals(data,controller.updateRuntime(data));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,()->controller.updateRuntime(data.get("config")));
        verify(client).comic("content/runtime/apply",data);
    }

    @Test
    void forwardsSemanticBatchAndRejectsEmptyInput() throws Exception {
        var client=mock(ImageAiClient.class);
        var mvc=MockMvcBuilders.standaloneSetup(new ComicContentController(client)).build();
        var json=new ObjectMapper();
        var body=json.valueToTree(Map.of("items",List.of(Map.of("id","theme","text","旅行"))));
        when(client.comic("embedding/semantic",body)).thenReturn(json.valueToTree(Map.of("dimension",1024)));
        mvc.perform(post("/api/ai/embedding/content/semantic").contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isBadRequest());
        verifyNoInteractions(client);
        mvc.perform(post("/api/ai/embedding/content/semantic").contentType(MediaType.APPLICATION_JSON)
                .content(body.toString())).andExpect(status().isOk()).andExpect(jsonPath("$.dimension").value(1024));
        verify(client).comic("embedding/semantic",body);
    }

    @Test
    void routesPageRoleReviewToLocalVision() throws Exception {
        var imageAi = mock(ImageAiClient.class);
        var mvc = MockMvcBuilders.standaloneSetup(new ComicContentController(imageAi)).build();
        mvc.perform(multipart("/api/ai/embedding/content/page")
                        .file(new MockMultipartFile("image","page.jpg","image/jpeg",new byte[]{1}))
                        .param("kind","role").param("pageNumber","2").param("language","zh").param("direction","rtl"))
                .andExpect(status().isOk());
        verify(imageAi).comic(eq("vision/page-role"),any());
        mvc.perform(multipart("/api/ai/embedding/content/page")
                        .file(new MockMultipartFile("image","page.jpg","image/jpeg",new byte[]{1}))
                        .param("kind","scene").param("pageNumber","2").param("language","zh").param("direction","rtl"))
                .andExpect(status().isOk());
        verify(imageAi).comic(eq("vision/scene"),any());
    }

    @Test
    void forwardsCustomPagePrompt() throws Exception {
        var imageAi = mock(ImageAiClient.class);
        var json = new ObjectMapper();
        when(imageAi.comic(eq("vision/describe"), any())).thenReturn(json.readTree("{\"events\":[\"相遇\"]}"));
        var mvc = MockMvcBuilders.standaloneSetup(new ComicContentController(imageAi)).build();
        var image = new MockMultipartFile("image", "page.jpg", "image/jpeg", new byte[]{1});
        mvc.perform(multipart("/api/ai/embedding/content/page").file(image)
                        .param("kind", "vision").param("pageNumber", "3")
                        .param("language", "auto").param("direction", "rtl")
                        .param("context", "前文").param("prompt", "只描述主要人物"))
                .andExpect(status().isOk());

        var body = ArgumentCaptor.forClass(Object.class);
        verify(imageAi).comic(eq("vision/describe"), body.capture());
        @SuppressWarnings("unchecked")
        MultiValueMap<String, Object> form = (MultiValueMap<String, Object>) body.getValue();
        assertEquals("只描述主要人物", form.getFirst("prompt"));
        assertEquals("3", form.getFirst("pageNumber"));
    }

    @Test
    void workerSendsBoundedMultipartWithoutForwardingTokenOnRedirect() throws Exception {
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var redirects=new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/info",exchange->{
            exchange.getResponseHeaders().add("Location","/unexpected");
            exchange.sendResponseHeaders(302,-1);
            exchange.close();
        });
        server.createContext("/unexpected",exchange->{
            redirects.incrementAndGet();
            exchange.sendResponseHeaders(400,-1);
            exchange.close();
        });
        server.createContext("/page/analyze",exchange->{
            var headers=exchange.getRequestHeaders();
            byte[] body=exchange.getRequestBody().readAllBytes();
            boolean valid="test".equals(headers.getFirst("X-AI-Internal-Token"))
                    && String.valueOf(body.length).equals(headers.getFirst("Content-Length"))
                    && headers.getFirst("Content-Type").startsWith("multipart/form-data;")
                    && new String(body,java.nio.charset.StandardCharsets.UTF_8).contains("mixed");
            exchange.getResponseHeaders().set("Content-Type","application/json");
            byte[] result="{\"pageNumber\":1}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(valid ? 200 : 400,result.length);
            exchange.getResponseBody().write(result);
            exchange.close();
        });
        server.start();
        try {
            String base="http://127.0.0.1:"+server.getAddress().getPort()+"/";
            var form=new org.springframework.util.LinkedMultiValueMap<String,Object>();
            form.add("image",new org.springframework.core.io.ByteArrayResource(new byte[]{1,2,3}));
            form.add("orientation","mixed");
            assertEquals(1,ComicContentController.exchangeWorker(base,"test",form).path("pageNumber").asInt());
            ComicContentController.exchangeWorker(base,"test",null);
            assertEquals(0,redirects.get());
        } finally { server.stop(0); }
    }

    @Test
    void forwardsSummaryPrompt() throws Exception {
        var imageAi = mock(ImageAiClient.class);
        var json = new ObjectMapper();
        when(imageAi.comic(eq("content/summarize"), any())).thenReturn(json.readTree("{\"summary\":\"重逢\"}"));
        var mvc = MockMvcBuilders.standaloneSetup(new ComicContentController(imageAi)).build();
        mvc.perform(post("/api/ai/embedding/content/summary")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"segments\":[{\"pages\":[1],\"text\":\"相遇\"}],\"prompt\":\"自定义简介\",\"promptVersion\":\"4\"}"))
                .andExpect(status().isOk());

        var body = ArgumentCaptor.forClass(Object.class);
        verify(imageAi).comic(eq("content/summarize"), body.capture());
        var sent = (JsonNode) body.getValue();
        assertEquals("自定义简介", sent.path("prompt").asText());
        assertEquals("4", sent.path("promptVersion").asText());
    }

    @Test
    void rejectsOversizedPagePrompt() throws Exception {
        var imageAi = mock(ImageAiClient.class);
        var mvc = MockMvcBuilders.standaloneSetup(new ComicContentController(imageAi)).build();
        var image = new MockMultipartFile("image", "page.jpg", "image/jpeg", new byte[]{1});
        mvc.perform(multipart("/api/ai/embedding/content/page").file(image)
                        .param("kind", "vision").param("pageNumber", "3")
                        .param("language", "auto").param("direction", "rtl")
                        .param("prompt", "x".repeat(8001)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("prompt 不能超过 8000 字符"));
        verifyNoInteractions(imageAi);
    }

    @Test
    void rejectsNonArraySummarySegments() throws Exception {
        var imageAi = mock(ImageAiClient.class);
        var mvc = MockMvcBuilders.standaloneSetup(new ComicContentController(imageAi)).build();
        mvc.perform(post("/api/ai/embedding/content/summary")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("segments 必须是数组"));
        verifyNoInteractions(imageAi);
    }

    @Test
    void rejectsOversizedSummaryPrompt() throws Exception {
        var imageAi = mock(ImageAiClient.class);
        var json = new ObjectMapper();
        var body = json.writeValueAsString(Map.of(
                "segments", List.of(Map.of("pages", List.of(1), "text", "相遇")),
                "prompt", "x".repeat(8001)));
        var mvc = MockMvcBuilders.standaloneSetup(new ComicContentController(imageAi)).build();
        mvc.perform(post("/api/ai/embedding/content/summary")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("prompt 不能超过 8000 字符"));
        verifyNoInteractions(imageAi);
    }
}
