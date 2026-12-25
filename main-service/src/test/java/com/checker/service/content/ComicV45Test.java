package com.checker.service.content;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ComicV45Test {
    final ObjectMapper json=new ObjectMapper();

    private ComicEvidence verifier() {
        var ai=mock(ComicEvidence.class);
        when(ai.checkClaims(anyList())).thenAnswer(inv->{
            JsonNode items=json.valueToTree(inv.getArgument(0,Object.class));
            var result=json.createObjectNode().put("version","claims-1").put("modelVersion","local");
            for(var i:items) {
                String text=i.path("claim").asText();
                result.withArray("checks").addObject().put("id",i.path("id").asInt()).put("page",i.path("page").asInt())
                        .put("verdict",text.contains("飞机")?"contradicted":"supported")
                        .put("quote",i.path("kind").asText().equals("location")?text:"车站");
            }
            return result;
        });
        return ai;
    }

    @Test void anonymousActionsSurviveAndConflictsUseOnlyCheckedEvidence() {
        var part=new ComicEvidence.Part(List.of(1),"原文 对白：小林君，到车站了。\n旁白：市内某酒店。\n旁白：黑白色调。\n存疑：我叫小王。");
        var ledger=new ComicLedger(json,verifier(),List.of(part),"local",()->{});
        ledger.enableTracking(Map.of(),Map.of());
        var ch=new ComicV3Test().window(1);
        ((ObjectNode)ch.at("/events/0")).put("action","角色A与角色B抵达车站");
        ch.withArray("facets").addObject().put("page",1).put("kind","setting").put("value","黑白色调");
        var result=ledger.chapter(ch,List.of(part));
        assertTrue(result.text().contains("一人与另一人抵达车站"));
        assertTrue(ch.at("/events/0/anonymous").asBoolean());
        assertFalse(ch.path("facets").toString().contains("黑白色调"));
        var story=json.createObjectNode().put("summary","两人坐飞机去了车站。")
                .put("detailedSummary","小林君抵达火车站。").put("plot","小林君抵达火车站。");
        story.putArray("locations").add("互动场景").add("黑白色调");
        ledger.finish(story);
        assertEquals("一人与另一人抵达车站。",story.path("summary").asText());
        assertTrue(story.path("locations").toString().contains("市内某酒店"));
        assertFalse(story.path("locations").toString().contains("黑白色调"));
        assertTrue(story.path("characters").toString().contains("小林"));
        assertFalse(story.path("characters").toString().contains("小王"));
        assertNotEquals(story.path("detailedSummary"),story.path("plot"));
        var q=json.createObjectNode().put("score",100);
        q.putObject("audit").put("reason","原文支持小林到车站。原文支持小林到车站。");
        ledger.report(q);
        q.put("evidenceAnchors",ledger.anchors(story));
        ComicRevision.assess(story,q,1);
        assertTrue(q.at("/independent/auditEcho").asBoolean());
        assertEquals(1,ComicRevision.anchors(json.createObjectNode().put("summary","小林抵达车站。太阳升起。"),List.of("旁白：小林抵达车站。")));
        assertEquals(1,q.at("/independent/conflicts").asInt());
        assertEquals(1,q.at("/independent/duplicates").asInt());
        assertTrue(q.path("requiresReview").asBoolean());
        var features=new ComicFeatures(json,story);
        features.chapter(1,List.of(1),ch);
        assertFalse(features.finish(json.createArrayNode(),null).path("featureTexts").toString().contains("飞机"));
    }

    private ObjectNode visual(String state,int count) {
        var img=json.createObjectNode();
        for(int i=0;i<count;i++) img.withArray("actors").addObject().put("appearance","黑色短发戴眼镜")
                .put("signature","00ff".repeat(32)).put("state",state);
        return img;
    }

    @Test void visualLinksAreTentativeAndRejectTiesOrDifferentStories() {
        var text=Map.of(1,"对白：小白又名小明。",2,"旁白：结界",3,"对白：到了。",4,"对白：再见。");
        var clues=new ComicClues(text,Map.of(1,visual("坐着",1),2,visual("站立",1),
                3,visual("离开",1),4,visual("站立",2)));
        var story=json.createObjectNode();
        clues.append(story,new TreeSet<>(List.of(0,3)));
        assertEquals(1,story.path("visualTracks").size());
        assertTrue(story.at("/visualTracks/0/tentative").asBoolean());
        assertEquals(2,story.at("/visualTracks/0/observations").size());
        assertEquals("alias",story.at("/changes/0/kind").asText());
        assertEquals("站立",story.at("/changes/1/after").asText());
        assertFalse(story.toString().contains("signature"));
    }

    @Test void rawOcrPastTruncationAndSilentSceneCanSupplyEvidence() {
        var page=new ComicEvidence.Part(List.of(6),"\n画面 {\"events\":[\"有人走进车站\"]}");
        var ledger=new ComicLedger(json,verifier(),List.of(page),"local",()->{});
        ledger.enableTracking(Map.of(6,"旁白："+"云".repeat(905)+"。\n对白：阿青君，出发吧。\n旁白：寒冰魔法。\n框外参考：小周君，早。"),Map.of());
        var ch=new ComicV3Test().window(6);
        ch.putArray("events");
        ledger.chapter(ch,List.of(page));
        assertTrue(ch.path("characters").toString().contains("阿青"));
        assertFalse(ch.path("characters").toString().contains("小周"));
        assertTrue(ch.path("facets").toString().contains("寒冰魔法"));
        assertTrue(ch.at("/events/0/fromScene").asBoolean());
    }

    @Test void noSamePageReplacementLeavesConflictInLogOnly() {
        var s=json.createObjectNode().put("summary","小林飞走。").put("detailedSummary","小林飞走。").put("background","小林飞走。");
        var bad=json.createObjectNode().put("page",2).put("kind","statement").put("claim","小林飞走。").put("verdict","contradicted");
        ComicRevision.repair(s,List.of(bad),List.of());
        assertTrue(s.path("fallback").asBoolean());
        assertFalse(s.path("summary").asText().contains("飞走"));
        assertTrue(s.path("background").asText().isEmpty());
        assertEquals(3,s.path("repairs").size());
        assertFalse(ComicClues.location("两人互动场景"));
        assertTrue(ComicRevision.similarity("小林抵达车站。","小林抵达车站！")>0.95);
    }
}
