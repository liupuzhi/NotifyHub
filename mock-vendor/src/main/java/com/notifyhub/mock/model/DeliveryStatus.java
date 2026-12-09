package com.notifyhub.mock.model;

/**
 * 模拟供应商侧短信投递结果状态。
 */
public final class DeliveryStatus {

    /** 已受理，尚未产生最终送达结果 */
    public static final int PENDING = 0;

    /** 已送达用户终端 */
    public static final int DELIVERED = 1;

    /** 运营商投递失败 */
    public static final int FAILED = 2;

    public static final String CODE_NOT_FOUND = "NOT_FOUND";
    public static final String CODE_PENDING = "PENDING";
    public static final String CODE_DELIVERED = "DELIVERED";
    public static final String CODE_FAILED = "FAILED";

    private DeliveryStatus() {
    }

    /**
     * 将数据库数值状态转换为对外查单协议字符串。
     */
    public static String toCode(Integer status) {
        if (status == null) {
            return CODE_PENDING;
        }
        return switch (status) {
            case DELIVERED -> CODE_DELIVERED;
            case FAILED -> CODE_FAILED;
            default -> CODE_PENDING;
        };
    }
}
