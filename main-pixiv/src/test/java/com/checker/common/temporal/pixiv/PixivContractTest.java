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
