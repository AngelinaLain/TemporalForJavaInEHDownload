package com.checker.service.activity.rss;
import com.checker.dao.rss.RssStore;
import com.checker.manager.rss.RssFeedClient;
import com.checker.service.rss.RssRuntime;
import com.checker.shared.Constants;
import com.checker.dto.RssSearchItem;
import com.checker.dto.SearchOptions;
import io.temporal.spring.boot.ActivityImpl;
import org.springframework.stereotype.Component;
import java.util.List;
/**
 * RSS 活动接口的实现，把各步骤直接委托给存储、抓取客户端与运行时调度器。
 */
@Component
@ActivityImpl(taskQueues=Constants.TASK_QUEUE)
public class RssActivitiesImpl implements RssActivities {
    private final RssStore store;
    private final RssFeedClient feed;
    private final RssRuntime runtime;
    /**
     * 注入 RSS 存储、抓取客户端与运行时组件。
     *
     * @param store   RSS 持久化存储
     * @param feed    RSS 订阅源抓取客户端
     * @param runtime RSS 调度运行时
     */
    public RssActivitiesImpl(RssStore store,RssFeedClient feed,RssRuntime runtime) {this.store=store;this.feed=feed;this.runtime=runtime;}
    /** 触发一次 RSS 轮询调度。 */
    public void rssTick(){runtime.tick();}
    /**
     * 读取指定订阅在给定修订版本上的运行时快照。
     *
     * @param id 订阅 ID
     * @param revision 修订版本
     * @return 运行时快照
     */
    public RssStore.Snapshot rssLoad(String id,int revision){return store.load(id,revision);}
    /**
     * 开始一次新的运行记录。
     *
     * @param run 运行 ID
     * @param s 订阅快照
     */
    public void rssBeginRun(String run,RssStore.Snapshot s){store.beginRun(run,s);}
    /**
     * 调用源站抓取一次搜索结果。
     *
     * @param options 搜索参数
     * @return 抓取到的条目列表
     */
    public List<RssSearchItem> rssFetch(SearchOptions options){return feed.fetch(options);}
    /**
     * 记录抓取结果并返回新增条目数。
     *
     * @param s 订阅快照
     * @param items 抓取到的条目
     * @return 新增条目数
     */
    public int rssRecord(RssStore.Snapshot s,List<RssSearchItem> items){return store.record(s,items);}
    /**
     * 进入扫描阶段并返回更新后的快照。
     *
     * @param s 订阅快照
     * @return 扫描阶段的快照
     */
    public RssStore.Snapshot rssBeginScan(RssStore.Snapshot s){return store.beginScan(s);}
    /**
     * 保存扫描进度检查点。
     *
     * @param s 订阅快照
     * @param cursor 分页游标
     * @param complete 是否已经扫描完成
     * @param pages 已扫描页数
     */
    public void rssCheckpoint(RssStore.Snapshot s,String cursor,boolean complete,int pages){store.checkpoint(s,cursor,complete,pages);}
    /**
     * 结束本次运行并写入统计与错误信息。
     *
     * @param run 运行 ID
     * @param s 订阅快照
     * @param count 命中条目数
     * @param pages 扫描页数
     * @param error 失败原因，成功时为空
     */
    public void rssFinish(String run,RssStore.Snapshot s,int count,int pages,String error){store.finish(run,s,count,pages,error);}
}
