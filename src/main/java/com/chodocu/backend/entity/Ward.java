package com.chodocu.backend.entity;

import jakarta.persistence.*;
import lombok.*;

/**
 * Phường / Xã / Đặc khu thuộc một Tỉnh / Thành phố (không còn cấp quận / huyện).
 * id là mã hành chính chính thức nên KHÔNG tự sinh; name là tên đầy đủ kèm loại đơn vị
 * ("Phường Ba Đình", "Xã Ba Vì", "Đặc khu Phú Quốc").
 */
@Entity
@Table(name = "wards")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Ward {
    @Id
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "province_id", nullable = false)
    private Province province;

    @Column(nullable = false, length = 150)
    private String name;
}
