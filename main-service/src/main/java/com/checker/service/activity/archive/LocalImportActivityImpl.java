package com.checker.service.activity.archive;

import com.checker.shared.Constants;
import io.temporal.activity.Activity;
import io.temporal.failure.ApplicationFailure;
import io.temporal.spring.boot.ActivityImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 保留本地导入的活动名称和任务队列，向导入服务传递当前活动上下文。 */
@RequiredArgsConstructor
@Component
@ActivityImpl(taskQueues = Constants.TASK_QUEUE)
public class LocalImportActivityImpl implements LocalImportActivity {
    private final LocalImportService imports;

    /**
     * 锁定当前画廊工作目录后复用或续传归档，校验并注入元数据，上传成功再更新位置和清理缓存。
     *
     * @param downloadUrl 下载地址
     * @param gid 画廊 GID
     * @param sizeMb 源站给出的归档大小，单位 MB
     * @throws ApplicationFailure 画廊记录不存在、创建本地工作目录失败、上传群晖失败或本地下载/导入失败时抛出
     */
    @Override
    public void localDownloadAndImport(String downloadUrl, Long gid, Double sizeMb) {
        imports.run(downloadUrl, gid, sizeMb, Activity.getExecutionContext());
    }
}
