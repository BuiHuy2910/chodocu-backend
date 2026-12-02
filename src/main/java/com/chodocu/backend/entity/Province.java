package com.chodocu.backend.entity;

import jakarta.persistence.*;
import lombok.*;

/**
 * Tỉnh / Thành phố (34 đơn vị hành chính cấp tỉnh sau ngày 1/7/2025).
 * id chính là mã hành chính chính thức nên KHÔNG tự sinh; dữ liệu được nạp bằng location_migration.sql.
 * name là tên ngắn để hiển thị (bỏ tiền tố "Tỉnh " / "Thành phố ", riêng Hồ Chí Minh là "TP. Hồ Chí Minh").
 */
@Entity
@Table(name = "provinces")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Province {
    @Id
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;
}
