package com.chodocu.backend.repository;

import com.chodocu.backend.entity.Ward;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface WardRepository extends JpaRepository<Ward, Long> {

    /** Các phường / xã của một tỉnh (chưa sắp xếp; LocationService sắp theo thứ tự chữ cái tiếng Việt). */
    List<Ward> findByProvinceId(Long provinceId);

    /** Phường / xã này có thuộc đúng tỉnh đã chọn không (dùng kiểm tra cặp khu vực). */
    boolean existsByIdAndProvinceId(Long id, Long provinceId);
}
