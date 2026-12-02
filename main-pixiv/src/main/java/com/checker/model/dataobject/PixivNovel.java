package com.checker.model.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;
import java.util.List;

@Data
@TableName("pixiv_novels")
public class PixivNovel {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long novelId;
    private Long seriesId;
    private String seriesTitle;
    private Integer seriesOrder;
    private String title;
    private String authorId;
    private String authorName;
    private String caption;
    private String tags;
    private Integer textLength;
    private String coverUrl;
    private String status;
    private String archivePath;
    private String komgaBookId;
    private String lastError;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    @TableField(exist = false)
    private String sourceUrl;
    @TableField(exist = false)
    private String komgaUrl;
    @TableField(exist = false)
    private List<String> collectionNames;
}
