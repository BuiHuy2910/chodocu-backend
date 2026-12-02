package com.chodocu.backend.dto.wallet;

import lombok.*;

import java.math.BigDecimal;

/** Một dòng trong danh sách ví ở trang quản trị (kèm đối chiếu phí sàn đang giữ khi xem 1 người). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminWalletResponse {
    private Long userId;
    private String fullName;
    private String email;
    private String phone;
    private String role;
    private Boolean active;
    /** Khu vực của chủ ví (có thể null với tài khoản cũ chưa cập nhật). */
    private String provinceName;
    private String wardName;
    private BigDecimal balance;
    private BigDecimal lockedBalance;
    private BigDecimal totalBalance;
    private String updatedAt;

    // --- Chỉ có khi xem chi tiết 1 ví ---
    /** Phí sàn đang giữ ở các đơn người bán đã chấp nhận (chưa hoàn tất / hủy). */
    private BigDecimal feeHeld;
    /** lockedBalance có khớp phí sàn đang giữ không (false = cần kiểm tra dữ liệu). */
    private Boolean lockedConsistent;
    /** Số dư khả dụng có đủ điều kiện đăng bài bán không. */
    private Boolean canPostListing;
}
