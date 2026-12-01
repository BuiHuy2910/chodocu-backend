package com.chodocu.backend.entity;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "transactions")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Transaction {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "order_id", nullable = false)
    private OrderRequest order;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "buyer_id", nullable = false)
    private User buyer;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "seller_id", nullable = false)
    private User seller;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "product_id", nullable = false)
    private Product product;

    @Column(nullable = false, precision = 15, scale = 0)
    private BigDecimal transactionAmount;

    @Column(nullable = false, precision = 5, scale = 4)
    private BigDecimal platformFeeRate;

    @Column(nullable = false, precision = 15, scale = 0)
    private BigDecimal platformFeeAmount;

    @Column(nullable = false, precision = 15, scale = 0)
    private BigDecimal sellerReceiveAmount;

    /**
     * Cột cũ: dòng bị loại khỏi doanh thu. Sàn không còn hoàn tiền đơn nên luôn false với dữ liệu mới;
     * các báo cáo doanh thu vẫn lọc refunded = false để an toàn với dữ liệu cũ.
     */
    @Column(nullable = false)
    @Builder.Default
    private Boolean refunded = false;

    private LocalDateTime refundedAt;

    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        if (refunded == null) {
            refunded = false;
        }
    }
}
