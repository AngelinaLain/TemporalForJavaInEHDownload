package com.checker.service.content;

import com.checker.dao.dedupe.EmbeddingCodec;
import com.checker.dedupe.GalleryVisualMatching.Vectors;
import com.checker.dedupe.VectorSimilarity;
import com.checker.dto.GalleryPageFingerprint;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

import java.util.*;

/** Match a book against archived samples and the extra pages seen by V4, counting each work once. */
final class ComicPageLibrary {
    record Hash(long full,long center) {
        static Hash of(String full,String center) {
            if(full==null || center==null || full.length()!=16 || center.length()!=16) return null;
            try {
                long bits=Long.parseUnsignedLong(full,16);
                if(Long.bitCount(bits)<6 || Long.bitCount(bits)>58) return null;
                return new Hash(bits,Long.parseUnsignedLong(center,16));
            } catch(NumberFormatException invalid) { return null; }
        }
        int band(int i) { return (i<<16) | ((int)(full >>> (16*i)) & 65535); }
        boolean matches(Hash other) {
            return Long.bitCount(full^other.full)<=3 && Long.bitCount(center^other.center)<=5;
        }
    }

    static final class Match {
        final Set<Long> works=new HashSet<>(), confirmed=new HashSet<>();
        final Hash hash;
        final float[] vector;
        Match(Hash hash,float[] vector) { this.hash=hash; this.vector=vector; }
        void verify(long work, float[] other) {
            if(vector!=null && VectorSimilarity.cosine(vector,other)>=.975) confirmed.add(work);
        }
        boolean template() { return works.size()>=2 && (works.size()>=4 || !confirmed.isEmpty()); }
    }

    private record Candidate(long root,Match target) {}

    static Map<Integer,Match> lookup(JdbcTemplate db,long gid,Map<Integer,GalleryPageFingerprint> pages,Vectors vectors) {
        Map<Integer,Match> result=new HashMap<>();
        Map<Integer,List<Match>> bands=new HashMap<>();
        pages.forEach((n,p)->{
            Hash h=Hash.of(p.getPerceptualHash(),p.getCenterHash());
            if(h==null) return;
            var target=new Match(h,vectors==null?null:vectors.pages().get(p.getPageIndex()));
            result.put(n,target);
            for(int i=0;i<4;i++) bands.computeIfAbsent(h.band(i),k->new ArrayList<>()).add(target);
        });
        if(bands.isEmpty()) return result;
        // At most three different bits guarantee at least one identical 16-bit band.
        Map<Long,List<Candidate>> candidates=new HashMap<>();
        var scan=new org.springframework.jdbc.core.JdbcTemplate(Objects.requireNonNull(db.getDataSource()));
        scan.setFetchSize(Integer.MIN_VALUE); // Connector/J streaming, no vector blobs on the scan
        scan.query("""
                SELECT h.id,COALESCE(NULLIF(g.duplicate_of_gid,0),g.gid),h.perceptual_hash,h.center_hash
                FROM (
                    SELECT id,gid,CAST(perceptual_hash AS BINARY) AS perceptual_hash,
                           CAST(center_hash AS BINARY) AS center_hash FROM eh_gallery_page_hashes
                    WHERE source='ARCHIVE' AND algorithm_version=2
                    UNION ALL
                    SELECT DISTINCT 0,gid,CAST(perceptual_hash AS BINARY),CAST(center_hash AS BINARY) FROM eh_comic_v4_evidence
                    WHERE perceptual_hash IS NOT NULL
                ) h JOIN eh_galleries g ON g.gid=h.gid JOIN eh_galleries self ON self.gid=?
                WHERE COALESCE(NULLIF(g.duplicate_of_gid,0),g.gid)<>COALESCE(NULLIF(self.duplicate_of_gid,0),self.gid)
                """,(RowCallbackHandler)rs->{
            var h=Hash.of(rs.getString(3),rs.getString(4));
            if(h==null) return;
            long id=rs.getLong(1),root=rs.getLong(2);
            for(int i=0;i<4;i++) {
                var hits=bands.get(h.band(i));
                if(hits==null) continue;
                for(var target:hits) {
                    if(!target.hash.matches(h)) continue;
                    int first=0;
                    while(first<i && target.hash.band(first)!=h.band(first)) first++;
                    if(first!=i) continue;
                    target.works.add(root);
                    if(id>0 && target.vector!=null)
                        candidates.computeIfAbsent(id,k->new ArrayList<>()).add(new Candidate(root,target));
                }
            }
        },gid);
        List<Long> ids=new ArrayList<>(candidates.keySet());
        for(int i=0;i<ids.size();i+=128) {
            var batch=ids.subList(i,Math.min(i+128,ids.size()));
            var args=new ArrayList<Object>();
            args.add(vectors.version());
            args.addAll(batch);
            db.query("""
                    SELECT h.id,e.embedding FROM eh_gallery_page_hashes h
                    JOIN eh_gallery_page_embeddings e ON e.gid=h.gid AND e.page_index=h.page_index
                    AND e.model_version=? AND e.crop_type='FULL' AND e.dimensions=384
                    AND e.source_fingerprint=SHA2(CONCAT(h.perceptual_hash,':',h.center_hash,':',h.algorithm_version),256)
                    WHERE h.id IN (
                    """+String.join(",",Collections.nCopies(batch.size(),"?"))+")",(RowCallbackHandler)rs->{
                byte[] bytes=rs.getBytes(2);
                if(bytes.length!=384*4) return;
                var vector=EmbeddingCodec.decode(bytes,384);
                for(var c:candidates.get(rs.getLong(1))) c.target.verify(c.root,vector);
            },args.toArray());
        }
        return result;
    }
}
