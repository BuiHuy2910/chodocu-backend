package com.chodocu.backend.controller;

import com.chodocu.backend.dto.ApiResponse;
import com.chodocu.backend.dto.location.ProvinceDto;
import com.chodocu.backend.dto.location.WardDto;
import com.chodocu.backend.service.LocationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.List;

/**
 * Danh sách khu vực công khai (khách chưa đăng nhập cũng xem được để chọn khi đăng ký).
 * Dữ liệu hành chính gần như không đổi nên cho phép cache dài ở trình duyệt / CDN; phía server đã cache trong RAM.
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class LocationController {

    private static final CacheControl PUBLIC_CACHE = CacheControl.maxAge(Duration.ofHours(1))
            .cachePublic()
            .staleWhileRevalidate(Duration.ofHours(24));

    private final LocationService locationService;

    @GetMapping("/provinces")
    public ResponseEntity<ApiResponse<List<ProvinceDto>>> getProvinces() {
        return ResponseEntity.ok()
                .cacheControl(PUBLIC_CACHE)
                .body(ApiResponse.ok("Danh sách Tỉnh / Thành phố", locationService.getProvinces()));
    }

    @GetMapping("/provinces/{provinceId}/wards")
    public ResponseEntity<ApiResponse<List<WardDto>>> getWards(@PathVariable Long provinceId) {
        return ResponseEntity.ok()
                .cacheControl(PUBLIC_CACHE)
                .body(ApiResponse.ok("Danh sách Phường / Xã", locationService.getWards(provinceId)));
    }
}
