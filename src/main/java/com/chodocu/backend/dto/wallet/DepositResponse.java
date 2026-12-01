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
    /** Số tiền yêu cầu nạp (in trên mã QR). */
    private BigDecimal amount;
    /** Số tiền thực tế đã cộng vào ví (null khi chưa duyệt). */
    private BigDecimal creditedAmount;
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
    /** Tên admin đã duyệt / từ chối (chỉ trả về ở API quản trị). */
    private String approvedByName;
    private String userConfirmedAt;
    private String approvedAt;
    private String expiresAt;
    private String createdAt;
    private String createdAtIso;
    private String expiresAtIso;
    private String userConfirmedAtIso;
    private String approvedAtIso;
}
