package com.notifyhub.core.chain.handler;

import com.notifyhub.core.chain.SendContext;
import com.notifyhub.core.chain.SendHandler;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.ReceiverFormatValidator;
import com.notifyhub.core.model.dto.MessageSendReq;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 节点 1：基础参数校验（非空 + 接收人格式按渠道匹配）。
 */
@Component
public class ParamCheckHandler extends SendHandler {

    @Override
    protected void doHandle(SendContext context) {
        MessageSendReq req = context.getReq();
        if (req == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请求参数不能为空");
        }

        String bizId = trimToNull(req.getBizId());
        String templateCode = trimToNull(req.getTemplateCode());
        String receiver = trimToNull(req.getReceiver());
        if (bizId == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "bizId不能为空");
        }
        if (templateCode == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "templateCode不能为空");
        }
        if (receiver == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "receiver不能为空");
        }

        context.setBizId(bizId);
        context.setTemplateCode(templateCode);
        context.setReceiver(receiver);
        proceed(context);
    }

    /**
     * 按渠道校验接收人格式，由渲染节点在拿到模板后调用。
     */
    public void checkReceiverFormat(String channelType, String receiver) {
        ReceiverFormatValidator.validate(channelType, receiver);
    }

    private String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
