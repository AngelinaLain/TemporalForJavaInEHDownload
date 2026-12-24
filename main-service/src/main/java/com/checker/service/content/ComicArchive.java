package com.checker.service.content;

import com.checker.entity.EhGalleriesEntity;
import com.checker.manager.archive.SynologyArchiveReader;
import com.checker.dedupe.VisualThumbnail;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

@Service
@RequiredArgsConstructor
public class ComicArchive {
    private final SynologyArchiveReader reader;
    @FunctionalInterface interface Work<T> { T run(Path path, ZipFile zip, List<ZipEntry> pages) throws Exception; }

    <T> T withBook(EhGalleriesEntity g, Runnable heartbeat, Work<T> work) throws Exception {
        Path file = Files.createTempFile("comic-read-", ".zip");
        try {
            reader.read(g.getStoragePath(),g.getFilename(),in -> {
                try (OutputStream out = Files.newOutputStream(file)) {
                    byte[] chunk = new byte[1024*1024];
                    long count=0;
                    for (int n; (n=in.read(chunk))!=-1;) {
                        if ((count+=n)>8L*1024*1024*1024) throw new IOException("归档超过 8 GiB");
                        out.write(chunk,0,n);
                        heartbeat.run();
                    }
                }
                return true;
            });
            try (ZipFile zip=new ZipFile(file.toFile())) {
                List<ZipEntry> pages = new ArrayList<>();
                zip.stream().filter(e -> !e.isDirectory() && !e.getName().startsWith("__MACOSX/")
                        && e.getName().matches("(?i).*\\.(jpg|jpeg|png|gif|webp|bmp|tiff?|jfif)$")).forEach(pages::add);
                pages.sort(Comparator.comparing(e -> orderKey(e.getName())));
                if (pages.isEmpty() || pages.size()>100000) throw new IOException("无可读漫画页");
                return work.run(file,zip,pages);
            }
        } finally { Files.deleteIfExists(file); }
    }

    static String orderKey(String name) {
        return java.util.regex.Pattern.compile("\\d+").matcher(name.toLowerCase(Locale.ROOT))
            .replaceAll(m -> "0".repeat(Math.max(0,16-m.group().length())) + m.group());
    }

    static byte[] jpeg(ZipFile zip,ZipEntry entry) throws IOException {
        return jpeg(zip,entry,null);
    }

    static byte[] jpeg(ZipFile zip,ZipEntry entry,JsonNode detail) throws IOException {
        return jpeg(zip,entry,detail,2200);
    }

    static byte[] jpeg(ZipFile zip,ZipEntry entry,JsonNode detail,int edge) throws IOException {
        try (var stream=zip.getInputStream(entry)) {
            byte[] raw=stream.readNBytes(20*1024*1024+1);
            if (raw.length>20*1024*1024) throw new IOException("单页过大");
            BufferedImage image=VisualThumbnail.decode(raw,40_000_000);
            double scale=Math.min(1,(double)edge/Math.max(image.getWidth(),image.getHeight()));
            var resized=VisualThumbnail.resize(image,Math.max(1,(int)(image.getWidth()*scale)),
                    Math.max(1,(int)(image.getHeight()*scale)));
            if(detail!=null) mask(resized,detail);
            var out=new ByteArrayOutputStream();
            if (!ImageIO.write(resized,"jpeg",out)) throw new IOException("JPEG 编码失败");
            return out.toByteArray();
        }
    }

    static void mask(BufferedImage image,JsonNode page) {
        var boxes=new ArrayList<JsonNode>();
        for(var b:page.path("blocks"))
            if(b.hasNonNull("filterReason") || (b.path("manual").asBoolean() && !b.path("accepted").asBoolean()))
                boxes.add(b.path("box"));
        if(!page.path("manualInclude").asBoolean()) page.path("qrBoxes").forEach(boxes::add);
        if(boxes.isEmpty()) return;
        var g=image.createGraphics();
        try {
            g.setColor(java.awt.Color.WHITE);
            int w=image.getWidth(),h=image.getHeight();
            for(var b:boxes) {
                if(b.size()!=4) continue;
                int x=(int)(b.path(0).asDouble()*w), y=(int)(b.path(1).asDouble()*h);
                int right=(int)Math.ceil(b.path(2).asDouble()*w), bottom=(int)Math.ceil(b.path(3).asDouble()*h);
                if(x>=0 && y>=0 && x<right && y<bottom && right<=w && bottom<=h)
                    g.fillRect(x-2,y-2,right-x+4,bottom-y+4);
            }
        } finally { g.dispose(); }
    }

    public byte[] preview(EhGalleriesEntity gallery,int page) throws Exception {
        return withBook(gallery,()->{},(file,zip,pages)->jpeg(zip,pages.get(page-1)));
    }
}
