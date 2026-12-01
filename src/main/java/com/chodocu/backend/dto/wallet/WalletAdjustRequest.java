package com.chodocu.backend.dto.wallet;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;

/** Admin nạp (CREDIT) hoặc trừ (DEBIT) tiền ví của một tài khoản. */
@Data
public class WalletAdjustRequest {
    @NotBlank(message = "Vui lòng chọn loại điều chỉnh")
    @Pattern(regexp = "(?i)^(CREDIT|DEBIT)$", message = "Loại điều chỉnh chỉ có thể là CREDIT (nạp) hoặc DEBIT (trừ)")
    private String direction;

    @NotNull(message = "Vui lòng nhập số tiền")
    @DecimalMin(value = "1000", message = "Số tiền tối thiểu 1.000đ")
    @DecimalMax(value = "50000000", message = "Số tiền tối đa 50.000.000đ mỗi lần")
    private BigDecimal amount;

    @NotBlank(message = "Vui lòng nhập lý do (bắt buộc để đối soát)")
    @Size(min = 5, max = 300, message = "Lý do từ 5 đến 300 ký tự")
    private String reason;

    /** Mã do trang admin sinh cho mỗi lần mở hộp thoại: gửi lại cùng mã sẽ không cộng / trừ lần 2. */
    @Size(max = 64, message = "requestId tối đa 64 ký tự")
    private String requestId;
}
