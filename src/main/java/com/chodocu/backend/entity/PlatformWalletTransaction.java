package com.chodocu.backend.entity;

import com.chodocu.backend.enums.PlatformTxType;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** Sổ cái ví doanh thu sàn: mỗi dòng là 1 lần sàn thu phí sàn của 1 đơn hoàn tất. */
@Entity
@Table(name = "platform_wallet_transactions")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlatformWalletTransaction {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private PlatformTxType type;

    /** Số tiền sàn thu vào (luôn dương). */
    @Column(nullable = false, precision = 15, scale = 0)
    private BigDecimal amount;

    @Column(nullable = false, precision = 15, scale = 0)
    private BigDecimal balanceBefore;

    @Column(nullable = false, precision = 15, scale = 0)
    private BigDecimal balanceAfter;

    private Long orderId;

    @Column(length = 20)
    private String orderCode;

    /** Người bán bị trừ phí. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id")
    private User user;

    /** Admin thao tác (hoàn tất đơn thay); null = người dùng tự hoàn tất đơn. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "actor_id")
    private User actor;

    @Column(length = 500)
    private String description;

    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
    }
}
