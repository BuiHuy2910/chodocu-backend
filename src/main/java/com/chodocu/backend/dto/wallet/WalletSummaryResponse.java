package com.chodocu.backend.dto.wallet;

import lombok.*;

import java.math.BigDecimal;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WalletSummaryResponse {
    private BigDecimal balance;
    private BigDecimal lockedBalance;
    private String bankCode;
    private String bankName;
    private String accountNo;
    private String accountName;
    private List<DepositResponse> pendingDeposits;
    private List<WalletTransactionResponse> recentTransactions;
}
