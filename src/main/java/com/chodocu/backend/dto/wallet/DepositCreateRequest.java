package com.chodocu.backend.dto.wallet;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;

@Data
public class DepositCreateRequest {
    @NotNull(message = "Vui lòng nhập số tiền nạp")
    @DecimalMin(value = "10000", message = "Số tiền nạp tối thiểu 10.000đ")
    @DecimalMax(value = "50000000", message = "Số tiền nạp tối đa 50.000.000đ mỗi lần")
    private BigDecimal amount;
}
