package com.chodocu.backend.enums;

/**
 * Loại bút toán của ví doanh thu sàn (thu nhập của admin / nền tảng).
 * Mỗi bút toán luôn đi cùng một bút toán ngược chiều trên ví người dùng trong CÙNG transaction,
 * nên tổng tiền toàn hệ thống được bảo toàn.
 */
public enum PlatformTxType {
    /** Thu phí sàn khi đơn hoàn tất (ví người bán bị trừ PLATFORM_FEE tương ứng). */
    FEE_INCOME
}
