package com.chodocu.backend.entity;

import com.chodocu.backend.enums.DepositStatus;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "wallet_deposit_requests")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class WalletDepositRequest {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Column(nullable = false, unique = true, length = 40)
    private String depositCode;

    @Column(nullable = false, precision = 15, scale = 0)
    private BigDecimal amount;

    @Column(nullable = false, length = 20)
    @Builder.Default
    private String bankCode = "MB";

    @Column(nullable = false, length = 40)
    @Builder.Default
    private String accountNo = "8603042005";

    @Column(nullable = false, length = 120)
    @Builder.Default
    private String accountName = "HOANG LONG NGU";

    @Column(nullable = false, length = 120)
    private String transferContent;

    @Column(nullable = false, length = 1000)
    private String qrUrl;

    @Column(length = 1000)
    private String proofImageUrl;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    @Builder.Default
    private DepositStatus status = DepositStatus.PENDING;

    private LocalDateTime userConfirmedAt;

    @Column(length = 500)
    private String adminNote;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "approved_by")
    private User approvedBy;

    private LocalDateTime approvedAt;

    @Column(length = 120)
    private String providerRef;

    /** Số tiền thực tế đã cộng vào ví (có thể khác số yêu cầu nếu người dùng chuyển thiếu / dư). */
    @Column(precision = 15, scale = 0)
    private BigDecimal creditedAmount;

    private LocalDateTime expiresAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
