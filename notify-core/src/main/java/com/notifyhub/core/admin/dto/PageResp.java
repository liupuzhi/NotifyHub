package com.notifyhub.core.admin.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 统一管理端分页响应结构。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PageResp<T> {

    private List<T> records;
    private long total;
    private long page;
    private long size;
    private long pages;

    public static <T> PageResp<T> of(List<T> records, long total, long page, long size) {
        long safeSize = Math.max(1L, size);
        long pages = (total + safeSize - 1L) / safeSize;
        return PageResp.<T>builder()
                .records(records)
                .total(total)
                .page(page)
                .size(safeSize)
                .pages(pages)
                .build();
    }
}
