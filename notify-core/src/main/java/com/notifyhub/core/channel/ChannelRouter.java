package com.notifyhub.core.channel;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 渠道策略路由器：按渠道类型分发到对应 {@link ChannelSender}。
 *
 * <p>启动时一次性把容器内所有策略收进查找表，新增渠道无需改动此处。</p>
 */
@Slf4j
@Component
public class ChannelRouter {

    private final Map<String, ChannelSender> senders = new HashMap<>();

    public ChannelRouter(List<ChannelSender> channelSenders) {
        for (ChannelSender sender : channelSenders) {
            ChannelSender previous = senders.put(sender.channelType(), sender);
            if (previous != null) {
                throw new IllegalStateException("渠道发送策略重复注册: " + sender.channelType());
            }
        }
        log.info("渠道发送策略注册完成: {}", senders.keySet());
    }

    /**
     * 按渠道类型获取发送策略。
     */
    public ChannelSender route(String channelType) {
        ChannelSender sender = senders.get(channelType);
        if (sender == null) {
            throw new IllegalStateException("未找到渠道发送策略: " + channelType);
        }
        return sender;
    }
}
