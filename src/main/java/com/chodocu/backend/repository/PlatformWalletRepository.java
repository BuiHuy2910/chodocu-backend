package com.chodocu.backend.repository;

import com.chodocu.backend.entity.PlatformWallet;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Optional;

@Repository
public interface PlatformWalletRepository extends JpaRepository<PlatformWallet, Integer> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM PlatformWallet p WHERE p.id = :id")
    Optional<PlatformWallet> findByIdForUpdate(@Param("id") Integer id);

    /** Tạo dòng ví sàn nếu chưa có (migration đã tạo sẵn; đây là lưới an toàn). */
    @Modifying
    @Query(value = "INSERT INTO platform_wallet (id, balance, updated_at) VALUES (:id, 0, :now) "
            + "ON CONFLICT (id) DO NOTHING", nativeQuery = true)
    int insertIfMissing(@Param("id") Integer id, @Param("now") LocalDateTime now);
}
