package com.chodocu.backend.entity;

import com.chodocu.backend.enums.Role;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(name = "users")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class User {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String email;

    @Column(nullable = false)
    private String password;

    @Column(nullable = false)
    private String fullName;

    /** Cột cũ (mã định danh trước đây), không còn dùng: giữ lại để khớp bảng users. */
    private String studentId;

    private String phone;

    @Column(length = 1000)
    private String avatarUrl;

    /** Khu vực của người dùng (Tỉnh / Thành phố -> Phường / Xã). Có thể null với tài khoản cũ chưa cập nhật. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "province_id")
    private Province province;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ward_id")
    private Ward ward;

    private String dormArea;

    @Column(length = 500)
    private String bio;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    private Role role = Role.STUDENT;

    /** Cột cũ, không còn dùng: app đã bỏ bước xác thực email (giữ lại để khớp bảng users). */
    @Builder.Default
    private Boolean verifiedStudent = true;

    @Builder.Default
    private Boolean active = true;

    @Builder.Default
    private Double rating = 5.0;

    @Builder.Default
    private Integer completedDeals = 0;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
