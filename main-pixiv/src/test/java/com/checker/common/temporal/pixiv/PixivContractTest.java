package com.checker.common.temporal.pixiv;

import com.checker.manager.account.PixivTokenCipher;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.temporal.common.metadata.POJOActivityInterfaceMetadata;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PixivContractTest {
    @Test
    void snakeCasePayloadsMatchPythonWorker() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        var request = new PixivCrawlActivity.SearchRequest("cat", "partial_match_for_tags", "date_desc", 0,
                java.util.List.of("tag-one", "tag-two"), "7", "author", "secret");
        String json = mapper.writeValueAsString(request);
        assertTrue(json.contains("\"refresh_token\":\"secret\""));
        assertTrue(json.contains("\"search_target\":\"partial_match_for_tags\""));
        var result = mapper.readValue("{\"has_next\":true,\"next_offset\":30,\"novels\":[]}",
                PixivCrawlActivity.SearchResult.class);
        assertEquals(30, result.nextOffset());
        var activities = POJOActivityInterfaceMetadata.newInstance(PixivCrawlActivity.class).getMethodsMetadata();
        assertTrue(activities.stream().anyMatch(method -> PixivTasks.LOOKUP_NOVEL.equals(method.getActivityTypeName())));
    }

    @Test
    void seriesDetailsAndFilterOptionsSurviveTheWorkerContract() throws Exception {
        var mapper = new ObjectMapper();
        var chapter = mapper.readValue("""
            {"novel_id":11,"series_order":3,"title":"A","author_name":"B","tags":["旅"],
             "details":{"translations":{"旅":"旅行"},"bookmark_count":77,"text_length":320}}
            """, PixivCrawlActivity.Chapter.class);
        assertEquals("旅行", chapter.details().translations().get("旅"));
        assertEquals(77, chapter.details().bookmarkCount());
        assertEquals("B", chapter.authorName());
        var options = new PixivCrawlActivity.SearchOptions(true, java.util.List.of(" a ", "a"), 1, 12, 3, "series");
        var query = new PixivCrawlActivity.SearchRequest("cat","keyword","date_desc",0,
                java.util.List.of(),"","","token",options.checked());
        var node = mapper.readTree(mapper.writeValueAsString(query)).path("options");
        assertTrue(node.path("anyTag").asBoolean());
        assertEquals(1,node.path("excludeTags").size());
        assertThrows(IllegalArgumentException.class, () ->
                new PixivCrawlActivity.SearchOptions(false,null,12,3,null,null).checked());
    }

    @Test
    void tokensAreAuthenticatedAndUseRandomNonces() {
        PixivTokenCipher cipher = new PixivTokenCipher("a-test-master-key-which-is-long-enough");
        String first = cipher.encrypt("token-value");
        String second = cipher.encrypt("token-value");
        assertNotEquals(first, second);
        assertEquals("token-value", cipher.decrypt(first));
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(first.substring(1)));
    }

    @Test
    void alertsUseExistingNotificationActivityType() {
        var methods = POJOActivityInterfaceMetadata.newInstance(PixivAlertActivity.class).getMethodsMetadata();
        assertEquals(1, methods.size());
        assertEquals("SendEmailAlert", methods.get(0).getActivityTypeName());
    }
}
