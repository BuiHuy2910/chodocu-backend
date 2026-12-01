package com.chodocu.backend.dto.wallet;

import lombok.Data;

import java.math.BigDecimal;

/**
 * Payload dự phòng cho webhook tự động (SePay / Casso / ngân hàng).
 * Hỗ trợ đọc linh hoạt các trường phổ biến:
 * - SePay: transferAmount, content, referenceCode / id, transferType ("in")
 * - Casso / chung: amount, description, transactionId
 */
@Data
public class VietQrWebhookPayload {
    private String depositCode;
    private String content;
    private String description;
    private BigDecimal transferAmount;
    private BigDecimal amount;
    private String referenceCode;
    private String transactionId;
    private String transferType;

    public BigDecimal resolveAmount() {
        return transferAmount != null ? transferAmount : amount;
    }

    public String resolveContent() {
        if (depositCode != null && !depositCode.isBlank()) return depositCode;
        if (content != null && !content.isBlank()) return content;
        return description;
    }

    public String resolveReference() {
        if (referenceCode != null && !referenceCode.isBlank()) return referenceCode;
        return transactionId;
    }
}
