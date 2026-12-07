package com.checker.dto;

/**
 * 单个画廊的源站读取请求，不接收任意页面或接口地址。
 *
 * @param gid        画廊 GID
 * @param token      画廊 URL 中的访问 token
 * @param galleryUrl 画廊详情页 URL
 * @param kind       需要读取的内容类型
 */
public record GallerySourceRequest(long gid, String token, String galleryUrl, Kind kind) {
    /** 需要读取的源站内容类型。 */
    public enum Kind {
        /** 标签信息。 */
        TAGS,
        /** 封面指纹。 */
        COVER
    }
}
