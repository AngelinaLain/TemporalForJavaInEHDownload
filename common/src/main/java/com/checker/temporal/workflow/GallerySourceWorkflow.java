package com.checker.temporal.workflow;

import com.checker.dto.GallerySourceRequest;
import com.checker.dto.GallerySourceResult;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/** 供主服务请求抓取节点读取单个画廊的标签或封面指纹。 */
@WorkflowInterface
public interface GallerySourceWorkflow {
    /**
     * 读取单个画廊的标签或封面指纹。
     *
     * @param request 源站读取请求，包含画廊 GID、token 与读取类型
     * @return 源站读取结果，包含标签与封面指纹
     */
    @WorkflowMethod
    GallerySourceResult collect(GallerySourceRequest request);
}
