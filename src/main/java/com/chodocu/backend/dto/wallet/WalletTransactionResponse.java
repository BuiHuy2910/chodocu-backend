package com.chodocu.backend.dto.wallet;

import lombok.*;

import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WalletTransactionResponse {
    private Long id;
    /** TOPUP | FEE_HOLD | FEE_RELEASE | PLATFORM_FEE | ADMIN_CREDIT | ADMIN_DEBIT */
    private String type;
    private String typeLabel;
    /** Thay đổi số dư khả dụng (dương = cộng, âm = trừ, 0 = chỉ thay đổi phí đang giữ). */
    private BigDecimal amount;
    private BigDecimal balanceBefore;
    private BigDecimal balanceAfter;
    /** Phí sàn đang giữ trước / sau (null với giao dịch cũ). */
    private BigDecimal lockedBefore;
    private BigDecimal lockedAfter;
    private String referenceType;
    private Long referenceId;
    private String description;
    /** Tên admin thực hiện (chỉ trả về ở API quản trị). */
    private String actorName;
    private String createdAt;
    private String createdAtIso;
}
