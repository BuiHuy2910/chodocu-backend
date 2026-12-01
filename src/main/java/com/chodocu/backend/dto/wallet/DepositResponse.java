package com.chodocu.backend.dto.wallet;

import lombok.*;

import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DepositResponse {
    private Long id;
    private Long userId;
    private String userName;
    private String userEmail;
    private String depositCode;
    private BigDecimal amount;
    private String bankCode;
    private String bankName;
    private String accountNo;
    private String accountName;
    private String transferContent;
    private String qrUrl;
    private String proofImageUrl;
    private String status;
    private String statusLabel;
    private String adminNote;
    private String providerRef;
    private String userConfirmedAt;
    private String approvedAt;
    private String expiresAt;
    private String createdAt;
    private String createdAtIso;
    private String expiresAtIso;
}
