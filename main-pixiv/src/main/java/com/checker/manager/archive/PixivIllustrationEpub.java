package com.checker.manager.archive;

import com.checker.common.temporal.pixiv.PixivCrawlActivity.Illustration;
import org.springframework.stereotype.Component;
import org.w3c.dom.*;
import org.xml.sax.InputSource;

import javax.imageio.ImageIO;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.LongFunction;
import com.checker.common.temporal.pixiv.PixivCrawlActivity.IllustrationLayout;
import static com.checker.manager.archive.PixivSourceAlignment.TOKEN;
import java.util.zip.*;

/** Only the EPUB 2 structure produced by PixivEpubPackager is eligible for rewriting. */
@Component
public class PixivIllustrationEpub {
    private static final String OPF = "OEBPS/content.opf";
    private static final int MB = 1024 * 1024;
    public static final class SourceMismatch extends Exception {
        public final int expected, local;
        SourceMismatch(int chapter, int expected, int local) {
            super("第 " + chapter + " 章正文或插图位置不一致（原站 " + expected + " 处，本地 " + local + " 处），已保留原文件");
            this.expected = expected;
            this.local = local;
        }
    }
    public record Report(int images, int missing, int chapters) {}
    private record Slot(Node node, String marker, String href, int start, int end) {}
    private record Asset(String href, String type) {}

    public Report inspect(Path file, List<Long> novels) throws Exception {
        return inspect(file, novels, null);
    }

    public Report inspect(Path file, List<Long> novels, LongFunction<IllustrationLayout> layout) throws Exception {
        return process(file, novels, null, null, null, layout);
    }

    public Report repair(Path file, List<Long> novels, Path output, LongFunction<List<Illustration>> source,
                         PixivEpubPackager.ImageLoader loader) throws Exception {
        return repair(file, novels, output, source, loader, null);
    }

    public Report repair(Path file, List<Long> novels, Path output, LongFunction<List<Illustration>> source,
                         PixivEpubPackager.ImageLoader loader, LongFunction<IllustrationLayout> layout) throws Exception {
        Report before = process(file, novels, output, source, loader, layout);
        Report after = inspect(output, novels, layout);
        if (before.images() != after.images() || after.missing() != 0)
            throw new IOException("修复后的插图校验失败");
        return before;
    }

    private Report process(Path file, List<Long> novels, Path output, LongFunction<List<Illustration>> source,
                           PixivEpubPackager.ImageLoader loader, LongFunction<IllustrationLayout> layout) throws Exception {
        boolean write = output != null;
        try (ZipFile zip = new ZipFile(file.toFile());
             ZipOutputStream out = write ? new ZipOutputStream(Files.newOutputStream(output)) : null) {
            if (zip.size() > 15000 || zip.stream().map(ZipEntry::getName).distinct().count() != zip.size()
                    || zip.stream().anyMatch(e -> e.getSize() < 0 || e.getSize() > 32L * MB)
                    || zip.stream().mapToLong(ZipEntry::getSize).sum() > 5L * 1024 * MB)
                throw new IOException("EPUB 条目重复或超过检查上限");
            var pages = zip.stream().map(ZipEntry::getName)
                    .filter(s -> s.matches("OEBPS/chapter-[0-9]+\\.xhtml")).sorted().toList();
            if (pages.isEmpty() || pages.size() != novels.size()
                    || pages.size() != zip.stream().filter(e -> e.getName().endsWith(".xhtml")).count())
                throw new IOException("EPUB 章节与书架不一致");
            Document opf = xml(bytes(zip, OPF));
            Element manifest = (Element) opf.getElementsByTagNameNS("*", "manifest").item(0);
            if (manifest == null) throw new IOException("EPUB 缺少资源清单");
            Map<String, Element> entries = new HashMap<>();
            NodeList items = manifest.getElementsByTagNameNS("*", "item");
            for (int i = 0; i < items.getLength(); i++) {
                Element item = (Element) items.item(i);
                if (entries.put(item.getAttribute("href"), item) != null) throw new IOException("资源清单路径重复");
            }
            Set<String> replaced = new HashSet<>();
            Map<String, String> types = new HashMap<>();
            Map<String, Asset> downloads = new HashMap<>();
            if (write) {
                ZipEntry mime = zip.getEntry("mimetype");
                if (mime == null || mime.getMethod() != ZipEntry.STORED) throw new IOException("无效的 EPUB 类型");
                out.putNextEntry(new ZipEntry(mime));
                out.write(bytes(zip, "mimetype"));
                out.closeEntry();
                replaced.add("mimetype");
                replaced.add(OPF);
            }

            int images = 0, missing = 0, affected = 0;
            for (int i = 0; i < pages.size(); i++) {
                String page = pages.get(i);
                Document doc = xml(bytes(zip, page));
                Node body = doc.getElementsByTagNameNS("*", "body").item(0);
                if (body == null) throw new IOException("章节正文缺失");
                if (layout != null) {
                    try { PixivSourceAlignment.align(body, layout.apply(novels.get(i))); }
                    catch (PixivSourceAlignment.Changed changed) {
                        throw new SourceMismatch(i + 1, changed.sourceCount, changed.localCount);
                    }
                }
                List<Slot> slots = new ArrayList<>();
                collect(body, slots);
                images += slots.size();
                List<Integer> bad = new ArrayList<>();
                for (int j = 0; j < slots.size(); j++) {
                    Slot slot = slots.get(j);
                    String href = slot.href();
                    if (href == null) { bad.add(j); continue; }
                    if (!types.containsKey(href)) {
                        String type = "";
                        if (href.matches("images/[\\w.-]+") && zip.getEntry("OEBPS/" + href) != null) {
                            try { type = imageType(bytes(zip, "OEBPS/" + href)); }
                            catch (IOException ignored) { /* broken source requires a fresh image */ }
                        }
                        types.put(href, type);
                    }
                    String type = types.get(href);
                    if (type.isEmpty() || !entries.containsKey(href) || !type.equals(entries.get(href).getAttribute("media-type")))
                        bad.add(j);
                }
                if (bad.isEmpty()) continue;
                missing += bad.size();
                affected++;
                if (!write) continue;

                long novelId = novels.get(i);
                List<Illustration> remote = null;
                String originalText = TOKEN.matcher(body.getTextContent()).replaceAll("");
                // Work backwards so inline markers in the same text node keep their offsets.
                for (int index = bad.size() - 1; index >= 0; index--) {
                    int pos = bad.get(index);
                    Slot slot = slots.get(pos);
                    String href = slot.href();
                    if (href != null && !types.get(href).isEmpty()) {
                        register(manifest, entries, new Asset(href, types.get(href)));
                        continue;
                    }
                    if (remote == null) remote = source.apply(novelId);
                    String marker = slot.marker();
                    Illustration ref;
                    if (marker != null) {
                        ref = remote.stream().filter(r -> marker.equals(r.marker())).findFirst()
                                .orElseThrow(() -> new IOException("原作已移除插图"));
                    } else {
                        if (remote.size() != slots.size()) throw new IOException("原作插图顺序已变化，无法安全匹配");
                        for (int k = 0; k < slots.size(); k++) {
                            String known = slots.get(k).marker();
                            if (known != null && !known.equals(remote.get(k).marker()))
                                throw new IOException("原作插图标记已变化");
                        }
                        ref = remote.get(pos);
                    }
                    if (ref.url() == null || ref.url().isBlank()) throw new IOException("Pixiv 未提供插图地址");
                    Asset asset = downloads.get(ref.url());
                    if (asset == null) {
                        var pic = loader.load(ref.url());
                        String type = imageType(pic.bytes());
                        String name = "images/repair-" + UUID.randomUUID() + "." + type.substring(6);
                        asset = new Asset(name, type);
                        put(out, "OEBPS/" + name, pic.bytes());
                        register(manifest, entries, asset);
                        downloads.put(ref.url(), asset);
                    }
                    if (href != null && href.startsWith("images/") && entries.containsKey(href)) {
                        manifest.removeChild(entries.remove(href));
                        replaced.add("OEBPS/" + href);
                    }
                    substitute(slot, asset.href());
                }
                if (!originalText.equals(body.getTextContent())) throw new IOException("正文校验失败");
                put(out, page, serialize(doc));
                replaced.add(page);
            }
            if (write) {
                put(out, OPF, serialize(opf));
                for (ZipEntry e : Collections.list(zip.entries())) {
                    if (!replaced.contains(e.getName())) put(out, e.getName(), bytes(zip, e.getName()));
                }
            }
            return new Report(images, missing, affected);
        }
    }

    private static void collect(Node node, List<Slot> slots) {
        if (node instanceof Element el && "img".equals(el.getLocalName())) {
            slots.add(new Slot(el, null, el.getAttribute("src"), 0, 0));
        } else if (node instanceof Text text) {
            var matches = TOKEN.matcher(text.getData());
            while (matches.find()) slots.add(new Slot(text, matches.group(1), null, matches.start(), matches.end()));
        } else {
            for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling()) collect(child, slots);
        }
    }

    private static void substitute(Slot slot, String href) {
        Element img;
        if (slot.node() instanceof Text text) {
            Node parent = text.getParentNode();
            Text suffix = text.splitText(slot.end());
            text.deleteData(slot.start(), slot.end() - slot.start());
            img = text.getOwnerDocument().createElementNS(parent.getNamespaceURI(), "img");
            img.setAttribute("style", "max-width:100%;height:auto");
            img.setAttribute("alt", "Pixiv illustration");
            parent.insertBefore(img, suffix);
        } else img = (Element) slot.node();
        img.setAttribute("src", href);
    }

    private static void register(Element manifest, Map<String, Element> entries, Asset asset) {
        Element item = entries.computeIfAbsent(asset.href(), key -> {
            Element tag = manifest.getOwnerDocument().createElementNS(manifest.getNamespaceURI(), "item");
            tag.setAttribute("id", "repair-" + UUID.randomUUID());
            tag.setAttribute("href", key);
            manifest.appendChild(tag);
            return tag;
        });
        item.setAttribute("media-type", asset.type());
    }

    private static byte[] bytes(ZipFile zip, String path) throws IOException {
        ZipEntry entry = zip.getEntry(path);
        if (entry == null) throw new IOException("EPUB 缺少文件");
        try (InputStream in = zip.getInputStream(entry)) {
            byte[] raw = in.readNBytes((int) entry.getSize() + 1);
            CRC32 crc = new CRC32();
            crc.update(raw);
            if (raw.length != entry.getSize() || crc.getValue() != entry.getCrc()) throw new IOException("EPUB 校验失败");
            return raw;
        }
    }

    private static void put(ZipOutputStream out, String path, byte[] data) throws IOException {
        out.putNextEntry(new ZipEntry(path));
        out.write(data);
        out.closeEntry();
    }

    private static Document xml(byte[] raw) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        factory.setAttribute("jdk.xml.maxElementDepth", 128);
        factory.setExpandEntityReferences(false);
        var builder = factory.newDocumentBuilder();
        builder.setEntityResolver((pub, sys) -> new InputSource(new StringReader("")));
        return builder.parse(new ByteArrayInputStream(raw));
    }

    private static byte[] serialize(Document doc) throws Exception {
        var factory = TransformerFactory.newInstance();
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
        var out = new ByteArrayOutputStream();
        var transformer = factory.newTransformer();
        transformer.setOutputProperty("method", "xml");
        transformer.transform(new DOMSource(doc), new StreamResult(out));
        return out.toByteArray();
    }

    private static String imageType(byte[] data) throws IOException {
        if (data == null || data.length < 12 || data.length > 20 * MB) throw new IOException("图片大小异常");
        try (var in = new javax.imageio.stream.MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
            var readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) throw new IOException("无法识别图片");
            var reader = readers.next();
            try {
                reader.setInput(in);
                var format = reader.getFormatName().toLowerCase(Locale.ROOT);
                if (!Set.of("jpeg", "png", "gif").contains(format)) throw new IOException("图片格式不受支持");
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || (long) width * height > 100_000_000L)
                    throw new IOException("图片尺寸异常");
                var param = reader.getDefaultReadParam();
                int scale = Math.max(1, Math.max(width, height) / 1024);
                param.setSourceSubsampling(scale, scale, 0, 0);
                reader.addIIOReadWarningListener((src, warning) -> { throw new IllegalArgumentException(); });
                reader.read(0, param).flush();
                return "image/" + format;
            } finally { reader.dispose(); }
        } catch (RuntimeException e) { throw new IOException("插图无法解码"); }
    }
}
