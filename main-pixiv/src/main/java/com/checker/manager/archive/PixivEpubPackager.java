package com.checker.manager.archive;

import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * EPUB 2 打包器，生成带 OPF 元数据、NCX 导航与合法 XHTML 章节的电子书。
 */
@Component
public class PixivEpubPackager {
    /** 正文中的章节标题标记，形如 {@code [chapter:标题]}。 */
    private static final Pattern CHAPTER = Pattern.compile("\\[chapter:([^]\\r\\n]{1,200})\\]");
    /** 正文中的图片占位标记，形如 {@code [pixivimage:123]}。 */
    private static final Pattern IMAGE = Pattern.compile("\\[(?:uploadedimage|pixivimage):\\d+(?:-\\d+)?\\]");
    /** XHTML 命名空间。 */
    private static final String XHTML = "http://www.w3.org/1999/xhtml";

    /**
     * 打包 EPUB，但不下载正文内嵌图片。
     *
     * @param novels    待打包的章节列表
     * @param title     书名
     * @param cover     封面字节，可为 {@code null}
     * @param coverType 封面 MIME 类型
     * @return 临时 EPUB 文件路径，由调用方负责删除
     * @throws IOException 图片下载或打包失败时抛出
     */
    public Path packageBook(List<PixivCrawlActivity.Novel> novels, String title, byte[] cover, String coverType)
            throws IOException {
        return packageBook(novels, title, cover, coverType, url -> {
            throw new IOException("内嵌图片下载器不可用");
        });
    }

    /**
     * 打包 EPUB，并通过 {@link ImageLoader} 下载正文内嵌图片。
     *
     * @param novels      待打包的章节列表
     * @param title       书名
     * @param cover       封面字节，可为 {@code null}
     * @param coverType   封面 MIME 类型
     * @param imageLoader 内嵌图片下载器
     * @return 临时 EPUB 文件路径，由调用方负责删除
     * @throws IllegalArgumentException 章节列表为空时抛出
     * @throws IOException              内嵌图片过多、为空、类型不支持或打包失败时抛出
     */
    public Path packageBook(List<PixivCrawlActivity.Novel> novels, String title, byte[] cover, String coverType,
                            ImageLoader imageLoader) throws IOException {
        if (novels == null || novels.isEmpty()) throw new IllegalArgumentException("没有可打包的小说");
        Path temp = Files.createTempFile("pixiv-book-", ".epub");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(temp))) {
            byte[] mime = "application/epub+zip".getBytes(StandardCharsets.US_ASCII);
            CRC32 crc = new CRC32();
            crc.update(mime);
            ZipEntry first = new ZipEntry("mimetype");
            first.setMethod(ZipEntry.STORED);
            first.setSize(mime.length);
            first.setCompressedSize(mime.length);
            first.setCrc(crc.getValue());
            zip.putNextEntry(first);
            zip.write(mime);
            zip.closeEntry();
            put(zip, "META-INF/container.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
                    "<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">" +
                    "<rootfiles><rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/>" +
                    "</rootfiles></container>");
            List<Page> pages = new ArrayList<>();
            Map<String, Image> images = new LinkedHashMap<>();
            int counter = 0;
            for (PixivCrawlActivity.Novel novel : novels) {
                String heading = novel.title();
                String filename = String.format("chapter-%04d.xhtml", ++counter);
                pages.add(new Page(filename, heading));
                Map<String, String> references = new LinkedHashMap<>();
                Matcher marker = IMAGE.matcher(novel.content());
                while (marker.find()) {
                    String key = marker.group();
                    String url = novel.embeddedImages() == null ? null : novel.embeddedImages().get(key);
                    if (url == null) continue;
                    Image image = images.get(url);
                    if (image == null) {
                        if (images.size() >= 200) throw new IOException("EPUB 内嵌图片数量过多");
                        PixivCoverClient.Cover downloaded = imageLoader.load(url);
                        if (downloaded.bytes() == null || downloaded.bytes().length == 0)
                            throw new IOException("内嵌图片内容为空：" + key);
                        String extension = switch (downloaded.type()) {
                            case "image/jpeg" -> "jpg";
                            case "image/png" -> "png";
                            case "image/gif" -> "gif";
                            default -> throw new IOException("不支持的内嵌图片类型");
                        };
                        String name = String.format("images/image-%04d.%s", images.size() + 1, extension);
                        put(zip, "OEBPS/" + name, downloaded.bytes());
                        image = new Image(name, downloaded.type());
                        images.put(url, image);
                    }
                    references.put(key, image.name());
                }
                put(zip, "OEBPS/" + filename, xhtml(heading, novel.content(), references));
            }
            String coverName = null;
            if (cover != null && cover.length > 0 && ("image/jpeg".equals(coverType) || "image/png".equals(coverType))) {
                coverName = "image/png".equals(coverType) ? "cover.png" : "cover.jpg";
                put(zip, "OEBPS/" + coverName, cover);
            }
            String uid = UUID.nameUUIDFromBytes((firstKey(novels.get(0))).getBytes(StandardCharsets.UTF_8)).toString();
            put(zip, "OEBPS/toc.ncx", ncx(title, pages, uid));
            put(zip, "OEBPS/content.opf", opf(title, novels, pages, coverName, coverType, images.values()));
            return temp;
        } catch (Exception e) {
            Files.deleteIfExists(temp);
            if (e instanceof IOException io) throw io;
            throw new IOException("EPUB 打包失败", e);
        }
    }

    private String xhtml(String title, String body, Map<String, String> images) {
        StringBuilder paragraphs = new StringBuilder();
        String[] sections = body.replace("\r\n", "\n").replace('\r', '\n').split("\\[newpage\\]", -1);
        for (int i = 0; i < sections.length; i++) {
            if (i > 0) paragraphs.append("<div class=\"pixiv-page-break\" style=\"page-break-before:always\"></div>");
            appendSection(paragraphs, sections[i], images);
        }
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                "<!DOCTYPE html PUBLIC \"-//W3C//DTD XHTML 1.1//EN\" \"http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd\">\n" +
                "<html xmlns=\"" + XHTML + "\"><head><title>" + escape(title) +
                "</title></head><body><h1>" + escape(title) + "</h1>" + paragraphs + "</body></html>";
    }

    private void appendSection(StringBuilder paragraphs, String section, Map<String, String> images) {
        Matcher marker = CHAPTER.matcher(section);
        int start = 0;
        while (marker.find()) {
            appendText(paragraphs, section.substring(start, marker.start()), images);
            paragraphs.append("<h2>").append(escape(marker.group(1))).append("</h2>");
            start = marker.end();
        }
        appendText(paragraphs, section.substring(start), images);
    }

    private void appendText(StringBuilder out, String text, Map<String, String> images) {
        for (String line : text.split("\n", -1)) {
            if (line.isBlank()) continue;
            Matcher marker = IMAGE.matcher(line);
            int start = 0;
            while (marker.find()) {
                if (marker.start() > start) out.append("<p>").append(escape(line.substring(start, marker.start()))).append("</p>");
                String name = images.get(marker.group());
                if (name == null) out.append("<p>Pixiv 图片暂不可用：").append(escape(marker.group())).append("</p>");
                else out.append("<div><img src=\"").append(escape(name))
                        .append("\" alt=\"Pixiv illustration\" /></div>");
                start = marker.end();
            }
            if (start < line.length()) out.append("<p>").append(escape(line.substring(start))).append("</p>");
        }
    }

    private String ncx(String title, List<Page> pages, String uid) {
        StringBuilder out = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
                "<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\"><head>" +
                "<meta name=\"dtb:uid\" content=\"urn:uuid:" + uid + "\"/></head><docTitle><text>")
                .append(escape(title)).append("</text></docTitle><navMap>");
        for (int i = 0; i < pages.size(); i++) {
            Page page = pages.get(i);
            out.append("<navPoint id=\"nav").append(i + 1).append("\" playOrder=\"").append(i + 1)
                    .append("\"><navLabel><text>").append(escape(page.title())).append("</text></navLabel><content src=\"")
                    .append(page.filename()).append("\"/></navPoint>");
        }
        return out.append("</navMap></ncx>").toString();
    }

    private String opf(String title, List<PixivCrawlActivity.Novel> novels, List<Page> pages,
                       String coverName, String coverType, java.util.Collection<Image> images) {
        PixivCrawlActivity.Novel first = PixivBookMetadata.aggregate(novels);
        StringBuilder out = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
                "<package xmlns=\"http://www.idpf.org/2007/opf\" unique-identifier=\"BookId\" version=\"2.0\">" +
                "<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:opf=\"http://www.idpf.org/2007/opf\">" +
                "<dc:identifier id=\"BookId\">urn:uuid:").append(UUID.nameUUIDFromBytes(
                        firstKey(first).getBytes(StandardCharsets.UTF_8))).append("</dc:identifier>")
                .append("<dc:title>").append(escape(title)).append("</dc:title><dc:creator opf:role=\"aut\">")
                .append(escape(first.authorName())).append("</dc:creator><dc:language>ja</dc:language>");
        if (first.caption() != null) out.append("<dc:description>").append(escape(first.caption())).append("</dc:description>");
        if (first.tags() != null) for (String tag : first.tags()) out.append("<dc:subject>").append(escape(tag)).append("</dc:subject>");
        if (coverName != null) out.append("<meta name=\"cover\" content=\"cover-image\"/>");
        out.append("</metadata><manifest><item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>");
        if (coverName != null) out.append("<item id=\"cover-image\" href=\"").append(coverName)
                .append("\" media-type=\"").append(coverType).append("\"/>");
        int imageIndex = 0;
        for (Image image : images) out.append("<item id=\"image-").append(++imageIndex)
                .append("\" href=\"").append(image.name()).append("\" media-type=\"")
                .append(image.type()).append("\"/>");
        for (int i = 0; i < pages.size(); i++) out.append("<item id=\"p").append(i)
                .append("\" href=\"").append(pages.get(i).filename())
                .append("\" media-type=\"application/xhtml+xml\"/>");
        out.append("</manifest><spine toc=\"ncx\">");
        for (int i = 0; i < pages.size(); i++) out.append("<itemref idref=\"p").append(i).append("\"/>");
        return out.append("</spine></package>").toString();
    }

    private static String escape(String value) {
        if (value == null) return "";
        StringBuilder xml = new StringBuilder();
        value.codePoints().filter(code -> code == 9 || code == 10 || code == 13 ||
                (code >= 0x20 && code <= 0xD7FF) || (code >= 0xE000 && code <= 0xFFFD) ||
                (code >= 0x10000 && code <= 0x10FFFF)).forEach(xml::appendCodePoint);
        return xml.toString().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }
    private static String firstKey(PixivCrawlActivity.Novel first) {
        return first.seriesId() == null ? "novel-" + first.novelId() : "series-" + first.seriesId();
    }
    private static void put(ZipOutputStream zip, String name, String data) throws IOException {
        put(zip, name, data.getBytes(StandardCharsets.UTF_8));
    }
    private static void put(ZipOutputStream zip, String name, byte[] data) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(data);
        zip.closeEntry();
    }
    /**
     * EPUB 中的一个章节页。
     *
     * @param filename 包内文件名
     * @param title    章节标题
     */
    private record Page(String filename, String title) { }
    /**
     * 已写入包内的一张图片。
     *
     * @param name 包内文件名
     * @param type MIME 类型
     */
    private record Image(String name, String type) { }
    /** 正文内嵌图片下载器。 */
    @FunctionalInterface public interface ImageLoader {
        /**
         * 下载指定地址的图片。
         *
         * @param url 图片地址
         * @return 图片字节与 MIME 类型
         * @throws IOException 下载失败时抛出
         */
        PixivCoverClient.Cover load(String url) throws IOException;
    }
}
