package com.chodocu.backend.dto.product;

import com.chodocu.backend.dto.auth.UserSummaryDto;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProductResponse {
    private Long id;
    private String title;
    private String description;
    private BigDecimal price;
    private BigDecimal originalPrice;
    private Boolean isFree;
    private Boolean isUrgent;
    private String condition;
    private String conditionLabel;
    private String conditionNote;
    private String passReason;
    /** Địa điểm giao dịch cụ thể do người bán tự nhập (có thể null). */
    private String pickupSpot;
    private String status;
    private String rejectReason;
    private Integer viewCount;
    private Integer favoriteCount;
    private Boolean isFavorited;
    private Long categoryId;
    private String categoryName;
    private String categoryIcon;
    /** Khu vực của tin (có thể null với tin cũ chưa có khu vực). */
    private Long provinceId;
    private String provinceName;
    private Long wardId;
    private String wardName;
    private UserSummaryDto seller;
    private List<String> imageUrls;
    private String createdAt;
    /** Thời điểm đăng dạng ISO (2026-11-16T10:20:30) để app tự định dạng. */
    private String createdAtIso;
    private String timeAgo;
}
