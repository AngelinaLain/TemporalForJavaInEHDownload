package com.checker.service.content;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import java.util.regex.Pattern;

/** Occurrences are not proof of who spoke or acted. Never assign OCR names to visual tracks. */
final class ComicClues {
    private static final Pattern ADDRESS=Pattern.compile(
            "(?:^|[，。！？、…「『\\s])([\\p{IsHan}ぁ-んァ-ヶ·]{1,7}?(?:君|同学|同學|先生|小姐|老师|大人|さん|ちゃん|くん))(?=[，。！？、…」』\\s]|$)");
    private static final Pattern ALIAS=Pattern.compile(
            "(?:^|[，。！？、\\s])([\\p{IsHan}ァ-ヶ·]{2,8})[，,]?(?:又名|别名|也叫|又称)([\\p{IsHan}ァ-ヶ·]{2,8})(?=[，。！？、\\s]|$)");
    private static final Pattern TERM=Pattern.compile("[「『《“]([^」』》”\\s，。！？]{2,12})[」』》”]|(?:^|[，。！？、\\s]|所谓|这种)([\\p{IsHan}ァ-ヶ]{1,5}(?:瘴气|魔法|咒术|结界|仪式|契约))(?=[，。！？、\\s]|$)");
    private static final Pattern GROUP=Pattern.compile(
            "(?:^|[，。！？、\\s]|加入|隶属|来自)([\\p{IsHan}ァ-ヶ]{1,8}?(?:委员会|协会|公司|军团|公会|研究所))(?=[，。！？、\\s的]|$)");
    private static final Pattern PLACE=Pattern.compile(
            "(?:^|[，。！？、\\s]|来到|抵达|位于|前往|住在)([\\p{IsHan}ァ-ヶ]{0,8}?(?:酒店|旅馆|旅馆街|车站|公园|学校|教室|医院|机场|神社|城堡|图书馆|餐厅|商店|宿舍))(?=[，。！？、\\s]|$)");
    private static final Pattern STYLE=Pattern.compile("画风|画面|色调|色彩|黑白|彩色|特写|构图|分镜|风格|视角|拟声|情绪|互动|场景|氛围|背景|视觉|未知|不明|角色|人物|抽象|动作");
    private static final Pattern ROLE=Pattern.compile("(?iu)(?:角色|人物|主角|男性|女性|男子|女子|男人|女人|character|person)[\\s_-]*([a-z0-9甲乙丙丁])(?![a-z])");
    private final Map<Integer,List<Mention>> mentions=new TreeMap<>();
    private final Map<Integer,JsonNode> images;
    record Mention(String kind,String value,String alias) {}
    private record Seen(int page,String appearance,String state,byte[] pixels,String encoder,double[] vector) {}

    static String anonymous(String text) {
        var ids=new LinkedHashMap<String,String>();
        return ROLE.matcher(text).replaceAll(m->ids.computeIfAbsent(m.group(1).toUpperCase(Locale.ROOT),
                k->ids.isEmpty()?"一人":ids.size()==1?"另一人":"其他人"));
    }

    static String baseName(String name) {
        String base=name.replaceFirst("^(?:[一-龥]{0,3}(?:天使|骑士|魔女|公主|王子|勇者|魔王|博士|将军|队长))(?=[ァ-ヶ一-龥·]{2,10}$)","");
        return base.replaceFirst("(?<=.{2})(?:老师|大人|同学|同學|先生|小姐|さん|ちゃん|くん|君)$","");
    }

    static boolean location(String s) {
        return s.length()>=2 && s.length()<=24 && !STYLE.matcher(s).find()
                && !s.matches("(?i).*(?:大人|先生|小姐|同学|的(?:新娘|新郎|妻子|丈夫|主人|老师|同伴)|unknown|未指定).*")
                && !s.matches(".*(?:委员会|协会|公司|军团|公会|场所|地方|环境|世界观|欲望|关系|[。！？：]).*");
    }

    static boolean person(String value) {
        return !STYLE.matcher(value).find() && !value.matches("(?i)(?:[啊呀哦哈哎唔喻呜嗯呵呃嗷嘿吖哇嘻呼哼咿咕哟嘤噢呐嘶哩ぁぅぇぉっッー…!！]+|男孩子|女孩子|孩子|力量|身体|同事|新娘|新郎|[一-龥]{0,3}天使|骑士|魔王|勇者|公主|王子|魔女|组织|队长|未知.*|unknown.*|.*(?:协会|委员会|公司|组织|公会|军团|学校|研究所|的主人|的新娘))")
                && !value.matches("(.)\\1+") && !value.matches(".*(?:酒店|车站|教室|学校|医院|公园|瘴气|魔法|结界|契约|场所|先生们|某某|我叫|你好|谢谢|请问|这位|那位|我们|你们|她们|他们|[，。！？、]).*")
                && !value.matches("(?:一人|另一人|其他人|先生|小姐|大人|旁白|对白|名字|同學|同伴|神秘人|主人|朋友|姐姐|哥哥|爸爸|妈妈)");
    }

    ComicClues(Map<Integer,String> words,Map<Integer,JsonNode> images) {
        this.images=images;
        words.forEach((page,text)->{
            var found=new LinkedHashSet<Mention>();
            for(String line:text.split("\\R")) {
                String raw=line.replaceFirst("^(?:对白|旁白|人工修订)[:：]","").strip();
                var names=ADDRESS.matcher(raw);
                while(names.find()) found.add(new Mention("character",names.group(1),""));
                var aliases=ALIAS.matcher(raw);
                while(aliases.find()) found.add(new Mention("alias",aliases.group(1),aliases.group(2)));
                var terms=TERM.matcher(raw);
                while(terms.find()) found.add(new Mention("term",terms.group(1)==null?terms.group(2):terms.group(1),""));
                var groups=GROUP.matcher(raw);
                while(groups.find()) found.add(new Mention("organization",groups.group(1),""));
                var locations=PLACE.matcher(raw);
                while(locations.find()) found.add(new Mention("location",locations.group(1),""));
            }
            if(images.containsKey(page)) for(var m:images.get(page).path("mentions")) {
                String value=m.path("value").asText("").strip();
                if(value.length()>=2 && value.length()<=20 && text.lines().anyMatch(line->
                        line.replaceFirst("^(?:对白|旁白|人工修订)[:：]","").contains(value)))
                    found.add(new Mention(m.path("kind").asText(),value,""));
            }
            mentions.put(page,found.stream().filter(m->!ComicPurity.supplemental(m.value)
                    && !ComicPurity.placeholder(m.value) && switch(m.kind) {
                case "alias" -> person(m.value) && person(m.alias) && !m.value.equals(m.alias);
                case "character" -> person(m.value);
                case "term" -> !STYLE.matcher(m.value).find();
                case "location" -> location(m.value);
                case "organization" -> GROUP.matcher(m.value).matches();
                default -> false;
            }).limit(20).toList());
        });
    }

    List<Mention> at(int n) { return mentions.getOrDefault(n,List.of()); }

    private static double[] vector(JsonNode row) {
        if(row.path("descriptor").size()!=384 || row.path("encoder").asText("").isBlank()) return null;
        double[] out=new double[384];
        double magnitude=0;
        for(int i=0;i<384;i++) {
            double v=row.path("descriptor").path(i).asDouble(Double.NaN);
            if(!Double.isFinite(v)) return null;
            magnitude+=v*v;
            out[i]=v;
        }
        return Math.abs(magnitude-1)<0.03?out:null;
    }

    private static double match(Seen a,Seen b) {
        if(a.page>=b.page || b.page-a.page>4) return -1;
        double description=ComicRevision.similarity(a.appearance,b.appearance);
        if(a.vector!=null && b.vector!=null && a.encoder.equals(b.encoder)) {
            double dot=0;
            for(int i=0;i<384;i++) dot+=a.vector[i]*b.vector[i];
            if(dot<0.75 || description<0.18 && dot<0.91) return -1;
            return Math.min(1,dot*0.87+description*0.13);
        }
        if(description<0.5) return -1;
        double x=0,y=0,xx=0,yy=0,xy=0;
        for(int i=0;i<64;i++) {
            int u=a.pixels[i]&255,v=b.pixels[i]&255;
            x+=u; y+=v; xx+=u*u; yy+=v*v; xy+=u*v;
        }
        double denom=Math.sqrt((64*xx-x*x)*(64*yy-y*y));
        return denom==0?-1:(64*xy-x*y)/denom;
    }

    void append(ObjectNode story,NavigableSet<Integer> boundaries) {
        var entities=story.putArray("entityMentions");
        var changes=story.putArray("changes");
        var tracks=new ArrayList<List<Seen>>();
        for(int n:mentions.keySet()) {
            for(var m:at(n)) {
                entities.addObject().put("page",n).put("kind",m.kind).put("value",m.value).put("alias",m.alias);
                if("alias".equals(m.kind)) changes.addObject().put("page",n).put("kind","alias")
                        .put("subject",m.value).put("after",m.alias);
            }
            if(!images.containsKey(n)) continue;
            var current=new ArrayList<Seen>();
            for(var item:images.get(n).path("actors")) {
                String a=item.path("appearance").asText(""), s=item.path("state").asText(""), sig=item.path("signature").asText("");
                if(a.length()<3 || ComicPurity.supplemental(a+s) || !sig.matches("[0-9a-f]{128}")) continue;
                current.add(new Seen(n,a,s,HexFormat.of().parseHex(sig),item.path("encoder").asText(),vector(item)));
            }
            for(var seen:current) {
                double best=-1,second=-1;
                List<Seen> target=null;
                for(var track:tracks) {
                    var previous=track.get(track.size()-1);
                    if(previous.page<boundaries.floor(n)) continue;
                    if(previous.page==n && track.size()>1) {
                        second=Math.max(second,match(track.get(track.size()-2),seen));
                        continue;
                    }
                    double score=match(previous,seen);
                    if(score>best) { second=best; best=score; target=track; }
                    else second=Math.max(second,score);
                }
                // Reject close ties in either direction, including two lookalikes on this page.
                if(target!=null) {
                    var previous=target.get(target.size()-1);
                    for(var other:current) if(other!=seen) second=Math.max(second,match(previous,other));
                }
                if(target==null || best<0.78 || best-second<0.09) {
                    target=new ArrayList<>();
                    tracks.add(target);
                }
                target.add(seen);
            }
        }
        var out=story.putArray("visualTracks");
        for(var track:tracks) {
            if(track.size()<2) continue;
            String label="外观线索 "+(out.size()+1);
            var observations=out.addObject().put("label",label).put("tentative",true).putArray("observations");
            Seen prev=null;
            for(var seen:track) {
                observations.addObject().put("page",seen.page).put("appearance",seen.appearance).put("state",seen.state)
                        .put("feature",seen.vector==null?"灰度":"DINOv2");
                if(seen.state.isBlank()) continue;
                if(prev!=null && !prev.state.equals(seen.state))
                    changes.addObject().put("subject",label).put("kind","visual").put("fromPage",prev.page)
                            .put("page",seen.page).put("before",prev.state).put("after",seen.state);
                prev=seen;
            }
        }
    }
}
