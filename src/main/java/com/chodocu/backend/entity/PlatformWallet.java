package com.chodocu.backend.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Ví doanh thu sàn (thu nhập của admin / nền tảng) — đúng 1 dòng (id = 1).
 * Tách riêng khỏi ví cá nhân của các tài khoản admin để không lẫn tiền sàn với tiền cá nhân.
 */
@Entity
@Table(name = "platform_wallet")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlatformWallet {

    public static final int SINGLETON_ID = 1;

    @Id
    private Integer id;

    @Column(nullable = false, precision = 15, scale = 0)
    private BigDecimal balance;

    private LocalDateTime updatedAt;

    @PrePersist
    @PreUpdate
    protected void touch() {
        updatedAt = LocalDateTime.now();
    }
}
