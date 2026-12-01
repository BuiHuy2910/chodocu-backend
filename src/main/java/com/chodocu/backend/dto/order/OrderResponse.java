package com.chodocu.backend.dto.order;

import com.chodocu.backend.dto.auth.UserSummaryDto;
import com.chodocu.backend.dto.product.ProductResponse;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderResponse {
    private Long id;
    private String orderCode;
    private ProductResponse product;
    private UserSummaryDto buyer;
    private UserSummaryDto seller;
    private BigDecimal offeredPrice;
    private String meetupLocation;
    private String meetupTime;
    private String buyerNote;
    private String sellerNote;
    private String status;
    private String statusLabel;
    /** Luôn "CASH": người mua thanh toán trực tiếp cho người bán. */
    private String paymentMethod;
    /** Trạng thái phí sàn: PENDING_PAYMENT | FEE_HELD | COMPLETED | WAIVED | FEE_RELEASED | CANCELLED (dữ liệu cũ: PENDING). */
    private String paymentStatus;
    /** Nhãn tiếng Việt của paymentStatus, ví dụ "Đã giữ phí sàn", "Miễn phí sàn". */
    private String paymentStatusLabel;
    /** Luôn "SELLER": phí sàn do người bán chịu. */
    private String feePayer;
    private BigDecimal platformFeeRate;
    private BigDecimal platformFeeAmount;
    /** Người bán thực nhận = offeredPrice - platformFeeAmount. */
    private BigDecimal finalSellerAmount;
    /** Người mua trả trực tiếp cho người bán = offeredPrice. */
    private BigDecimal finalBuyerAmount;
    private String cancelReason;
    private String disputeReason;
    /** Ngày giờ dễ đọc theo giờ Việt Nam. */
    private String createdAt;
    private String updatedAt;
    private String completedAt;
    /** Cùng các thời điểm trên nhưng dạng ISO giờ UTC (app dùng các trường này). */
    private String createdAtIso;
    private String updatedAtIso;
    private String completedAtIso;
}
