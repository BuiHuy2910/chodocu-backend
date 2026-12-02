package com.chodocu.backend.dto.location;

/** Một Tỉnh / Thành phố trong danh sách chọn khu vực (GET /api/provinces). */
public record ProvinceDto(Long id, String name) {
}
