package com.checker.service.activity.rss;
import com.checker.dao.rss.RssStore;
import com.checker.dto.RssSearchItem;
import com.checker.dto.SearchOptions;
import io.temporal.activity.ActivityInterface;
import java.util.List;
/**
 * RSS 订阅轮询与扫描在 Temporal 中暴露的活动集合，每个方法对应工作流的一步抓取或存储操作。
 */
@ActivityInterface
public interface RssActivities {
    /** 触发一次 RSS 轮询调度。 */
    void rssTick();
    /** 读取指定订阅在给定修订版本上的运行时快照。 */
    RssStore.Snapshot rssLoad(String id,int revision);
    /** 开始一次新的运行记录。 */
    void rssBeginRun(String run,RssStore.Snapshot s);
    /** 调用源站抓取一次搜索结果。 */
    List<RssSearchItem> rssFetch(SearchOptions options);
    /** 记录抓取结果并返回新增条目数。 */
    int rssRecord(RssStore.Snapshot s,List<RssSearchItem> items);
    /** 进入扫描阶段并返回更新后的快照。 */
    RssStore.Snapshot rssBeginScan(RssStore.Snapshot s);
    /** 保存扫描进度检查点。 */
    void rssCheckpoint(RssStore.Snapshot s,String cursor,boolean complete,int pages);
    /** 结束本次运行并写入统计与错误信息。 */
    void rssFinish(String run,RssStore.Snapshot s,int count,int pages,String error);
}
