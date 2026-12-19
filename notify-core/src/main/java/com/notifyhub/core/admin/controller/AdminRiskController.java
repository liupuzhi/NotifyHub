package com.notifyhub.core.admin.controller;

import com.notifyhub.core.admin.dto.AdminBlacklistBatchReq;
import com.notifyhub.core.admin.dto.AdminBlacklistBatchResp;
import com.notifyhub.core.admin.dto.AdminBlacklistListResp;
import com.notifyhub.core.admin.dto.AdminRiskCheckReq;
import com.notifyhub.core.admin.dto.AdminRiskCheckResp;
import com.notifyhub.core.admin.dto.AdminRiskRulesResp;
import com.notifyhub.core.common.BizException;
import com.notifyhub.core.common.ErrorCode;
import com.notifyhub.core.common.ReceiverFormatValidator;
import com.notifyhub.core.common.RedisKeys;
import com.notifyhub.core.common.Result;
import com.notifyhub.core.model.dto.BlacklistAddReq;
import com.notifyhub.core.model.dto.BlacklistResp;
import com.notifyhub.core.risk.SensitiveWordFilter;
import com.notifyhub.core.risk.SmsBillingCalculator;
import com.notifyhub.core.service.BlacklistService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 管理端风控规则（敏感词/短信计费试测）与渠道黑名单接口。
 */
@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
public class AdminRiskController {

    private static final Set<String> SUPPORTED_CHANNELS = Set.of("SMS", "EMAIL");

    private final BlacklistService blacklistService;
    private final StringRedisTemplate stringRedisTemplate;
    private final SensitiveWordFilter sensitiveWordFilter;
    private final SmsBillingCalculator smsBillingCalculator;

    @Value("${notify.blacklist.skip-high-priority:true}")
    private boolean blacklistSkipHighPriority;

    @GetMapping("/blacklist")
    public Result<AdminBlacklistListResp> listBlacklist(
            @RequestParam(value = "channelType", defaultValue = "SMS") String channelType,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "50") int size) {
        String channel = normalizeChannel(channelType);
        int safePage = Math.max(1, page);
        int safeSize = Math.min(200, Math.max(1, size));

        String redisKey = RedisKeys.blacklistKey(channel);
        List<String> allMembers = scanSetMembers(redisKey);
        long totalInChannel = allMembers.size();

        String normalizedKeyword = StringUtils.hasText(keyword)
                ? keyword.trim().toLowerCase(Locale.ROOT)
                : null;
        List<String> filtered = allMembers.stream()
                .filter(member -> normalizedKeyword == null
                        || member.toLowerCase(Locale.ROOT).contains(normalizedKeyword))
                .sorted(Comparator.naturalOrder())
                .toList();

        long total = filtered.size();
        int fromIndex = (int) Math.min((long) (safePage - 1) * safeSize, total);
        int toIndex = (int) Math.min((long) fromIndex + safeSize, total);
        List<String> slice = filtered.subList(fromIndex, toIndex);
        long pages = (total + safeSize - 1L) / safeSize;

        return Result.success(AdminBlacklistListResp.builder()
                .channelType(channel)
                .skipHighPriority(blacklistSkipHighPriority)
                .totalInChannel(totalInChannel)
                .records(slice)
                .total(total)
                .page(safePage)
                .size(safeSize)
                .pages(pages)
                .build());
    }

    @PostMapping("/blacklist")
    public Result<BlacklistResp> addToBlacklist(@Valid @RequestBody BlacklistAddReq req) {
        return Result.success(blacklistService.addToBlacklist(req));
    }

    @PostMapping("/blacklist/batch")
    public Result<AdminBlacklistBatchResp> batchAddToBlacklist(@Valid @RequestBody AdminBlacklistBatchReq req) {
        String channel = normalizeChannel(req.getChannelType());
        Set<String> uniqueReceivers = new LinkedHashSet<>();
        for (String raw : req.getReceivers()) {
            if (StringUtils.hasText(raw)) {
                uniqueReceivers.add(raw.trim());
            }
        }
        if (uniqueReceivers.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请提供至少一个有效接收人");
        }
        if (uniqueReceivers.size() > 500) {
            throw new BizException(ErrorCode.BAD_REQUEST, "单次批量拉黑上限为 500 条");
        }

        int added = 0;
        int existed = 0;
        List<String> invalid = new ArrayList<>();
        for (String receiver : uniqueReceivers) {
            if (!ReceiverFormatValidator.isValid(channel, receiver)) {
                invalid.add(receiver);
                continue;
            }
            BlacklistAddReq itemReq = new BlacklistAddReq();
            itemReq.setChannelType(channel);
            itemReq.setReceiver(receiver);
            BlacklistResp resp = blacklistService.addToBlacklist(itemReq);
            if (resp.isChanged()) {
                added++;
            } else {
                existed++;
            }
        }

        return Result.success(AdminBlacklistBatchResp.builder()
                .channelType(channel)
                .requestedCount(uniqueReceivers.size())
                .addedCount(added)
                .existedCount(existed)
                .invalidCount(invalid.size())
                .invalidReceivers(invalid)
                .build());
    }

    @DeleteMapping("/blacklist")
    public Result<BlacklistResp> removeFromBlacklist(
            @RequestParam("receiver") String receiver,
            @RequestParam(value = "channelType", defaultValue = "SMS") String channelType) {
        return Result.success(blacklistService.removeFromBlacklist(receiver, channelType));
    }

    @GetMapping("/risk/rules")
    public Result<AdminRiskRulesResp> getRiskRules() {
        int maxSegments = smsBillingCalculator.getMaxSegments();
        int singleMax = smsBillingCalculator.getSingleSegmentMaxLength();
        int multiUnit = smsBillingCalculator.getMultiSegmentUnitLength();
        int maxLength = maxSegments <= 1 ? singleMax : maxSegments * multiUnit;
        return Result.success(AdminRiskRulesResp.builder()
                .sensitiveWords(sensitiveWordFilter.getWords())
                .singleSegmentMaxLength(singleMax)
                .multiSegmentUnitLength(multiUnit)
                .maxSmsSegments(maxSegments)
                .maxSmsLength(maxLength)
                .blacklistSkipHighPriority(blacklistSkipHighPriority)
                .build());
    }

    @PostMapping("/risk/check")
    public Result<AdminRiskCheckResp> checkRisk(@Valid @RequestBody AdminRiskCheckReq req) {
        String channel = normalizeChannel(req.getChannelType());
        String content = req.getContent();
        int charCount = content.length();
        int segments = smsBillingCalculator.estimateSegments(content);
        boolean exceedsBilling = "SMS".equals(channel) && smsBillingCalculator.exceedsLimit(segments);

        String firstHit = sensitiveWordFilter.firstHit(content);
        List<AdminRiskCheckResp.HitSpan> hits = sensitiveWordFilter.findHits(content).stream()
                .map(hit -> AdminRiskCheckResp.HitSpan.builder()
                        .word(hit.word())
                        .start(hit.start())
                        .end(hit.end())
                        .build())
                .toList();

        boolean passed = firstHit == null && !exceedsBilling;
        return Result.success(AdminRiskCheckResp.builder()
                .channelType(channel)
                .charCount(charCount)
                .smsSegments(segments)
                .maxSmsSegments(smsBillingCalculator.getMaxSegments())
                .exceedsBillingLimit(exceedsBilling)
                .firstSensitiveWord(firstHit)
                .sensitiveHits(hits)
                .passed(passed)
                .build());
    }

    private String normalizeChannel(String channelType) {
        String normalized = StringUtils.hasText(channelType) ? channelType.trim().toUpperCase(Locale.ROOT) : "SMS";
        if (!SUPPORTED_CHANNELS.contains(normalized)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "channelType仅支持SMS或EMAIL");
        }
        return normalized;
    }

    private List<String> scanSetMembers(String key) {
        List<String> result = new ArrayList<>();
        ScanOptions options = ScanOptions.scanOptions().count(200).build();
        try (Cursor<String> cursor = stringRedisTemplate.opsForSet().scan(key, options)) {
            if (cursor != null) {
                while (cursor.hasNext()) {
                    result.add(cursor.next());
                }
            }
        }
        return result;
    }
}
