package com.notifyhub.core.service;

import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.ReceiverFormatValidator;
import com.notifyhub.core.common.RedisKeys;
import com.notifyhub.core.model.dto.BlacklistAddReq;
import com.notifyhub.core.model.dto.BlacklistResp;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Locale;
import java.util.Set;

/**
 * 渠道级黑名单管理服务（Redis Set，Key: {@code notify:blacklist:{channelType}}）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BlacklistService {

    public static final String DEFAULT_CHANNEL = "SMS";
    private static final Set<String> SUPPORTED_CHANNELS = Set.of("SMS", "EMAIL");

    private final StringRedisTemplate stringRedisTemplate;

    /**
     * 将指定接收人加入对应渠道的 Redis Set 黑名单（幂等执行 {@code SADD}）。
     */
    public BlacklistResp addToBlacklist(BlacklistAddReq req) {
        if (req == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请求参数不能为空");
        }
        String channelType = normalizeChannelType(req.getChannelType());
        String receiver = normalizeAndValidateReceiver(channelType, req.getReceiver());

        Long added;
        try {
            added = stringRedisTemplate.opsForSet().add(RedisKeys.blacklistKey(channelType), receiver);
        } catch (RuntimeException ex) {
            log.error("写入黑名单 Redis Set 失败: channelType={}, receiver={}", channelType, receiver, ex);
            throw new BizException(ErrorCode.SYSTEM_ERROR, "写入黑名单失败");
        }

        boolean changed = added != null && added > 0;
        log.info("接收人已加入黑名单: channelType={}, receiver={}, newlyAdded={}",
                channelType, receiver, changed);
        return BlacklistResp.builder()
                .channelType(channelType)
                .receiver(receiver)
                .blacklisted(true)
                .changed(changed)
                .build();
    }

    private String normalizeChannelType(String channelType) {
        if (!StringUtils.hasText(channelType)) {
            return DEFAULT_CHANNEL;
        }
        String normalized = channelType.trim().toUpperCase(Locale.ROOT);
        if (!SUPPORTED_CHANNELS.contains(normalized)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "channelType仅支持SMS或EMAIL");
        }
        return normalized;
    }

    private String normalizeAndValidateReceiver(String channelType, String receiver) {
        if (!StringUtils.hasText(receiver)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "receiver不能为空");
        }
        String normalized = receiver.trim();
        ReceiverFormatValidator.validate(channelType, normalized);
        return normalized;
    }
}
