package com.checker.temporal.pixiv;

import com.checker.manager.account.PixivTokenCipher;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PixivContractTest {
    @Test
    void snakeCasePayloadsMatchPythonWorker() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        var request = new PixivCrawlActivity.SearchRequest("cat", "partial_match_for_tags", "date_desc", 0, "secret");
        String json = mapper.writeValueAsString(request);
        assertTrue(json.contains("\"refresh_token\":\"secret\""));
        assertTrue(json.contains("\"search_target\":\"partial_match_for_tags\""));
        var result = mapper.readValue("{\"has_next\":true,\"next_offset\":30,\"novels\":[]}",
                PixivCrawlActivity.SearchResult.class);
        assertEquals(30, result.nextOffset());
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
}
