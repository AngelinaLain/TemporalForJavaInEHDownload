package com.checker.service.content;

import com.checker.dao.catalog.EhGalleriesMapper;
import com.checker.manager.archive.SynologyArchiveReader;
import com.checker.manager.archive.SynologyUploadService;
import com.checker.manager.komga.KomgaApiClient;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipFile;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.w3c.dom.*;

@Service
@RequiredArgsConstructor
public class ComicMetadata {
    private final JdbcTemplate db;
    private final EhGalleriesMapper galleries;
    private final ComicArchive archives;
    private final SynologyArchiveReader reader;
    private final SynologyUploadService uploads;
    private final KomgaApiClient komga;
    private final AtomicBoolean syncing=new AtomicBoolean();

    public record Decision(String runId,String summary,boolean archive,boolean komga, boolean reviewed) {
        public Decision(String runId,String summary,boolean archive,boolean komga) {
            this(runId,summary,archive,komga,false);
        }
    }

    @Transactional
    public void decide(long gid, Decision request, boolean undo) {
        var row=db.queryForMap("SELECT * FROM eh_comic_content WHERE gid=? FOR UPDATE",gid);
        if(!Objects.equals(request.runId,row.get("run_id")) ||
                !(undo?"ACCEPTED":"DRAFT").equals(row.get("status")))
            throw new IllegalArgumentException("草稿状态已变化，请刷新");
        if(!undo && !request.reviewed && row.get("quality")!=null &&
                "true".equals(db.queryForObject("SELECT quality->>'$.requiresReview' FROM eh_comic_content WHERE gid=?",String.class,gid)))
            throw new IllegalArgumentException("请先核对剧情证据并确认风险");
        for(String key:List.of("archive_status","komga_status"))
            if(Set.of("RUNNING","PENDING").contains(row.get(key))) throw new IllegalArgumentException("同步中，请稍后重试");
        String before=(String)row.get(undo?"current_summary":"original_summary");
        String after=undo?(String)row.get("original_summary"):request.summary;
        if(!undo && (after==null || after.isBlank() || after.length()>1000)) throw new IllegalArgumentException("简介应为 1–1000 字符");
        String current=db.queryForObject("SELECT summary FROM eh_galleries WHERE gid=? FOR UPDATE",String.class,gid);
        if(!Objects.equals(current,before)) throw new IllegalArgumentException("原简介已被修改，已阻止覆盖");
        String draft=db.queryForObject("SELECT draft->>'$.summary' FROM eh_comic_content WHERE gid=?",String.class,gid);
        String source=undo?(String)row.get("original_source"):(after.equals(draft)?"COMIC_CONTENT_UNDERSTANDING":"MANUAL");
        db.update("UPDATE eh_galleries SET summary=?,summary_source=? WHERE gid=?",after,source,gid);
        if(Set.of("3","4").contains(row.get("algorithm_version").toString())) {
            if(!undo && db.queryForObject("SELECT COUNT(*) FROM eh_comic_profile WHERE gid=? AND run_id=?",
                    Integer.class,gid,request.runId())!=1)
                throw new IllegalArgumentException("结构化元数据缺失，请重新生成");
            ComicProfiles.changed(db,gid,request.runId(),undo);
        }
        boolean archive=undo?"DONE".equals(row.get("archive_status")):request.archive;
        boolean book=undo?"DONE".equals(row.get("komga_status")):request.komga;
        db.update("""
            UPDATE eh_comic_content SET status=?,current_summary=?,sync_from=?,archive_status=?,komga_status=?
            WHERE gid=?
            """,undo?"REVOKED":"ACCEPTED",after,before,archive?"PENDING":"OFF",book?"PENDING":"OFF",gid);
    }

    @Transactional
    public void updateVectors(long gid,String run,String vectors) {
        var state=db.queryForList("""
                SELECT status FROM eh_comic_content WHERE gid=? AND run_id=? AND algorithm_version IN (3,4)
                AND status IN ('ACCEPTED','DRAFT') FOR UPDATE
                """,String.class,gid,run);
        if(state.isEmpty()) throw new IllegalArgumentException("该版本已变化，请刷新");
        db.update("UPDATE eh_comic_profile SET vector_data=? WHERE gid=? AND run_id=?",vectors,gid,run);
        if("ACCEPTED".equals(state.get(0))) ComicProfiles.changed(db,gid,run,false);
    }

    public int retry(long gid,String destination) {
        String col=switch(destination) {
            case "archive" -> "archive_status";
            case "komga" -> "komga_status";
            default -> throw new IllegalArgumentException("未知同步目标");
        };
        return db.update("UPDATE eh_comic_content SET "+col+"='PENDING' WHERE gid=? AND "+col+" IN ('FAILED','LOCKED','CONFLICT')",gid);
    }

    @Scheduled(fixedDelay=15000,initialDelay=30000)
    public void scheduledSync() {
        if(!syncing.compareAndSet(false,true)) return;
        java.util.concurrent.CompletableFuture.runAsync(()->{
            try {
                for(String col:List.of("archive_status","komga_status")) {
                    db.update("UPDATE eh_comic_content SET "+col+"='FAILED' WHERE "+col+"='RUNNING' AND updated_at<NOW()-INTERVAL 2 HOUR");
                    var ids=db.queryForList("SELECT gid FROM eh_comic_content WHERE "+col+"='PENDING' ORDER BY updated_at LIMIT 1",Long.class);
                    if(!ids.isEmpty()) sync(ids.get(0),col);
                }
            } finally { syncing.set(false); }
        });
    }

    private void sync(long gid,String col) {
        if(db.update("UPDATE eh_comic_content SET "+col+"='RUNNING' WHERE gid=? AND "+col+"='PENDING'",gid)!=1) return;
        String status="FAILED";
        try {
            var row=db.queryForMap("SELECT * FROM eh_comic_content WHERE gid=?",gid);
            var gallery=galleries.selectById(gid);
            String before=Objects.toString(row.get("sync_from"),"");
            String prior=col.equals("komga_status")?"komga_prior":"archive_prior";
            boolean undo="REVOKED".equals(row.get("status"));
            String after=Objects.toString(row.get(undo?prior:"current_summary"),"");
            if(!Objects.equals(gallery.getSummary(),row.get("current_summary"))) throw new Conflict();
            if(col.equals("komga_status")) {
                String id=gallery.getKomgaBookId();
                if(id==null || id.isBlank()) throw new IllegalStateException();
                var book=komga.getBook(id);
                if(book==null || !book.hasNonNull("metadata")) throw new IllegalStateException();
                var metadata=book.path("metadata");
                String old=metadata.path("summary").asText("");
                if(metadata.path("summaryLock").asBoolean()) status="LOCKED";
                else {
                    remember(gid,prior,old,before,after,undo);
                    if(!old.equals(after)) komga.patchBookMetadata(id,Map.of("summary",after));
                    if(after.equals(komga.getBook(id).path("metadata").path("summary").asText(""))) status="DONE";
                }
            } else {
                String dir=gallery.getStoragePath(),name=gallery.getFilename();
                if(!reader.existsExact(dir,name)) throw new Conflict();
                archives.withBook(gallery,()->{},(file,zip,pages)->{
                    // 仅修改临时副本。已有 XML 中的其他字段原样保留。
                    Path target=Files.createTempFile("comic-update-", ".cbz");
                    try {
                        Files.copy(file,target,StandardCopyOption.REPLACE_EXISTING);
                        remember(gid,prior,readSummary(target),before,after,undo);
                        if(updateXml(target,before,after)) {
                            if(!reader.existsExact(dir,name)) throw new Conflict();
                            uploads.replaceMetadata(target,dir,name);
                        }
                    } finally { Files.deleteIfExists(target); }
                    return true;
                });
                boolean ok=archives.withBook(gallery,()->{},(file,zip,pages)->after.equals(readSummary(file)));
                if(ok) status="DONE";
            }
        } catch(Conflict e) { status="CONFLICT"; }
        catch(Exception e) { status="FAILED"; }
        finally { db.update("UPDATE eh_comic_content SET "+col+"=? WHERE gid=? AND "+col+"='RUNNING'",status,gid); }
    }

    private void remember(long gid,String column,String old,String before,String after,boolean undo) {
        check(old,before,after);
        if(undo) {
            if(!old.equals(before) && !old.equals(after)) throw new Conflict();
        } else {
            db.update("UPDATE eh_comic_content SET "+column+"=? WHERE gid=? AND "+column+" IS NULL",old,gid);
        }
    }

    static class Conflict extends IllegalStateException {}
    static void check(String old,String before,String after) {
        if(!old.isBlank() && !old.equals(before) && !old.equals(after)) throw new Conflict();
    }

    private static Path xmlPath(FileSystem fs) throws Exception {
        try(var files=Files.list(fs.getPath("/"))) {
            var matches=files.filter(p->p.getFileName().toString().equalsIgnoreCase("ComicInfo.xml")).toList();
            if(matches.size()>1) throw new Conflict();
            return matches.isEmpty()?fs.getPath("/ComicInfo.xml"):matches.get(0);
        }
    }

    private static Document document(Path xml) throws Exception {
        var f=DocumentBuilderFactory.newInstance();
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
        var parser=f.newDocumentBuilder();
        if(Files.notExists(xml)) {
            var doc=parser.newDocument();
            doc.appendChild(doc.createElement("ComicInfo"));
            return doc;
        }
        if(Files.size(xml)>2_000_000) throw new Conflict();
        try(var in=Files.newInputStream(xml)) {
            var doc=parser.parse(in);
            if(!"ComicInfo".equals(doc.getDocumentElement().getTagName())) throw new Conflict();
            return doc;
        }
    }

    static String readSummary(Path file) throws Exception {
        try(var fs=FileSystems.newFileSystem(file)) {
            Node node=document(xmlPath(fs)).getElementsByTagName("Summary").item(0);
            return node==null?"":node.getTextContent();
        }
    }

    static boolean updateXml(Path file,String before,String after) throws Exception {
        try(var fs=FileSystems.newFileSystem(file)) {
            Path xml=xmlPath(fs);
            var doc=document(xml);
            var nodes=doc.getElementsByTagName("Summary");
            if(nodes.getLength()>1) throw new Conflict();
            Node node=nodes.item(0);
            String old=node==null?"":node.getTextContent();
            check(old,before,after);
            if(after.equals(old)) return false;
            if(node==null) node=doc.getDocumentElement().appendChild(doc.createElement("Summary"));
            if(node.getParentNode()!=doc.getDocumentElement()) throw new Conflict();
            node.setTextContent(after);
            try(var out=Files.newOutputStream(xml)) {
                TransformerFactory.newInstance().newTransformer().transform(new DOMSource(doc),new StreamResult(out));
            }
        }
        if(!after.equals(readSummary(file))) throw new Conflict();
        return true;
    }
}
