package com.chodocu.backend.dto.location;

/** Một Phường / Xã trong danh sách chọn khu vực (GET /api/provinces/{provinceId}/wards). */
public record WardDto(Long id, String name) {
}
