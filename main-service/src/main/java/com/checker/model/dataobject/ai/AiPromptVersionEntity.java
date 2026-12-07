package com.checker.model.dataobject.ai;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

/**
 * 保存某个 AI 用途使用过的提示词版本，方便追溯任务当时采用的提示词。
 */
@Data
@TableName("ai_prompt_versions")
public class AiPromptVersionEntity {
    /** 主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** AI 用途标识，如标签翻译、视觉复核。 */
    private String useCase;
    /** 同一用途下的提示词版本号，从 1 递增。 */
    private Integer version;
    /** 提示词正文。 */
    private String prompt;
    /** 是否为该用途的默认提示词。 */
    private Boolean isDefault;
    /** 创建时间。 */
    private Date createdAt;
}
