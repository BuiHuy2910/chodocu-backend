package com.chodocu.backend.enums;

public enum PaymentMethod {
    /** Gặp mặt thanh toán tiền mặt; phí sàn trừ vào ví người bán khi hoàn tất. */
    CASH,
    /** Thanh toán qua ví (tạm giữ Escrow lúc đặt mua, giải ngân cho người bán khi người mua xác nhận đã nhận hàng). */
    WALLET
}
