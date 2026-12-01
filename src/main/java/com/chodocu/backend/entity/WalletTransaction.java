package com.chodocu.backend.entity;

import com.chodocu.backend.enums.WalletTxType;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "wallet_transactions")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class WalletTransaction {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private WalletTxType type;

    @Column(nullable = false, precision = 15, scale = 0)
    private BigDecimal amount;

    @Column(nullable = false, precision = 15, scale = 0)
    private BigDecimal balanceBefore;

    @Column(nullable = false, precision = 15, scale = 0)
    private BigDecimal balanceAfter;

    @Column(length = 30)
    private String referenceType;

    private Long referenceId;

    @Column(length = 500)
    private String description;

    /** Phí sàn đang giữ trước / sau bút toán (null với các dòng cũ trước khi có cột này). */
    @Column(precision = 15, scale = 0)
    private BigDecimal lockedBefore;

    @Column(precision = 15, scale = 0)
    private BigDecimal lockedAfter;

    /** Người thực hiện (admin khi duyệt nạp / điều chỉnh số dư / xử lý đơn thay); null = người dùng hoặc hệ thống. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "actor_id")
    private User actor;

    /** Khóa chống ghi trùng cho thao tác admin (bấm 2 lần / gửi lại request). */
    @Column(length = 64, unique = true)
    private String idempotencyKey;

    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
    }
}
