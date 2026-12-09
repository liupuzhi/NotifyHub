package com.notifyhub.core.risk;

import com.notifyhub.core.common.RedisKeys;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 基于 Redis Set 的渠道黑名单查询器（Key: {@code notify:blacklist:{channelType}}）。
 */
@Component
@RequiredArgsConstructor
public class BlacklistChecker {

    private final StringRedisTemplate stringRedisTemplate;

    /**
     * 判断单个接收人是否命中指定渠道黑名单。
     */
    public boolean isBlacklisted(String channelType, String receiver) {
        if (!StringUtils.hasText(channelType) || !StringUtils.hasText(receiver)) {
            return false;
        }
        return Boolean.TRUE.equals(
                stringRedisTemplate.opsForSet().isMember(RedisKeys.blacklistKey(channelType), receiver.trim()));
    }

    /**
     * 批量查询一批接收人中命中黑名单的集合（单次 Redis SMISMEMBER 往返）。
     */
    public Set<String> filterBlacklisted(String channelType, Collection<String> receivers) {
        if (!StringUtils.hasText(channelType) || receivers == null || receivers.isEmpty()) {
            return Collections.emptySet();
        }

        Set<String> uniqueCandidates = new LinkedHashSet<>();
        for (String receiver : receivers) {
            if (StringUtils.hasText(receiver)) {
                uniqueCandidates.add(receiver.trim());
            }
        }
        if (uniqueCandidates.isEmpty()) {
            return Collections.emptySet();
        }

        Map<Object, Boolean> membership = stringRedisTemplate.opsForSet()
                .isMember(RedisKeys.blacklistKey(channelType), uniqueCandidates.toArray());
        if (membership == null || membership.isEmpty()) {
            return Collections.emptySet();
        }

        Set<String> blacklisted = new HashSet<>();
        for (Map.Entry<Object, Boolean> entry : membership.entrySet()) {
            if (Boolean.TRUE.equals(entry.getValue()) && entry.getKey() != null) {
                blacklisted.add(entry.getKey().toString());
            }
        }
        return blacklisted;
    }
}
