package com.checker.service.content;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** CoSMo, CLIP and near-duplicates nominate candidates. Only corroborated non-story pages can leave the timeline. */
final class ComicPagePolicy {
    private static final Pattern SHOP=Pattern.compile("(淘宝|淘寶|天猫|京东)(搜索|搜尋|搜店|店铺|店鋪)|(?:搜索|搜尋)店[铺鋪]|(?:备注|備註).{0,12}(优惠|優惠)");
    private static final Pattern GROUP=Pattern.compile("汉化组|漢化組|翻译组|翻譯組|本组自行|本組自行");
    private static final Pattern NOTICE=Pattern.compile("声明|聲明|外流|联系我们|聯絡我們|发布|發佈|严禁转载|禁止转载");
    private static final Pattern HIRING=Pattern.compile("(招募|招收|募集).{0,24}(翻译|翻譯|嵌字|校对|校對|汉化|漢化)|有偿汉化|有償漢化");
    private static final Pattern STAFF=Pattern.compile("翻[译譯]|嵌字|校[对對]|美工|[修改]图|修圖");
    private static final Pattern JOIN=Pattern.compile("招募|招收|募集|加入我[们們]|測試群|测试群|N[12]以上|有[偿償]");
    private static final Pattern AFTER=Pattern.compile("^(?:作者)?(?:後記|后记|あとがき|あと書き|afterword)",Pattern.CASE_INSENSITIVE);
    private static final Pattern CAST=Pattern.compile("^(登[场場]人物|角色介[绍紹]|人物介[绍紹]|キャラクター紹介|人物档案|人物檔案)");
    private static final Set<String> STORY=Set.of("story","characters","silent","mixed");
    private static final Set<String> AUX=Set.of("cover","afterword","credits","notice");
    private static final Set<String> ADS=Set.of("advertisement","recruitment");

    private static String compact(String s) {
        return Normalizer.normalize(s,Normalizer.Form.NFKC).replaceAll("(?U)\\s+","");
    }

    private static boolean speech(JsonNode b) {
        return "bubble".equals(b.path("kind").asText()) || "narration".equals(b.path("kind").asText())
                || !b.path("bubbleId").asText("").isBlank();
    }

    // Plain OCR can be a letter, diary or caption even without any bubble geometry.
    static boolean prose(String text) {
        String s=compact(text);
        return s.length()>=6 && s.matches(".*[。！？!?…」』]$") && !promo(s)
                && !GROUP.matcher(s).find() && !NOTICE.matcher(s).find()
                && !STAFF.matcher(s).find() && !JOIN.matcher(s).find();
    }

    private static boolean promo(String s) {
        return SHOP.matcher(s).find() || HIRING.matcher(s).find() || ComicPurity.promotional(s);
    }

    private static boolean plainNarration(JsonNode page) {
        for(var b:page.path("blocks")) {
            if(b.path("accepted").asBoolean() && prose(b.path("text").asText(""))) return true;
        }
        return false;
    }

    static boolean storyHint(JsonNode page) {
        if(page.path("manualExclude").asBoolean()) return false;
        if(page.path("manualInclude").asBoolean()) return true;
        for(var b:page.path("blocks")) {
            String s=compact(b.path("text").asText(""));
            if(!ComicOcrLayers.auxiliary(b) && b.path("accepted").asBoolean() && !s.isEmpty() && (b.path("manual").asBoolean()
                    || speech(b) && !promo(s) && !JOIN.matcher(s).find() && !STAFF.matcher(s).find())) return true;
        }
        int panels=0;
        for(var r:page.path("regions")) if("panel".equals(r.path("kind").asText()) && ++panels>=2) return true;
        return false;
    }

    private static String text(JsonNode page) {
        var lines=new StringJoiner("\n");
        for(var b:page.path("blocks")) lines.add(b.path("text").asText(""));
        return lines.toString();
    }

    private static String cue(JsonNode page,ObjectNode role) {
        String s=compact(text(page));
        if(CAST.matcher(s).find()) return "characters";
        if(AFTER.matcher(s).find()) return "afterword";
        long staff=STAFF.matcher(s).results().map(m->m.group()).distinct().limit(2).count();
        if(HIRING.matcher(s).find() || (JOIN.matcher(s).find() && staff>=1)) return "recruitment";
        if(SHOP.matcher(s).find()) return "advertisement";
        if(GROUP.matcher(s).find() && NOTICE.matcher(s).find()) return "notice";
        if(staff>=2) return "credits";
        String label=role.at("/cosmo/label").asText("");
        if(role.path("edge").asBoolean() && Set.of("cover","back_cover").contains(label)) return "cover";
        return "";
    }

    static boolean supplemental(JsonNode page,ObjectNode role) {
        String cue=cue(page,role);
        return AUX.contains(cue) || ADS.contains(cue);
    }

    static boolean needsReview(ObjectNode page,ObjectNode role) {
        if(page.path("manualInclude").asBoolean() || page.path("manualExclude").asBoolean()) return false;
        String label=role.at("/cosmo/label").asText("");
        return page.path("nonStory").asBoolean() || role.path("template").asBoolean()
                || !cue(page,role).isEmpty() || Set.of("advertisement","credits","cover","back_cover").contains(label);
    }

    static String context(JsonNode page,ObjectNode role) {
        return "role-1 邻页剧情线索（未知表示未采样） 前="+role.path("prevStory").asText("未知")
                +" 后="+role.path("nextStory").asText("未知")+"\n本页 OCR\n"+ComicAnalysis.limit(text(page),1400);
    }

    private static void filterLocal(ObjectNode page,String cue) {
        int count=page.path("filteredBlocks").asInt();
        for(var b:page.path("blocks")) {
            if(!b.path("accepted").asBoolean() || b.path("manual").asBoolean()) continue;
            String s=compact(b.path("text").asText(""));
            if(ComicPurity.supplemental(s) || SHOP.matcher(s).find() || HIRING.matcher(s).find()
                    || ("notice".equals(cue) && GROUP.matcher(s).find() && NOTICE.matcher(s).find())) {
                ((ObjectNode)b).put("accepted",false).put("filterReason","宣传或发布声明");
                count++;
            }
        }
        page.put("filteredBlocks",count);
    }

    static void decide(ObjectNode page,ObjectNode role,boolean clip) {
        boolean baseline=page.path("nonStory").asBoolean();
        boolean manual=page.path("manualInclude").asBoolean() || page.path("manualExclude").asBoolean();
        String label=role.at("/cosmo/label").asText("");
        String visual=role.path("visual").asText("unknown");
        String narrative=role.path("narrative").asText("uncertain");
        String cue=cue(page,role);
        boolean recurring=role.path("template").asBoolean();
        boolean continuous=role.path("prevStory").asBoolean() && role.path("nextStory").asBoolean();
        boolean candidate=needsReview(page,role);
        filterLocal(page,cue);
        ComicOcrLayers.classify(page);
        boolean hint=storyHint(page);
        boolean caption=!"afterword".equals(cue) && plainNarration(page);
        boolean story=hint || caption || continuous || "characters".equals(cue) || STORY.contains(visual) || "present".equals(narrative);
        boolean promo=ADS.contains(cue) || "notice".equals(cue);
        boolean mixed="mixed".equals(visual) || (story && (promo || page.path("filteredBlocks").asInt()>0));
        // A repeated template alone may be a repeated drawing. Require an independent visual and textual match.
        boolean confirmed=visual.equals(cue) || (ADS.contains(visual) && ADS.contains(cue))
                || (recurring && ADS.contains(visual) && "advertisement".equals(label)
                    && role.at("/cosmo/confidence").asDouble()>=.8 && cue.isEmpty() && ComicPages.dialogue(page).isBlank()
                    && page.path("filteredBlocks").asInt()>=2);
        boolean safe=!story && confirmed && "absent".equals(narrative)
                && !page.path("truncated").asBoolean() && !page.path("degraded").asBoolean();
        // A recruitment template often has both panels and speech boxes. A text edit or an
        // explicit story/silent/character verdict still protects a genuine narrative page.
        boolean edited=false;
        for(var b:page.path("blocks")) if(b.path("manual").asBoolean() && b.path("accepted").asBoolean()) edited=true;
        boolean repeated=recurring && role.path("works").asInt()>=4;
        boolean strongAd=ADS.contains(cue) && repeated && "advertisement".equals(label)
                && (ADS.contains(visual) || "mixed".equals(visual)) && role.at("/cosmo/confidence").asDouble()>=.75;
        boolean supplement=cue.equals(visual) && (("notice".equals(cue) && "absent".equals(narrative))
                || ("afterword".equals(cue) && !hint)
                || ("credits".equals(cue) && "absent".equals(narrative) && !hint));
        boolean quarantine=!edited && !page.path("truncated").asBoolean() && !page.path("degraded").asBoolean()
                && (strongAd || supplement);
        if(quarantine) {
            safe=true;
            mixed=false;
            role.put("isolation",strongAd?"跨作品模板、宣传文字与广告分类一致":"附页标题与视觉分类一致");
        }
        boolean skip=manual?page.path("manualExclude").asBoolean():quarantine || safe && (ADS.contains(visual) || AUX.contains(visual));
        String category;
        if("characters".equals(cue) || "characters".equals(visual)) category="characters";
        else if(quarantine) category=cue;
        else if(mixed) category="mixed";
        else if(safe) category=visual;
        else if("silent".equals(visual) || (story && ComicPages.dialogue(page).isBlank())) category="silent";
        else if(story || "story".equals(label) && !candidate) category="story";
        else category="unknown";
        String action=skip?(!manual && AUX.contains(category)?"supplement":"exclude"):mixed?"clean":"keep";
        String reason=manual?(skip?"人工排除":"人工保留")
                :skip?switch(category) {
                    case "notice" -> "汉化发布声明";
                    case "afterword" -> "作者后记";
                    case "credits" -> "制作名单";
                    case "cover" -> "封面或封底";
                    case "recruitment" -> "招募信息";
                    default -> "商业推广";
                }:caption?"有叙述文字":hint?"有对白、旁白、人工文字或连续分镜":continuous?"前后相邻页均有剧情线索"
                :story?"画面或角色资料含正文证据":candidate?"非正文证据不足，保留待核对":"未发现明确的整页排除依据";
        if(skip) page.put("excludeReason",reason);
        else page.remove("excludeReason");
        page.put("nonStory",skip);
        boolean differs=switch(label) {
            case "story","textstory","first-page" -> skip;
            case "advertisement","credits","back_cover","cover" -> !skip;
            default -> false;
        };
        if("supplement".equals(action) || "characters".equals(category)) {
            role.put("metadataText",ComicAnalysis.limit(text(page).strip(),1200));
        }
        role.put("policy","v4.4").put("clipExcluded",clip).put("baseline",baseline).put("excluded",skip)
                .put("category",category).put("action",action).put("manual",manual).put("mixed",mixed)
                .put("continuous",continuous).put("disagrees",differs).put("cue",cue)
                .put("review",page.path("unmatchedEdit").asBoolean() || !manual && (quarantine || mixed || differs || "unknown".equals(category) || candidate && !skip))
                .put("signal",reason);
        page.set("v4",role);
    }
}
