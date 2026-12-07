package com.checker.dao.dedupe;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** 按统一的小端字节顺序保存和恢复浮点向量，读取时核对字节长度与维度是否一致。 */
public final class EmbeddingCodec {
    private EmbeddingCodec() {
    }

    /**
     * 把每个浮点数按四字节写成二进制，供数据库保存。
     *
     * @param values 浮点向量
     * @return 小端序的二进制字节数组
     * @throws IllegalArgumentException 向量为空时抛出
     */
    public static byte[] encode(float[] values) {
        if (values == null || values.length == 0) throw new IllegalArgumentException("向量不能为空");
        ByteBuffer buffer = ByteBuffer.allocate(values.length * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        for (float value : values) buffer.putFloat(value);
        return buffer.array();
    }

    /**
     * 校验二进制长度后还原浮点向量，拒绝与声明维度不符的数据。
     *
     * @param bytes      小端序的二进制字节数组
     * @param dimensions 向量维度
     * @return 还原后的浮点向量
     * @throws IllegalArgumentException 字节长度与维度不一致时抛出
     */
    public static float[] decode(byte[] bytes, int dimensions) {
        if (bytes == null || dimensions <= 0 || bytes.length != dimensions * Float.BYTES) {
            throw new IllegalArgumentException("向量二进制长度与维度不一致");
        }
        ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        float[] values = new float[dimensions];
        for (int i = 0; i < dimensions; i++) values[i] = buffer.getFloat();
        return values;
    }
}
