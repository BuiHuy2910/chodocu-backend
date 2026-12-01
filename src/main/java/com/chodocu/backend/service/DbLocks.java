package com.chodocu.backend.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Khóa tư vấn (advisory lock) của Postgres, tự nhả khi transaction kết thúc.
 *
 * Mọi thao tác làm đổi trạng thái đơn hàng / trạng thái tin của CÙNG một sản phẩm phải lấy khóa này
 * TRƯỚC khi đọc dữ liệu, để 2 request song song (bấm đúp, người mua hủy đúng lúc người bán chấp nhận...)
 * chạy tuần tự và luôn đọc được trạng thái mới nhất. Các hàm api_* trong supabase_direct_setup.sql
 * dùng cùng cặp khóa (7301, product_id) nên backend và chế độ Supabase cũng loại trừ lẫn nhau.
 */
@Component
@RequiredArgsConstructor
public class DbLocks {

    /** Không gian khóa cho "đơn hàng theo sản phẩm" (phải trùng hằng số trong supabase_direct_setup.sql). */
    public static final int PRODUCT_ORDERS = 7301;

    private final JdbcTemplate jdbcTemplate;

    public void lockProductOrders(Long productId) {
        if (productId == null) {
            return;
        }
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("lockProductOrders phải được gọi trong một transaction");
        }
        jdbcTemplate.query("SELECT pg_advisory_xact_lock(?, ?)", rs -> { },
                PRODUCT_ORDERS, Math.toIntExact(productId));
    }
}
