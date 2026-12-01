package com.chodocu.backend.enums;

/**
 * Loại bút toán trong sổ cái ví.
 * Quy ước: {@code amount} = thay đổi của số dư KHẢ DỤNG (balance_after - balance_before);
 * thay đổi phí đang giữ được ghi ở locked_before / locked_after.
 * Tiền chỉ vào ví qua nạp VietQR (TOPUP) và admin cộng tiền (ADMIN_CREDIT); chỉ ra khỏi ví qua phí sàn
 * (PLATFORM_FEE) và admin trừ tiền (ADMIN_DEBIT). Không có rút tiền, sàn không giữ tiền hộ giữa người mua và người bán.
 */
public enum WalletTxType {
    /** + Nạp tiền VietQR được duyệt (admin hoặc webhook). */
    TOPUP,
    /** − Người bán chấp nhận đơn: giữ trước phí sàn (chuyển từ khả dụng sang đang giữ). */
    FEE_HOLD,
    /** + Đơn bị hủy / từ chối sau khi đã giữ phí: trả lại phí về số dư khả dụng. */
    FEE_RELEASE,
    /** Phí sàn khi đơn hoàn tất: trừ từ phí đã giữ (0 trên số dư khả dụng) hoặc trừ thẳng số dư (−). */
    PLATFORM_FEE,
    /** + Admin nạp / cộng tiền thủ công (bắt buộc lý do). */
    ADMIN_CREDIT,
    /** − Admin trừ tiền điều chỉnh (bắt buộc lý do). */
    ADMIN_DEBIT
}
