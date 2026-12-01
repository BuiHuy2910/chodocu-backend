package com.chodocu.backend.dto.wallet;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/** Ví doanh thu sàn (thu nhập admin). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PlatformWalletResponse {
    /** Số dư hiện tại = tổng phí sàn đã thu. */
    private BigDecimal balance;
    private BigDecimal totalIncome;
    private Long incomeCount;
    private String updatedAt;
}
