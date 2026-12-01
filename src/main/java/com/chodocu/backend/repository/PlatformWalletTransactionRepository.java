package com.chodocu.backend.repository;

import com.chodocu.backend.entity.PlatformWalletTransaction;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface PlatformWalletTransactionRepository extends JpaRepository<PlatformWalletTransaction, Long> {

    @EntityGraph(attributePaths = {"user", "actor"})
    Page<PlatformWalletTransaction> findAllByOrderByCreatedAtDescIdDesc(Pageable pageable);

    /** Tổng theo loại: type, số bút toán, tổng tiền. */
    @Query("SELECT t.type, COUNT(t), COALESCE(SUM(t.amount), 0) FROM PlatformWalletTransaction t GROUP BY t.type")
    List<Object[]> totalsByType();
}
