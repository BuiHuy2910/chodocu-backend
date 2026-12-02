package com.chodocu.backend.repository;

import com.chodocu.backend.entity.Province;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface ProvinceRepository extends JpaRepository<Province, Long> {

    /** Sắp theo tên theo collation của DB; thứ tự chữ cái tiếng Việt chuẩn do LocationService sắp lại. */
    List<Province> findAllByOrderByNameAsc();
}
