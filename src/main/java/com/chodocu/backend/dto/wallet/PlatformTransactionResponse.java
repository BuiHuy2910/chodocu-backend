package com.chodocu.backend.dto.wallet;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/** 1 dòng sổ cái ví doanh thu sàn. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PlatformTransactionResponse {
    private Long id;
    /** FEE_INCOME (thu phí sàn khi đơn hoàn tất). */
    private String type;
    private String typeLabel;
    /** Số tiền sàn thu vào (dương). */
    private BigDecimal amount;
    private BigDecimal balanceBefore;
    private BigDecimal balanceAfter;
    private Long orderId;
    private String orderCode;
    /** Người bán bị trừ phí. */
    private Long userId;
    private String userName;
    private String userEmail;
    private String actorName;
    private String description;
    private String createdAt;
    private String createdAtIso;
}
