package com.chodocu.backend.repository;

import com.chodocu.backend.entity.WalletDepositRequest;
import com.chodocu.backend.enums.DepositStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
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
public interface WalletDepositRequestRepository extends JpaRepository<WalletDepositRequest, Long> {
    Optional<WalletDepositRequest> findByDepositCodeIgnoreCase(String depositCode);

    /** Khóa dòng lệnh nạp: chống duyệt 2 lần (admin bấm đúp, admin + webhook cùng lúc). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT d FROM WalletDepositRequest d WHERE d.id = :id")
    Optional<WalletDepositRequest> findByIdForUpdate(@Param("id") Long id);

    List<WalletDepositRequest> findTop10ByUserIdOrderByCreatedAtDesc(Long userId);

    List<WalletDepositRequest> findTop50ByUserIdOrderByCreatedAtDesc(Long userId);

    long countByStatus(DepositStatus status);

    /** Số lệnh nạp còn hiệu lực mà người dùng chưa báo đã chuyển (giới hạn spam tạo mã). */
    long countByUserIdAndStatusAndUserConfirmedAtIsNullAndExpiresAtAfter(
            Long userId, DepositStatus status, LocalDateTime now);

    Optional<WalletDepositRequest> findFirstByProviderRef(String providerRef);

    /** Hết hạn các mã nạp quá 30 phút mà người dùng chưa báo đã chuyển khoản. */
    @Modifying
    @Query("UPDATE WalletDepositRequest d SET d.status = :expired, d.updatedAt = :now "
            + "WHERE d.status = :pending AND d.userConfirmedAt IS NULL AND d.expiresAt < :now")
    int expireStale(
            @Param("pending") DepositStatus pending,
            @Param("expired") DepositStatus expired,
            @Param("now") LocalDateTime now
    );

    /** Danh sách admin: lệnh chờ duyệt mà người dùng đã báo chuyển khoản được đẩy lên đầu. */
    @EntityGraph(attributePaths = {"user", "approvedBy"})
    @Query(value = "SELECT d FROM WalletDepositRequest d JOIN d.user u "
            + "WHERE (:status IS NULL OR d.status = :status) "
            + "AND (:keyword = '' OR LOWER(d.depositCode) LIKE CONCAT('%', :keyword, '%') "
            + "OR LOWER(u.email) LIKE CONCAT('%', :keyword, '%') "
            + "OR LOWER(u.fullName) LIKE CONCAT('%', :keyword, '%') "
            + "OR LOWER(COALESCE(d.providerRef, '')) LIKE CONCAT('%', :keyword, '%')) "
            + "ORDER BY CASE WHEN d.status = 'PENDING' AND d.userConfirmedAt IS NOT NULL THEN 0 ELSE 1 END, "
            + "d.createdAt DESC, d.id DESC",
            countQuery = "SELECT COUNT(d) FROM WalletDepositRequest d JOIN d.user u "
                    + "WHERE (:status IS NULL OR d.status = :status) "
                    + "AND (:keyword = '' OR LOWER(d.depositCode) LIKE CONCAT('%', :keyword, '%') "
                    + "OR LOWER(u.email) LIKE CONCAT('%', :keyword, '%') "
                    + "OR LOWER(u.fullName) LIKE CONCAT('%', :keyword, '%') "
                    + "OR LOWER(COALESCE(d.providerRef, '')) LIKE CONCAT('%', :keyword, '%'))")
    Page<WalletDepositRequest> searchAdmin(
            @Param("status") DepositStatus status,
            @Param("keyword") String keyword,
            Pageable pageable
    );
}
