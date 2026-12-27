package com.checker.manager.archive;

import com.checker.common.temporal.pixiv.PixivCrawlActivity.IllustrationAnchor;
import com.checker.common.temporal.pixiv.PixivCrawlActivity.IllustrationLayout;
import org.w3c.dom.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Pattern;

/** Align a single chapter in memory. No source prose is copied into the EPUB. */
final class PixivSourceAlignment {
    static final Pattern TOKEN = Pattern.compile("(?:Pixiv 图片暂不可用：)?(\\[(?:uploadedimage|pixivimage):\\d+(?:-\\d+)?\\])");
    private final StringBuilder canonical = new StringBuilder();
    private final List<Span> spans = new ArrayList<>();
    private final Map<Integer, List<String>> present = new TreeMap<>();
    private final Map<Integer, Node> pageBreaks = new HashMap<>();
    private int length;
    private record Span(Text text, int from, int to, int start, int end) {}

    static class Changed extends Exception {
        final int sourceCount, localCount;
        Changed(int source, int local) {
            super("正文或插图顺序已变化，无法安全定位");
            sourceCount = source;
            localCount = local;
        }
    }

    static void align(Node body, IllustrationLayout layout) throws Exception {
        var index = new PixivSourceAlignment();
        index.visit(body);
        index.reconcile(body, layout);
    }

    private void visit(Node node) {
        if (node instanceof Element el && "h1".equals(el.getLocalName())) return; // generated book title
        if (node instanceof Element el && "div".equals(el.getLocalName())
                && "pixiv-page-break".equals(el.getAttribute("class"))) {
            pageBreaks.put(length++, node);
            canonical.append((char) 0);
            return;
        }
        if (node instanceof Element el && "img".equals(el.getLocalName())) {
            present.computeIfAbsent(length, k -> new ArrayList<>()).add("");
        } else if (node instanceof Text text) {
            var matches = TOKEN.matcher(text.getData());
            int start = 0;
            while (matches.find()) {
                append(text, start, matches.start());
                present.computeIfAbsent(length, k -> new ArrayList<>()).add(matches.group(1));
                start = matches.end();
            }
            append(text, start, text.getLength());
        } else {
            for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling()) visit(child);
        }
    }

    private static boolean keep(int cp) {
        return cp > 31 && cp != 0x85 && !Character.isWhitespace(cp) && !Character.isSpaceChar(cp);
    }

    private void append(Text text, int from, int to) {
        int start = length;
        String data = text.getData();
        for (int i = from; i < to;) {
            int cp = data.codePointAt(i);
            if (keep(cp)) {
                canonical.appendCodePoint(cp);
                length++;
            }
            i += Character.charCount(cp);
        }
        if (length > start) spans.add(new Span(text, from, to, start, length));
    }

    private void reconcile(Node body, IllustrationLayout layout) throws Exception {
        if (layout == null || layout.anchors() == null) throw new IllegalArgumentException("原站数据缺失");
        if (layout.anchors().isEmpty() && present.isEmpty()) return;
        int local = present.values().stream().mapToInt(List::size).sum();
        int total = layout.anchors().size();
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        if (!digest.equals(layout.digest())) throw new Changed(total, local);

        TreeMap<Integer, List<String>> expected = new TreeMap<>();
        int previous = 0;
        for (IllustrationAnchor anchor : layout.anchors()) {
            if (anchor.offset() < previous || anchor.offset() > length || !TOKEN.matcher(anchor.marker()).matches())
                throw new Changed(total, local);
            previous = anchor.offset();
            expected.computeIfAbsent(previous, k -> new ArrayList<>()).add(anchor.marker());
        }
        for (var entry : present.entrySet()) {
            List<String> remote = expected.remove(entry.getKey());
            List<String> here = entry.getValue();
            // An existing image may have no marker ID. A partially missing group
            // at one offset is ambiguous, so never guess which asset survived.
            if (remote == null || remote.size() != here.size()) throw new Changed(total, local);
            for (int i = 0; i < here.size(); i++)
                if (!here.get(i).isEmpty() && !here.get(i).equals(remote.get(i))) throw new Changed(total, local);
        }
        // Descending order keeps all earlier UTF-16 indices stable after splitting a text node.
        for (var entry : expected.descendingMap().entrySet()) {
            int offset = entry.getKey();
            String markers = String.join("", entry.getValue());
            if (offset == length || pageBreaks.containsKey(offset)) {
                addParagraph(body, pageBreaks.get(offset), markers);
                continue;
            }
            Span span = spans.stream().filter(s -> s.start() <= offset && offset < s.end()).findFirst().orElseThrow();
            Node parent = span.text().getParentNode();
            if (span.start() == offset && span.from() == 0 && parent.getParentNode() == body
                    && parent.getFirstChild() == span.text()) {
                addParagraph(body, parent, markers);
                continue;
            }
            if (!"p".equals(parent.getLocalName())) throw new Changed(total, local);
            int cursor = span.from(), position = span.start();
            String data = span.text().getData();
            while (position < offset && cursor < span.to()) {
                int cp = data.codePointAt(cursor);
                if (keep(cp)) position++;
                cursor += Character.charCount(cp);
            }
            span.text().insertData(cursor, markers);
        }
    }

    private static void addParagraph(Node body, Node before, String markers) {
        Element p = body.getOwnerDocument().createElementNS(body.getNamespaceURI(), "p");
        p.setTextContent(markers);
        body.insertBefore(p, before);
    }
}
