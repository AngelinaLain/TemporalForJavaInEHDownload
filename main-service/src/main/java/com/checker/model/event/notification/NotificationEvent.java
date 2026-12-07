package com.checker.model.event.notification;

import com.checker.model.dto.notification.NotificationContext;
import org.springframework.context.ApplicationEvent;

/**
 * 承载待发送邮件的主题和内容，让工作流活动只发布事件，实际发送交给后台监听器。
 */
public class NotificationEvent extends ApplicationEvent {

    private final String subject;
    private final String content;
    private final NotificationContext context;

    /**
     * 以当前时间作为触发时间发布通知事件。
     *
     * @param source 事件来源
     * @param subject 邮件主题
     * @param content 邮件正文
     */
    public NotificationEvent(Object source, String subject, String content) {
        this(source, subject, content, NotificationContext.now());
    }

    /**
     * 携带指定通知上下文发布通知事件。
     *
     * @param source 事件来源
     * @param subject 邮件主题
     * @param content 邮件正文
     * @param context 通知上下文，为空时使用当前时间
     */
    public NotificationEvent(Object source, String subject, String content, NotificationContext context) {
        super(source);
        this.subject = subject;
        this.content = content;
        this.context = context == null ? NotificationContext.now() : context;
    }

    /**
     * 获取邮件主题。
     *
     * @return 邮件主题
     */
    public String getSubject() {
        return subject;
    }

    /**
     * 获取邮件正文。
     *
     * @return 邮件正文
     */
    public String getContent() {
        return content;
    }

    /**
     * 获取通知上下文。
     *
     * @return 通知上下文
     */
    public NotificationContext getContext() {
        return context;
    }
}
