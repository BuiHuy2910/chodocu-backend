package com.chodocu.backend.repository;

import com.chodocu.backend.entity.Wallet;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface WalletRepository extends JpaRepository<Wallet, Long> {
    Optional<Wallet> findByUserId(Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT w FROM Wallet w WHERE w.user.id = :userId")
    Optional<Wallet> findByUserIdForUpdate(@Param("userId") Long userId);

    /** Tạo ví 0đ nếu user chưa có. ON CONFLICT giúp 2 request đầu tiên chạy song song không bị lỗi trùng. */
    @Modifying
    @Query(value = "INSERT INTO wallets (user_id, balance, locked_balance, version, created_at, updated_at) "
            + "VALUES (:userId, 0, 0, 0, :now, :now) ON CONFLICT (user_id) DO NOTHING", nativeQuery = true)
    int insertIfMissing(@Param("userId") Long userId, @Param("now") LocalDateTime now);

    /** Tổng quan: số ví, tổng số dư khả dụng, tổng phí sàn đang giữ. */
    @Query("SELECT COUNT(w), COALESCE(SUM(w.balance), 0), COALESCE(SUM(w.lockedBalance), 0) FROM Wallet w")
    List<Object[]> totals();

    /**
     * Danh sách ví cho admin: mọi tài khoản (kể cả chưa phát sinh ví), tổng tiền lớn trước.
     * Cột: id, fullName, email, phone, role, active, universityShortName, balance, lockedBalance, walletUpdatedAt.
     */
    @Query(value = "SELECT u.id, u.fullName, u.email, u.phone, u.role, u.active, un.shortName, "
            + "w.balance, w.lockedBalance, w.updatedAt "
            + "FROM User u LEFT JOIN u.university un LEFT JOIN Wallet w ON w.user.id = u.id "
            + "WHERE (:keyword = '' OR (:exactId IS NOT NULL AND u.id = :exactId) "
            + "OR LOWER(u.fullName) LIKE CONCAT('%', :keyword, '%') "
            + "OR LOWER(u.email) LIKE CONCAT('%', :keyword, '%') "
            + "OR LOWER(COALESCE(u.phone, '')) LIKE CONCAT('%', :keyword, '%') "
            + "OR LOWER(COALESCE(u.studentId, '')) LIKE CONCAT('%', :keyword, '%')) "
            + "ORDER BY (COALESCE(w.balance, 0) + COALESCE(w.lockedBalance, 0)) DESC, u.id DESC",
            countQuery = "SELECT COUNT(u) FROM User u "
                    + "WHERE (:keyword = '' OR (:exactId IS NOT NULL AND u.id = :exactId) "
                    + "OR LOWER(u.fullName) LIKE CONCAT('%', :keyword, '%') "
                    + "OR LOWER(u.email) LIKE CONCAT('%', :keyword, '%') "
                    + "OR LOWER(COALESCE(u.phone, '')) LIKE CONCAT('%', :keyword, '%') "
                    + "OR LOWER(COALESCE(u.studentId, '')) LIKE CONCAT('%', :keyword, '%'))")
    Page<Object[]> searchUserWallets(
            @Param("keyword") String keyword,
            @Param("exactId") Long exactId,
            Pageable pageable
    );
}
