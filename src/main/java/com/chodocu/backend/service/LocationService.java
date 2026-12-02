package com.chodocu.backend.service;

import com.chodocu.backend.dto.location.ProvinceDto;
import com.chodocu.backend.dto.location.WardDto;
import com.chodocu.backend.entity.Province;
import com.chodocu.backend.entity.Ward;
import com.chodocu.backend.exception.BadRequestException;
import com.chodocu.backend.exception.ResourceNotFoundException;
import com.chodocu.backend.repository.ProvinceRepository;
import com.chodocu.backend.repository.WardRepository;
import com.chodocu.backend.util.VietnameseOrder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Khu vực 2 cấp: Tỉnh / Thành phố -> Phường / Xã.
 * - Danh sách cho app (GET /api/provinces, /api/provinces/{id}/wards): sắp theo thứ tự chữ cái tiếng Việt MỘT LẦN
 *   rồi giữ trong RAM (dữ liệu hành chính gần như không đổi nên TTL dài).
 * - Kiểm tra cặp (tỉnh, phường / xã) khi đăng ký, sửa hồ sơ và đăng / sửa tin.
 */
@Service
@RequiredArgsConstructor
public class LocationService {

    /** Dữ liệu chỉ đổi khi chạy lại location_migration.sql: gọi {@link #invalidateCache()} hoặc đợi hết TTL. */
    private static final long CACHE_TTL_MS = 6 * 60 * 60_000L; // 6 giờ

    private static final Comparator<ProvinceDto> PROVINCE_ORDER =
            Comparator.comparing(ProvinceDto::name, VietnameseOrder.BY_NAME).thenComparing(ProvinceDto::id);
    private static final Comparator<WardDto> WARD_ORDER =
            Comparator.comparing(WardDto::name, VietnameseOrder.BY_NAME).thenComparing(WardDto::id);

    /** Cặp (Tỉnh / Thành phố, Phường / Xã) đã kiểm tra hợp lệ, dùng để gán vào người dùng / tin đăng. */
    public record ResolvedLocation(Province province, Ward ward) {
    }

    private final ProvinceRepository provinceRepository;
    private final WardRepository wardRepository;

    private volatile Cached<List<ProvinceDto>> provinceCache;
    private final Map<Long, Cached<List<WardDto>>> wardCache = new ConcurrentHashMap<>();

    // ----------------------------------------------------------------
    // Kiểm tra cặp khu vực
    // ----------------------------------------------------------------

    /**
     * Cả tỉnh và phường / xã đều bắt buộc, phải tồn tại và phường / xã phải thuộc đúng tỉnh đã chọn.
     * Thiếu id -> 400, id không tồn tại -> 404, sai cặp -> 400.
     */
    @Transactional(readOnly = true)
    public ResolvedLocation requireValidLocation(Long provinceId, Long wardId) {
        if (provinceId == null) {
            throw new BadRequestException("Vui lòng chọn Tỉnh / Thành phố");
        }
        if (wardId == null) {
            throw new BadRequestException("Vui lòng chọn Phường / Xã");
        }
        Province province = provinceRepository.findById(provinceId)
                .orElseThrow(() -> new ResourceNotFoundException("Tỉnh / Thành phố không tồn tại"));
        Ward ward = wardRepository.findById(wardId)
                .orElseThrow(() -> new ResourceNotFoundException("Phường / Xã không tồn tại"));
        if (!wardRepository.existsByIdAndProvinceId(wardId, provinceId)) {
            throw new BadRequestException("Phường / Xã không thuộc Tỉnh / Thành phố đã chọn");
        }
        return new ResolvedLocation(province, ward);
    }

    // ----------------------------------------------------------------
    // Danh sách cho app (đã sắp xếp + cache)
    // ----------------------------------------------------------------

    public List<ProvinceDto> getProvinces() {
        long now = System.currentTimeMillis();
        Cached<List<ProvinceDto>> hit = provinceCache;
        if (hit != null && now < hit.expiresAt()) {
            return hit.value();
        }
        List<ProvinceDto> list = provinceRepository.findAllByOrderByNameAsc().stream()
                .map(p -> new ProvinceDto(p.getId(), p.getName()))
                .sorted(PROVINCE_ORDER)
                .toList();
        if (!list.isEmpty()) { // chưa có dữ liệu (chưa chạy migration) thì không giữ danh sách rỗng trong cache
            provinceCache = new Cached<>(list, now + CACHE_TTL_MS);
        }
        return list;
    }

    /** Phường / xã của một tỉnh; tỉnh không tồn tại -> 404. */
    public List<WardDto> getWards(Long provinceId) {
        if (provinceId == null) {
            throw new ResourceNotFoundException("Không tìm thấy Tỉnh / Thành phố");
        }
        long now = System.currentTimeMillis();
        Cached<List<WardDto>> hit = wardCache.get(provinceId);
        if (hit != null && now < hit.expiresAt()) {
            return hit.value();
        }
        if (!provinceRepository.existsById(provinceId)) {
            throw new ResourceNotFoundException("Không tìm thấy Tỉnh / Thành phố");
        }
        List<WardDto> list = wardRepository.findByProvinceId(provinceId).stream()
                .map(w -> new WardDto(w.getId(), w.getName()))
                .sorted(WARD_ORDER)
                .toList();
        if (!list.isEmpty()) {
            wardCache.put(provinceId, new Cached<>(list, now + CACHE_TTL_MS));
        }
        return list;
    }

    /** Xóa cache danh sách (sau khi nạp lại dữ liệu khu vực). */
    public void invalidateCache() {
        provinceCache = null;
        wardCache.clear();
    }

    private record Cached<T>(T value, long expiresAt) {
    }
}
