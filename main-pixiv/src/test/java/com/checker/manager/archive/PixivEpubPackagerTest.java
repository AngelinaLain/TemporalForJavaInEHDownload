package com.checker.manager.archive;

import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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

    private static String content(ZipFile zip, String name) throws Exception {
        try (var in = zip.getInputStream(zip.getEntry(name))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
