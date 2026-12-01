package com.chodocu.backend.dto.wallet;

/**
 * Kết quả xử lý 1 webhook ngân hàng.
 * duplicate = giao dịch ngân hàng này đã được xử lý trước đó (trả 200 để cổng thanh toán không gửi lại).
 */
public record WebhookResult(DepositResponse deposit, boolean duplicate, String message) {
}
