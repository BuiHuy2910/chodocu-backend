package com.chodocu.backend.repository;

import com.chodocu.backend.entity.Transaction;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.List;

/**
 * Sổ doanh thu phí sàn: mỗi đơn hoàn tất 1 dòng. Cột cũ refunded (luôn false với dữ liệu mới)
 * vẫn được lọc để dòng cũ bị loại khỏi doanh thu không bị tính lại.
 */
@Repository
public interface TransactionRepository extends JpaRepository<Transaction, Long> {

    @Query(value = "SELECT t.id, o.id, p.title, b.fullName, s.fullName, "
            + "t.transactionAmount, t.platformFeeRate, t.platformFeeAmount, t.sellerReceiveAmount, t.createdAt, "
            + "t.refunded, o.orderCode, o.paymentMethod "
            + "FROM Transaction t JOIN t.order o JOIN t.product p JOIN t.buyer b JOIN t.seller s "
            + "ORDER BY t.createdAt DESC, t.id DESC",
            countQuery = "SELECT COUNT(t) FROM Transaction t")
    Page<Object[]> findTransactionRows(Pageable pageable);

    @Query("SELECT COUNT(t), COALESCE(SUM(t.transactionAmount), 0), COALESCE(SUM(t.platformFeeAmount), 0) "
            + "FROM Transaction t WHERE t.refunded = false")
    List<Object[]> getFinancialTotals();

    @Query("SELECT COALESCE(SUM(t.platformFeeAmount), 0) FROM Transaction t WHERE t.refunded = false")
    BigDecimal sumTotalPlatformFees();

    @Query("SELECT COALESCE(SUM(t.transactionAmount), 0) FROM Transaction t WHERE t.refunded = false")
    BigDecimal sumTotalTransactionValue();

    boolean existsByOrderId(Long orderId);
}
