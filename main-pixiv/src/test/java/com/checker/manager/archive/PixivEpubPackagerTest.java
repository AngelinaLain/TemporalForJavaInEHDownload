package com.checker.manager.archive;

import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;
import static org.junit.jupiter.api.Assertions.*;

class PixivEpubPackagerTest {
    @Test
    void buildsOrderedEpubWithPixivPageAndChapterMarkers() throws Exception {
        PixivCrawlActivity.Novel novel = new PixivCrawlActivity.Novel(42, "A & B", "1", "Author", List.of("tag"),
                "Summary", null, null, "First\n[chapter:Part <2>]\nBody[newpage]Second", null);
        Path epub = new PixivEpubPackager().packageBook(List.of(novel), "A & B", null, null);
        try (ZipFile zip = new ZipFile(epub.toFile())) {
            assertEquals("mimetype", zip.entries().nextElement().getName());
            assertEquals("application/epub+zip", content(zip, "mimetype"));
            assertTrue(content(zip, "OEBPS/content.opf").contains("<dc:title>A &amp; B</dc:title>"));
            assertFalse(content(zip, "OEBPS/toc.ncx").contains("chapter-0002.xhtml"));
            assertTrue(content(zip, "OEBPS/chapter-0001.xhtml").contains("<h2>Part &lt;2&gt;</h2>"));
            assertTrue(content(zip, "OEBPS/chapter-0001.xhtml").contains("page-break-before:always"));
            assertTrue(content(zip, "OEBPS/chapter-0001.xhtml").contains("<p>Second</p>"));
        } finally { Files.deleteIfExists(epub); }
    }

    @Test
    void seriesUsesFirstAvailableDescriptionAndAllChapterTags() throws Exception {
        PixivCrawlActivity.Novel first = new PixivCrawlActivity.Novel(10, "Part one", "1", "Author",
                List.of("one"), "", 99L, 1, "First chapter", null);
        PixivCrawlActivity.Novel second = new PixivCrawlActivity.Novel(11, "Part two", "1", "Author",
                List.of("two"), "Series summary", 99L, 2, "Second chapter", null);
        assertEquals("Series summary", PixivBookMetadata.aggregate(List.of(first, second)).caption());
        assertEquals(List.of("one", "two"), PixivBookMetadata.aggregate(List.of(first, second)).tags());
        Path epub = new PixivEpubPackager().packageBook(List.of(first, second), "Series", null, null);
        try (ZipFile zip = new ZipFile(epub.toFile())) {
            String opf = content(zip, "OEBPS/content.opf");
            assertTrue(opf.contains("<dc:description>Series summary</dc:description>"));
            assertTrue(opf.contains("<dc:subject>one</dc:subject>"));
            assertTrue(opf.contains("<dc:subject>two</dc:subject>"));
        } finally { Files.deleteIfExists(epub); }
    }

    @Test
    void embedsPixivIllustrationsInChapterAndManifest() throws Exception {
        PixivCrawlActivity.Novel novel = new PixivCrawlActivity.Novel(42, "Illustrated", "1", "Author",
                List.of(), "", null, null, "Before [uploadedimage:7] after", null,
                Map.of("[uploadedimage:7]", "https://i.pximg.net/img-original/test.jpg"));
        byte[] jpeg = {(byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xd9};
        Path epub = new PixivEpubPackager().packageBook(List.of(novel), "Illustrated", null, null,
                url -> new PixivCoverClient.Cover(jpeg, "image/jpeg"));
        try (ZipFile zip = new ZipFile(epub.toFile())) {
            assertTrue(content(zip, "OEBPS/chapter-0001.xhtml").contains("<img src=\"images/image-0001.jpg\""));
            assertTrue(content(zip, "OEBPS/content.opf").contains("href=\"images/image-0001.jpg\" media-type=\"image/jpeg\""));
            assertArrayEquals(jpeg, zip.getInputStream(zip.getEntry("OEBPS/images/image-0001.jpg")).readAllBytes());
        } finally { Files.deleteIfExists(epub); }
    }

    @Test
    void keepsChapterReadableWhenPixivImageIsUnavailable() throws Exception {
        PixivCrawlActivity.Novel novel = new PixivCrawlActivity.Novel(43, "Broken", "1", "Author",
                List.of(), "", null, null, "[uploadedimage:7]", null);
        Path epub = new PixivEpubPackager().packageBook(List.of(novel), "Broken", null, null);
        try (ZipFile zip = new ZipFile(epub.toFile())) {
            assertTrue(content(zip, "OEBPS/chapter-0001.xhtml")
                    .contains("Pixiv 图片暂不可用：[uploadedimage:7]"));
        } finally { Files.deleteIfExists(epub); }
    }

    private static String content(ZipFile zip, String name) throws Exception {
        try (var in = zip.getInputStream(zip.getEntry(name))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
