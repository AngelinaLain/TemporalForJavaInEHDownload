package com.checker.dedupe;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

/** 统一 DINOv2 的全页缩放；CLIP 保持纵横比，交给模型执行中心裁剪。 */
public final class VisualThumbnail {
    private VisualThumbnail() {}

    public static BufferedImage resize(BufferedImage source, int width, int height) {
        BufferedImage resized = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = resized.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        return resized;
    }

    public static BufferedImage decode(byte[] data, long maxPixels) throws IOException {
        try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IllegalArgumentException("无法解码抽样页");
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if ((long) w * h > maxPixels) throw new IllegalArgumentException("抽样页超过像素限制");
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        }
    }

    public static byte[] png(BufferedImage source, boolean clip) throws IOException {
        int w = source.getWidth(), h = source.getHeight();
        double scale = Math.min(1D, 512D / Math.max(w, h));
        BufferedImage resized = resize(source,
                clip ? Math.max(1, (int) Math.round(w * scale)) : 224,
                clip ? Math.max(1, (int) Math.round(h * scale)) : 224);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(resized, "png", bytes);
        return bytes.toByteArray();
    }
}
