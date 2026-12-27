package com.checker.manager.archive;

import com.checker.common.temporal.pixiv.PixivCrawlActivity.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

import static org.junit.jupiter.api.Assertions.*;

class PixivIllustrationEpubTest {
    @TempDir Path dir;
    private final PixivIllustrationEpub epub = new PixivIllustrationEpub();
    private final String marker = "[uploadedimage:99]";
    private final String url = "https://i.pximg.net/demo.png";

    private Novel novel(long id, String body, Map<String,String> refs) {
        return new Novel(id,"part","1","author",List.of(),"",123L,(int)id,body,null,refs);
    }

    private PixivCoverClient.Cover image() throws IOException {
        var data = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(40, 50, BufferedImage.TYPE_INT_RGB),"png",data);
        return new PixivCoverClient.Cover(data.toByteArray(),"image/png");
    }

    private Path book(List<Novel> chapters, boolean damaged) throws Exception {
        var src = new PixivEpubPackager().packageBook(chapters, "book", null, null, link -> damaged
                ? new PixivCoverClient.Cover(new byte[]{1,2,3},"image/png") : image());
        return Files.move(src, dir.resolve("input.epub"));
    }

    @Test void mergedBooksRepairOnlyDamagedChaptersAndKeepRepeatedReferences() throws Exception {
        Path in = book(List.of(novel(1,"plain",Map.of()),novel(2,"head "+marker+" tail "+marker,Map.of())),false);
        byte[] original = Files.readAllBytes(in);
        var ids = List.of(1L,2L);
        assertEquals(new PixivIllustrationEpub.Report(2,2,1),epub.inspect(in,ids));
        var out = dir.resolve("fixed.epub");
        epub.repair(in, ids, out, id -> {
            assertEquals(2L,id);
            return List.of(new Illustration(marker,url),new Illustration(marker,url));
        }, link -> image());
        assertEquals(new PixivIllustrationEpub.Report(2,0,0),epub.inspect(out,ids));
        assertArrayEquals(original, Files.readAllBytes(in));
        try (ZipFile zip = new ZipFile(out.toFile())) {
            assertEquals(1,zip.stream().filter(e -> e.getName().endsWith(".png")).count());
            assertEquals("mimetype",zip.entries().nextElement().getName());
            String text = new String(zip.getInputStream(zip.getEntry("OEBPS/chapter-0002.xhtml")).readAllBytes());
            assertTrue(text.contains("head") && text.contains("tail") && !text.contains(marker));
        }
    }

    @Test void brokenBinaryIsDetectedAndReplaced() throws Exception {
        var in = book(List.of(novel(1,marker,Map.of(marker,url))),true);
        assertEquals(1,epub.inspect(in,List.of(1L)).missing());
        Path out=dir.resolve("fixed.epub");
        epub.repair(in,List.of(1L),out,id -> List.of(new Illustration(marker,url)),link -> image());
        assertEquals(0,epub.inspect(out,List.of(1L)).missing());
    }

    private IllustrationLayout layout(String text, int... offsets) throws Exception {
        var digest = java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return new IllustrationLayout(java.util.HexFormat.of().formatHex(digest),java.util.Arrays.stream(offsets)
                .mapToObj(pos -> new IllustrationAnchor(marker,pos,url)).toList());
    }

    @Test void deepRepairRestoresErasedInlineAndBoundaryMarkersWithoutReplacingText() throws Exception {
        var input = book(List.of(novel(1,"甲　😀[newpage][chapter:乙]\n末尾",Map.of())),false);
        var original = layout("甲😀\0乙末尾",0,1,4,4,5,6);
        var ids = List.of(1L);
        assertEquals(0,epub.inspect(input,ids).images());
        assertEquals(6,epub.inspect(input,ids,id -> original).missing());
        Path out = dir.resolve("restored.epub");
        epub.repair(input,ids,out,id -> List.of(new Illustration(marker,url)),link -> image(),id -> original);
        assertEquals(new PixivIllustrationEpub.Report(6,0,0),epub.inspect(out,ids,id -> original));
        assertEquals(0,epub.inspect(input,ids).images());
    }

    @Test void distinguishesBothSidesOfAPageBreak() throws Exception {
        var input = book(List.of(novel(1,"abc[newpage]def",Map.of())),false);
        var layout = layout("abc\0def",3,4);
        Path out = dir.resolve("with-pages.epub");
        epub.repair(input,List.of(1L),out,id -> List.of(new Illustration(marker,url)),link -> image(),id -> layout);
        try (var zip = new ZipFile(out.toFile())) {
            String body = new String(zip.getInputStream(zip.getEntry("OEBPS/chapter-0001.xhtml")).readAllBytes());
            assertTrue(body.indexOf("<img") < body.indexOf("pixiv-page-break"));
            assertTrue(body.lastIndexOf("<img") > body.indexOf("pixiv-page-break"));
        }
    }

    @Test void keepsExistingImageWhenAnotherMarkerWasErased() throws Exception {
        var input = book(List.of(novel(1,"ab"+marker+"cd",Map.of(marker,url))),false);
        var good = layout("abcd",1,2);
        var moved = layout("abcd",1,3);
        var revised = layout("efgh",1,2);
        var ids = List.of(1L);
        assertEquals(1,epub.inspect(input,ids,id -> good).missing());
        assertThrows(PixivIllustrationEpub.SourceMismatch.class,()->epub.inspect(input,ids,id -> moved));
        assertThrows(PixivIllustrationEpub.SourceMismatch.class,()->epub.inspect(input,ids,id -> revised));
        Path out = dir.resolve("fixed.epub");
        epub.repair(input,ids,out,id -> List.of(new Illustration(marker,url)),link -> image(),id -> good);
        assertEquals(2,epub.inspect(out,ids).images());
    }

    @Test void refusesChangedSourceAndWrongChapterCounts() throws Exception {
        var in = book(List.of(novel(1,marker,Map.of())),false);
        assertThrows(IOException.class, () -> epub.inspect(in,List.of(1L,2L)));
        assertThrows(IOException.class, () -> epub.repair(in,List.of(1L),dir.resolve("bad.epub"),
                id -> List.of(new Illustration("[uploadedimage:1]",url)),link -> image()));
        assertEquals(1,epub.inspect(in,List.of(1L)).missing());
    }
}
