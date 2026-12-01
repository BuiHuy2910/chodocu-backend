package com.chodocu.backend.dto.wallet;

import lombok.*;

import java.math.BigDecimal;
import java.util.List;

/**
 * Ví của người dùng. Ví chỉ để nạp tiền (VietQR), đủ điều kiện đăng tin bán và trả phí sàn của người bán;
 * không dùng để thanh toán đơn hàng và không rút về ngân hàng.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WalletSummaryResponse {
    /** Số dư khả dụng (dùng được ngay: điều kiện đăng bài, giữ phí sàn khi chấp nhận đơn). */
    private BigDecimal balance;
    /** Phí sàn đang giữ ở các đơn người bán đã chấp nhận (trừ hẳn khi hoàn tất, trả lại khi đơn bị hủy). */
    private BigDecimal lockedBalance;
    /** balance + lockedBalance. */
    private BigDecimal totalBalance;

    /** Tài khoản nhận tiền nạp VietQR. */
    private String bankCode;
    private String bankName;
    private String accountNo;
    private String accountName;

    /** 10 lệnh nạp gần nhất (mọi trạng thái). */
    private List<DepositResponse> recentDeposits;
    /**
     * @deprecated tên cũ của {@link #recentDeposits} (cùng nội dung), giữ để bản app cũ không bị lỗi.
     */
    @Deprecated
    private List<DepositResponse> pendingDeposits;

    private List<WalletTransactionResponse> recentTransactions;

    /** Số dư khả dụng tối thiểu để được đăng bài bán (0 = không yêu cầu). */
    private BigDecimal minBalanceToPost;
    /** Số dư hiện tại đã đủ điều kiện đăng bài bán chưa. */
    private Boolean canPostListing;
    /** Thời gian hiệu lực của mã QR nạp tiền (phút). */
    private Integer depositExpireMinutes;
}
