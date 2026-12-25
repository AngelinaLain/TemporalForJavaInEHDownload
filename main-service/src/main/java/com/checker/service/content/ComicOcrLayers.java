package com.checker.service.content;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** Separate narrative text from page-local annotations without deleting OCR or hiding pixels. */
final class ComicOcrLayers {
    private static final Pattern COUNT=Pattern.compile("one|two|three|four|five|six|seven|eight|一|二|三|四|五|六|七|八");
    private static final Pattern SOUND=Pattern.compile("ふう|ふぅ|はぁ|ハァ|ドキ|ドン|ガタ|ゴゴゴ|ハア");
    private static final Set<String> AUX=Set.of("rhythm","sound","filtered");
    private static String token(JsonNode b) {
        return Normalizer.normalize(b.path("text").asText(""),Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT).strip().replaceAll("[!！。…♪~～]+$","");
    }

    static void classify(ObjectNode page) {
        Map<String,Integer> counts=new HashMap<>();
        for(var b:page.path("blocks")) {
            String t=token(b);
            if(b.path("accepted").asBoolean() && !b.path("manual").asBoolean() && COUNT.matcher(t).matches())
                counts.merge(t,1,Integer::sum);
        }
        boolean beats=counts.size()>=3 && counts.values().stream().anyMatch(n->n>1);
        var distribution=page.putObject("ocrLayers");
        for(var node:page.path("blocks")) {
            if(!(node instanceof ObjectNode b)) continue;
            String t=token(b), kind=b.path("kind").asText("");
            boolean bubble="bubble".equals(kind) || !b.path("bubbleId").asText("").isBlank();
            String layer;
            if(!b.path("accepted").asBoolean() || b.path("text").asText("").isBlank()) layer="filtered";
            else if(b.path("manual").asBoolean()) layer="manual";
            else if(beats && counts.containsKey(t)) layer="rhythm";
            else if("sfx".equals(kind) || (!bubble && SOUND.matcher(t).matches())) layer="sound";
            else if(b.path("review").asBoolean()) layer="uncertain";
            else if(bubble) layer="dialogue";
            else if("narration".equals(kind) || ComicPagePolicy.prose(t)) layer="narration";
            else layer="unplaced";
            b.put("semanticLayer",layer);
            distribution.put(layer,distribution.path(layer).asInt()+1);
        }
    }

    static boolean auxiliary(JsonNode b) {
        return AUX.contains(b.path("semanticLayer").asText(""));
    }

    static String lines(JsonNode page) {
        List<String> primary=new ArrayList<>(), secondary=new ArrayList<>();
        String previous="";
        for(var b:page.path("blocks")) {
            String layer=b.path("semanticLayer").asText("");
            if(!b.path("accepted").asBoolean() || auxiliary(b)) continue;
            String text=b.path("text").asText("").strip();
            if(text.isBlank()) continue;
            String bubble=b.path("bubbleId").asText("");
            String key=layer+"/"+b.path("panelId").asText("")+"/"+bubble;
            boolean side="unplaced".equals(layer) || "uncertain".equals(layer);
            var lines=side?secondary:primary;
            if(!bubble.isBlank() && key.equals(previous)) {
                int i=lines.size()-1;
                String last=lines.get(i);
                lines.set(i,last+(last.matches(".*[a-zA-Z0-9]$") && text.matches("^[a-zA-Z0-9].*")?" ":"")+text);
            } else {
                String name=switch(layer) {
                    case "dialogue" -> "对白";
                    case "narration" -> "旁白";
                    case "uncertain" -> "存疑";
                    case "unplaced" -> "框外参考";
                    default -> "人工修订";
                };
                lines.add(name+"："+text);
            }
            previous=key;
        }
        primary.addAll(secondary);
        return String.join("\n",primary);
    }
}
