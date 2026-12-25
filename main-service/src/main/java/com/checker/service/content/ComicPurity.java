package com.checker.service.content;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** Book-local, reversible filtering on the original page coordinate system. */
final class ComicPurity {
    static final String PAGE_OVERRIDE="@includePage";
    private static final Pattern ADDRESS=Pattern.compile(
        "https?://|www\\.|(?:[a-z0-9-]+\\.)+(?:com|net|cn|org|cc|xyz|top|tv|me)(?![a-z])|[\\w.-]+@[a-z0-9.-]+\\.[a-z]{2,}");
    private static final Pattern PROMO=Pattern.compile(
        "(?:汉化|漢化|字幕|翻译|翻譯)(?:组|組|招募|宣传|宣傳)|(?:招募|招收)(?:翻译|翻譯|校对|嵌字|美工)"+
        "|(?:淘宝|淘寶|天猫|京东)(?:店铺|店鋪|店|链接)|(?:扫码|掃碼|扫二维码|掃二維碼)(?:关注|關注|下载|下載|加入|获取|支持|加群|领)"+
        "|(?:宣传|宣傳|赞助|贊助|推广|推廣)(?:页|頁|信息|链接|广告|廣告|人员|活动)|(?:加|联系|加入)(?:qq群|微信群|电报群)"+
        "|(?:永久|发布|最新)(?:网址|地址|域名|链接)|(?:下载|下載)(?:本|官方)?app|(?:qq|微信|群号)[:号]?\\d{5,}");
    private static final Pattern LABEL=Pattern.compile(
        "(?:广告|廣告|宣传|宣傳|推广|推廣|招募|赞助|贊助|水印|二维码|二維碼|汉化组|漢化組|淘宝店铺)(?:者|人员|内容|页面|商|信息|链接)?[!。:]*");
    private static final Pattern CREDIT=Pattern.compile(
        "^(?:发布|發佈|校对|汉化|翻译|嵌字|赞助|宣传|支付宝|招募|制作组|交流群|淘宝|店铺|公众号|关注|下載|下载|免费|广告|廣告)"+
        "(?:$|[:：]|人员|招募|信息|平台|链接|地址|网址|主页|账号|入口|支持)");
    private final Map<String,Set<Integer>> occurrences=new HashMap<>();

    private static String normalize(String value) {
        return Normalizer.normalize(value,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("(?U)\\s+","");
    }

    private static final Pattern EXTRA=Pattern.compile(
            "(?:招[聘募收]|募集).{0,18}(?:翻[译譯]|校[对對]|嵌字|[汉漢]化|[画畫][师師]|美工)"
            +"|(?:翻[译譯]|嵌字|[汉漢]化|校[对對]).{0,10}(?:招募|招聘|职位|職位|有償|有偿)"
            +"|[图圖]源|[测測][试試]群|淘[宝寶]搜|[汉漢]化[组組]|[画畫][师師]大大"
            +"|^(?:翻[译譯]|嵌字|校[对對]|修[图圖])[:：]|^(?:后记|後記|あとがき)$");
    static boolean supplemental(String value) {
        return promotional(value) || EXTRA.matcher(normalize(value)).find();
    }

    static String narrativeText(String value) {
        var clean=new StringBuilder();
        for(String sentence:value.split("(?<=[。！？!?\\n])"))
            if(!supplemental(sentence)) clean.append(sentence);
        return clean.toString().strip();
    }

    static boolean placeholder(String name) {
        return name.matches("(?iu).*(?:角色|人物|主角|男性|女性|男子|女子|男人|女人|character|person)[\\s_-]*[a-z0-9甲乙丙丁](?![a-z]).*");
    }

    static boolean promotional(String value) {
        String s=normalize(value);
        return ADDRESS.matcher(s).find() || PROMO.matcher(s).find() || LABEL.matcher(s).matches();
    }

    private static boolean outside(JsonNode b) {
        return !"bubble".equals(b.path("kind").asText()) && b.path("bubbleId").asText("").isBlank()
                && !"sfx".equals(b.path("kind").asText());
    }

    private static String marginKey(JsonNode b) {
        if(!outside(b)) return null;
        var box=b.path("box");
        if(box.size()!=4) return null;
        double x=(box.get(0).asDouble()+box.get(2).asDouble())/2;
        double y=(box.get(1).asDouble()+box.get(3).asDouble())/2;
        if(x>.09 && x<.91 && y>.12 && y<.88) return null;
        String text=normalize(b.path("text").asText()).replaceAll("[\\p{P}\\p{S}]","");
        if(text.length()<6 || text.length()>96) return null;
        return Math.round(x*8)+"/"+Math.round(y*8)+"/"+text;
    }

    void scan(JsonNode page) {
        for(var line:page.path("blocks")) {
            String key=marginKey(line);
            if(key!=null) occurrences.computeIfAbsent(key,k->new HashSet<>()).add(page.path("pageNumber").asInt());
        }
    }

    void apply(ObjectNode page, boolean excluded) {
        apply(page,excluded,false);
    }

    void apply(ObjectNode page, boolean excluded, boolean v4) {
        int count=0, promotional=0, hints=0, remaining=0;
        boolean manual=page.path("manualInclude").asBoolean();
        boolean qr=!page.path("qrBoxes").isEmpty();
        for(var b:page.path("blocks")) {
            String s=normalize(b.path("text").asText());
            if(outside(b) && (promotional(s) || CREDIT.matcher(s).find())) hints++;
        }
        for(var node:page.path("blocks")) {
            if(!(node instanceof ObjectNode b)) continue;
            String s=normalize(b.path("text").asText());
            if(b.path("manual").asBoolean()) {
                if(!s.isBlank()) manual=true;
                continue;
            }
            if(s.isBlank()) continue;
            String key=marginKey(b);
            String reason=null;
            if(ADDRESS.matcher(s).find()) reason="网址或联系方式";
            else if(promotional(s) || (outside(b) && (hints>=2 || qr) && CREDIT.matcher(s).find()))
                reason="宣传、招募或店铺";
            else if(key!=null && occurrences.getOrDefault(key,Set.of()).size()>=3 && !(v4 && ComicPagePolicy.prose(s)))
                reason="跨页固定边缘文字";
            if(reason!=null) {
                count++;
                if(!reason.startsWith("跨页")) promotional++;
                b.put("filterReason",reason).put("accepted",false);
            } else if(b.path("accepted").asBoolean() && !"sfx".equals(b.path("kind").asText())) remaining++;
        }
        boolean adPage=(promotional>=2 || (qr && promotional>=1)) && promotional>=2*remaining;
        boolean skip=!manual && (excluded || adPage);
        page.put("nonStory",skip).put("filteredBlocks",count);
        if(skip) page.put("excludeReason",excluded?"整页分类为广告、空白或制作信息":"推广文字占比过高");
    }

    static void cleanOutput(JsonNode result) {
        if(!(result instanceof ObjectNode story)) return;
        int count=story.path("filteredItems").asInt();
        for(String field:List.of("events","links","facets","characters","relationships","themes","locations","uncertain","storyStarts")) {
            var items=story.path(field).elements();
            while(items.hasNext()) {
                var item=items.next();
                boolean promo=item.isTextual() && promotional(item.asText());
                if(item.isObject()) for(var part:item) if(part.isTextual() && promotional(part.asText())) promo=true;
                if(promo) { items.remove(); count++; }
            }
        }
        for(String field:List.of("summary","plot","detailedSummary","background","mainConflict","endingType","contentType")) {
            if(!story.path(field).isTextual()) continue;
            String text=story.path(field).asText();
            if(!promotional(text)) continue;
            var clean=new StringBuilder();
            for(String sentence:text.split("(?<=[。！？!?\n])")) {
                if(promotional(sentence)) count++;
                else clean.append(sentence);
            }
            story.put(field,clean.toString().strip());
        }
        if(story.path("summary").asText().isBlank() ||
                (story.has("detailedSummary") && story.path("detailedSummary").asText().isBlank()))
            throw new IllegalArgumentException("过滤后缺少正文");
        if(count>0) story.put("filteredItems",count);
    }

    static void cleanScene(ObjectNode scene) {
        for(String field:List.of("scene","events","actions","characters","uncertain")) {
            var value=scene.path(field);
            if(value.isTextual() && promotional(value.asText())) scene.remove(field);
            if(value.isArray()) {
                var items=value.elements();
                while(items.hasNext()) if(promotional(items.next().asText())) items.remove();
            }
        }
    }
}
