package com.notifyhub.core.service;

import com.notifyhub.core.chain.SendContext;
import com.notifyhub.core.chain.SendHandler;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.MsgStatus;
import com.notifyhub.core.mapper.MsgRecordMapper;
import com.notifyhub.core.model.dto.MessageSendReq;
import com.notifyhub.core.model.dto.MessageSendResp;
import com.notifyhub.core.model.entity.MsgRecord;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 统一消息发送服务（V2：责任链前置校验 + 异步投递）。
 */
@Service
public class MessageService {

    private final SendHandler sendChainRoot;
    private final MsgRecordMapper msgRecordMapper;

    public MessageService(@Qualifier("sendChainRoot") SendHandler sendChainRoot,
                          MsgRecordMapper msgRecordMapper) {
        this.sendChainRoot = sendChainRoot;
        this.msgRecordMapper = msgRecordMapper;
    }

    /**
     * 执行责任链完成校验、落库与异步投递，随后立刻向上游返回消息 ID。
     */
    public MessageSendResp sendMessage(MessageSendReq req) {
        SendContext context = new SendContext(req);
        sendChainRoot.handle(context);
        return new MessageSendResp(context.getMessageId(), MsgStatus.ACCEPTED);
    }

    /**
     * 按中台全局消息 ID 查询消息流水详情。
     */
    public MsgRecord getMessageById(String messageId) {
        if (!StringUtils.hasText(messageId)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "messageId不能为空");
        }
        MsgRecord record = msgRecordMapper.selectByMessageId(messageId.trim());
        if (record == null) {
            throw new BizException(ErrorCode.MESSAGE_NOT_FOUND);
        }
        return record;
    }
}
