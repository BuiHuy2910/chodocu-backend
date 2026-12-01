package com.chodocu.backend.enums;

/**
 * Phương thức thanh toán giữa người mua và người bán.
 * Sàn chỉ là trung gian kết nối: hai bên tự thanh toán trực tiếp cho nhau (tiền mặt hoặc chuyển khoản),
 * sàn không giữ tiền hộ. Thanh toán qua ví (WALLET / Escrow) đã bị bỏ: ví chỉ dùng để nạp tiền,
 * đủ điều kiện đăng tin và trả phí sàn của người bán.
 */
public enum PaymentMethod {
    /** Thanh toán trực tiếp giữa hai bên; phí sàn trừ vào ví người bán khi đơn hoàn tất. */
    CASH
}
