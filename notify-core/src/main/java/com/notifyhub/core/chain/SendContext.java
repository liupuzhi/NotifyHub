package com.notifyhub.core.chain;

import com.notifyhub.core.model.dto.MessageSendReq;
import com.notifyhub.core.model.entity.MsgTemplate;
import lombok.Data;

/**
 * 责任链上下文，在各节点之间传递解析结果与最终投递所需数据。
 */
@Data
public class SendContext {

    /** 原始请求，已做过首尾去空格 */
    private final MessageSendReq req;

    /** 上游业务防重 ID */
    private String bizId;

    /** 模板编码 */
    private String templateCode;

    /** 接收人 */
    private String receiver;

    /** 命中的模板 */
    private MsgTemplate template;

    /** 渲染后的最终文案 */
    private String renderedContent;

    /** 预估短信计费条数 */
    private int smsSegments;

    /** 生成的中台全局消息 ID */
    private String messageId;

    public SendContext(MessageSendReq req) {
        this.req = req;
    }

    public String getChannelType() {
        return template == null ? null : template.getChannelType();
    }

    public Integer getPriority() {
        return template == null ? null : template.getPriority();
    }
}
