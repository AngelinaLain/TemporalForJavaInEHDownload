package com.checker.service.content;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;
import java.util.List;
import java.util.zip.*;

import static org.junit.jupiter.api.Assertions.*;

class ComicMetadataTest {
    @TempDir Path temp;

    @Test void preserveArchiveAndBlockConflicts() throws Exception {
        Path book=temp.resolve("test.cbz");
        try(var out=new ZipOutputStream(Files.newOutputStream(book))) {
            out.putNextEntry(new ZipEntry("page1.jpg"));
            out.write(new byte[]{4,5,6});
            out.closeEntry();
            out.putNextEntry(new ZipEntry("ComicInfo.xml"));
            out.write("<ComicInfo><Unknown id=\"abc\"/><Tags>custom</Tags><Summary>old</Summary></ComicInfo>".getBytes());
            out.closeEntry();
        }
        assertThrows(ComicMetadata.Conflict.class,()->ComicMetadata.updateXml(book,"changed","other"));
        assertTrue(ComicMetadata.updateXml(book,"old","你 & 我"));
        assertFalse(ComicMetadata.updateXml(book,"old","你 & 我"));
        assertEquals("你 & 我",ComicMetadata.readSummary(book));
        try(var zip=new ZipFile(book.toFile())) {
            assertArrayEquals(new byte[]{4,5,6},zip.getInputStream(zip.getEntry("page1.jpg")).readAllBytes());
            String xml=new String(zip.getInputStream(zip.getEntry("ComicInfo.xml")).readAllBytes());
            assertTrue(xml.contains("Unknown") && xml.contains("custom"));
        }
        assertTrue(ComicMetadata.updateXml(book,"你 & 我","old"));
        assertEquals("old",ComicMetadata.readSummary(book));
    }

    @Test void addXmlToOldArchive() throws Exception {
        Path book=temp.resolve("old.cbz");
        try(var out=new ZipOutputStream(Files.newOutputStream(book))) {
            out.putNextEntry(new ZipEntry("page1.jpg"));
            out.closeEntry();
        }
        assertTrue(ComicMetadata.updateXml(book,"","正文简介"));
        assertEquals("正文简介",ComicMetadata.readSummary(book));
    }

    @Test void readingOrderAndSampling() throws Exception {
        assertTrue(ComicArchive.orderKey("p2.jpg").compareTo(ComicArchive.orderKey("p11.jpg"))<0);
        assertEquals(List.of(1,51,100),ComicAnalysis.sample(100,3));
        assertEquals(List.of(1,2),ComicAnalysis.sample(2,24));
        var json=new ObjectMapper();
        var blocks=json.readTree("""
            {"blocks":[{"text":"left","box":[0,0,0.3,0.3]},{"text":"right","box":[0.6,0,1,0.3]}]}
            """);
        var layout=json.readTree("""
            {"regions":[{"kind":"bubble","box":[0.5,0,1,1]},{"kind":"narration","box":[0,0,0.4,1]}]}
            """);
        assertEquals("bubble right\nnarration left",ComicAnalysis.dialogue(blocks,layout));
    }
}
