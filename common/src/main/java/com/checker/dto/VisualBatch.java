package com.checker.dto;

/** 一次请求只接受同一模型版本、按输入顺序返回的一组单位向量。 */
public record VisualBatch(String model, String version, int dimension, float[][] vectors) {
    public void validate(String expectedVersion, int expectedDimension, int count) {
        if (model == null || model.isBlank() || model.length() > 100 || !expectedVersion.equals(version)
                || dimension != expectedDimension || vectors == null || vectors.length != count) {
            throw new IllegalStateException("向量批次的模型版本、维度或数量异常");
        }
        for (float[] row : vectors) {
            if (row == null || row.length != dimension) throw new IllegalStateException("向量维度异常");
            double norm = 0;
            for (float v : row) norm += (double) v * v;
            if (!Double.isFinite(norm) || Math.abs(norm - 1) > 0.001) {
                throw new IllegalStateException("模型返回无效单位向量");
            }
        }
    }
}
