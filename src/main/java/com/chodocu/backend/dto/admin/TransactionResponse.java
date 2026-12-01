package com.chodocu.backend.dto.admin;

import lombok.*;
import java.math.BigDecimal;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TransactionResponse {
    private Long id;
    private Long orderId;
    private String orderCode;
    /** Luôn là CASH: người mua thanh toán trực tiếp cho người bán. */
    private String paymentMethod;
    private String productTitle;
    private String buyerName;
    private String sellerName;
    private BigDecimal transactionAmount;
    private BigDecimal platformFeeRate;
    private BigDecimal platformFeeAmount;
    private BigDecimal sellerReceiveAmount;
    /** Cột cũ của sổ doanh thu (dòng bị loại khỏi doanh thu); hiện luôn false vì sàn không còn hoàn tiền đơn. */
    private Boolean refunded;
    private String createdAt;
}
