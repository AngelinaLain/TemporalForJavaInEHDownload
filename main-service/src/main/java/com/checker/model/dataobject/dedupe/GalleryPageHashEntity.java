package com.checker.model.dataobject.dedupe;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

/**
 * 保存画廊抽样页的感知哈希、中心区域哈希和画质信息，避免重复读取归档计算。
 */
@Data
@TableName("eh_gallery_page_hashes")
public class GalleryPageHashEntity {
    /** 主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 画廊 GID。 */
    private Long gid;
    /** 页序号，从 0 开始。 */
    private Integer pageIndex;
    /** 页文件名。 */
    private String pageName;
    /** 图片来源，区分归档文件与封面。 */
    private String source;
    /** 整页感知哈希。 */
    private String perceptualHash;
    /** 中心区域感知哈希。 */
    private String centerHash;
    /** 画质评分。 */
    private Integer quality;
    /** 图片宽度（像素）。 */
    private Integer width;
    /** 图片高度（像素）。 */
    private Integer height;
    /** 哈希算法版本。 */
    private Integer algorithmVersion;
    /** 创建时间。 */
    private Date createdAt;
    /** 更新时间。 */
    private Date updatedAt;
}
