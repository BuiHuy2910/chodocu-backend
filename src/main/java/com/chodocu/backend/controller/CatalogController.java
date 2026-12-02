package com.chodocu.backend.controller;

import com.chodocu.backend.dto.ApiResponse;
import com.chodocu.backend.entity.Category;
import com.chodocu.backend.repository.CategoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.List;

/** Danh mục sản phẩm công khai (khu vực nằm ở {@link LocationController}). */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class CatalogController {

    private static final long CACHE_TTL_MS = 10 * 60_000L; // 10 phút
    private static final CacheControl PUBLIC_CACHE = CacheControl.maxAge(Duration.ofMinutes(5))
            .cachePublic()
            .staleWhileRevalidate(Duration.ofMinutes(10));

    private final CategoryRepository categoryRepository;

    private volatile List<Category> cachedCategories;
    private volatile long categoriesExpireAt;

    @GetMapping("/categories")
    public ResponseEntity<ApiResponse<List<Category>>> getAllCategories() {
        long now = System.currentTimeMillis();
        List<Category> list = cachedCategories;
        if (list == null || now >= categoriesExpireAt) {
            list = List.copyOf(categoryRepository.findAll());
            cachedCategories = list;
            categoriesExpireAt = now + CACHE_TTL_MS;
        }
        return ResponseEntity.ok()
                .cacheControl(PUBLIC_CACHE)
                .body(ApiResponse.ok("Danh sách danh mục", list));
    }
}
