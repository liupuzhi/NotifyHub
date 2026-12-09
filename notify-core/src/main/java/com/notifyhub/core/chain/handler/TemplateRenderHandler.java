package com.notifyhub.core.chain.handler;

import com.notifyhub.core.chain.SendContext;
import com.notifyhub.core.chain.SendHandler;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.model.entity.MsgTemplate;
import com.notifyhub.core.service.TemplateCacheService;
import com.notifyhub.core.service.TemplateRenderer;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 节点 2：校验模板存在与启用状态，渲染占位符并二次检查无残留。
 */
@Component
@RequiredArgsConstructor
public class TemplateRenderHandler extends SendHandler {

    private static final int TEMPLATE_ENABLED_STATUS = 1;
    private static final String SUPPORTED_CHANNELS = "SMS,EMAIL";

    private final TemplateCacheService templateCacheService;
    private final ParamCheckHandler paramCheckHandler;

    @Override
    protected void doHandle(SendContext context) {
        MsgTemplate template = templateCacheService.getByTemplateCode(context.getTemplateCode());
        if (template == null) {
            throw new BizException(ErrorCode.TEMPLATE_NOT_FOUND);
        }
        if (!Integer.valueOf(TEMPLATE_ENABLED_STATUS).equals(template.getStatus())) {
            throw new BizException(ErrorCode.TEMPLATE_DISABLED);
        }
        if (!isSupportedChannel(template.getChannelType())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "不支持的渠道类型: " + template.getChannelType());
        }

        paramCheckHandler.checkReceiverFormat(template.getChannelType(), context.getReceiver());

        String renderedContent = TemplateRenderer.render(template.getContent(), context.getReq().getParams());
        if (TemplateRenderer.containsUnresolvedPlaceholder(renderedContent)) {
            throw new BizException(ErrorCode.TEMPLATE_VAR_MISSING, "渲染后仍存在未替换的占位符");
        }

        context.setTemplate(template);
        context.setRenderedContent(renderedContent);
        proceed(context);
    }

    private boolean isSupportedChannel(String channelType) {
        if (channelType == null) {
            return false;
        }
        for (String channel : SUPPORTED_CHANNELS.split(",")) {
            if (channel.equals(channelType)) {
                return true;
            }
        }
        return false;
    }
}
