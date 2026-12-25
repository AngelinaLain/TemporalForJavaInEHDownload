package com.checker.service.content;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ComicComparisonTest {
    final ObjectMapper json=new ObjectMapper();

    @Test void sampleExcludesUncertainLinesAndDescriptors() {
        var service=new ComicComparison(null,null,json);
        String text=service.segment("旁白：小林走进车站。\n存疑：无关\n框外参考：宣传",
                "{\"scene\":\"车站\",\"events\":[\"等待列车\"],\"actors\":[{\"signature\":\"secret\"}]}");
        assertEquals("旁白：小林走进车站。\n画面：车站。等待列车",text);
        assertThrows(IllegalArgumentException.class,()->service.run(new ComicComparison.Request(1,1,"../file",null,null)));
    }

    @Test void reportRequiresJudgeAndDistinguishesSelfReview() {
        var sample=List.of(new ComicEvidence.Part(List.of(2),"小林走进车站。"));
        var story=json.createObjectNode().put("summary","小林走进车站。").put("plot","小林走进车站。")
                .put("detailedSummary","小林走进车站。");
        ObjectNode row=json.createObjectNode().put("modelVersion","trial").put("judge","trial");
        ComicComparison.metrics(row,story,sample);
        assertFalse(row.path("metrics").has("score"));
        assertTrue(row.at("/metrics/selfReview").asBoolean());
        row.putObject("audit").put("facts","supported").put("cast","supported");
        row.put("judge","independent");
        ComicComparison.metrics(row,story,sample);
        assertEquals(90,row.at("/metrics/score").asInt());
        assertEquals(100,row.at("/metrics/repeatPercent").asInt());
        assertFalse(row.at("/metrics/selfReview").asBoolean());
        row.put("possibleRefusal",true);
        ComicComparison.metrics(row,story,sample);
        assertFalse(row.path("metrics").has("score"));
    }
}
