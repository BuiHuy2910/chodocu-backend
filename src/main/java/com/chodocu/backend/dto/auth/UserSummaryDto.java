package com.chodocu.backend.dto.auth;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserSummaryDto {
    private Long id;
    private String email;
    private String fullName;
    private String phone;
    private String avatarUrl;
    /** Khu vực (đều có thể null với tài khoản cũ chưa cập nhật): Tỉnh / Thành phố và Phường / Xã. */
    private Long provinceId;
    private String provinceName;
    private Long wardId;
    private String wardName;
    private String dormArea;
    private String role;
    private String bio;
    private Boolean active;
    private Double rating;
    private Integer completedDeals;
    private String createdAt;
}
