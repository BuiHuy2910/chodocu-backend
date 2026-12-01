package com.chodocu.backend.repository;

import com.chodocu.backend.entity.WalletTransaction;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface WalletTransactionRepository extends JpaRepository<WalletTransaction, Long> {
    List<WalletTransaction> findTop50ByUserIdOrderByCreatedAtDescIdDesc(Long userId);

    @EntityGraph(attributePaths = {"actor"})
    Page<WalletTransaction> findByUserIdOrderByCreatedAtDescIdDesc(Long userId, Pageable pageable);

    Optional<WalletTransaction> findByIdempotencyKey(String idempotencyKey);

    /**
     * Đối soát dòng tiền toàn hệ thống: [tổng tiền vào ví (nạp VietQR + admin cộng), tổng tiền admin trừ ra khỏi ví].
     * Phí sàn chỉ chuyển tiền từ ví người bán sang ví doanh thu sàn nên không làm đổi tổng.
     * Bảo toàn: vào - ra = tổng ví người dùng (khả dụng + phí đang giữ) + ví doanh thu sàn.
     */
    @Query(value = "SELECT "
            + "COALESCE(SUM(CASE WHEN type IN ('TOPUP', 'ADMIN_CREDIT') THEN amount END), 0), "
            + "COALESCE(SUM(CASE WHEN type = 'ADMIN_DEBIT' THEN -amount END), 0) "
            + "FROM wallet_transactions", nativeQuery = true)
    List<Object[]> moneyInOut();
}
