package com.chodocu.backend;

import com.chodocu.backend.util.DisplayFormat;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.postgresql.util.PSQLException;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Kiểm tra file supabase_direct_setup.sql (chế độ app gọi thẳng Supabase bằng khoá publishable) trên Postgres
 * nhúng riêng, dựng đúng thứ tự triển khai thật (schema -> ví v1 -> v2 -> v3 -> direct): các hàm api_* không được
 * đi vòng qua luật ví của backend (điều kiện 50k khi đăng bài, giữ / thu / trả phí sàn của người bán), mọi đơn là
 * thanh toán trực tiếp (CASH, phí do người bán chịu, phí 0đ -> WAIVED), không còn đơn ví / rút tiền / hoàn tiền,
 * dùng chung khoá theo sản phẩm với backend, và quyền anon đúng. Không dùng Spring, không chạm DB thật.
 */
class SupabaseDirectSqlTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String SPOT = "Sảnh A";

    static EmbeddedPostgres pg;
    static DataSource ds;
    static long universityId;
    static long categoryId;

    @BeforeAll
    static void setUp() throws Exception {
        pg = EmbeddedPostgres.builder().setServerConfig("timezone", "UTC").start();
        ds = pg.getPostgresDatabase();
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE ROLE anon NOLOGIN");
            st.execute("CREATE ROLE authenticated NOLOGIN");
            boolean unaccentStub = prepareUnaccent(st);
            // Đúng thứ tự triển khai thật; chạy lại file direct lần 2 để chắc chắn idempotent. Chạy v3 thêm 1 lần
            // SAU file direct: v3 không được xoá nhầm hàm API mới (vẫn phải đủ 29 hàm api_*).
            for (String script : List.of("database_schema.sql", "wallet_migration.sql", "wallet_v2_migration.sql",
                    "wallet_v3_direct_payment_migration.sql", "supabase_direct_setup.sql", "supabase_direct_setup.sql",
                    "wallet_v3_direct_payment_migration.sql")) {
                String sql = Files.readString(Path.of(script), StandardCharsets.UTF_8);
                if (unaccentStub && script.equals("supabase_direct_setup.sql")) {
                    assertTrue(sql.contains(UNACCENT_EXTENSION), "file direct phải tạo extension unaccent");
                    sql = sql.replace(UNACCENT_EXTENSION, "");
                }
                st.execute(sql);
            }
            st.execute("UPDATE platform_settings SET value = 'false' WHERE setting_key = 'post_require_approval'");
        }
        universityId = queryLong("INSERT INTO universities (name, short_name, safe_meetup_spots) "
                + "VALUES ('Đại học Test', 'DHT', 'Sảnh A, Thư viện B') RETURNING id");
        categoryId = queryLong("INSERT INTO categories (name, slug) VALUES ('Sách', 'sach') RETURNING id");
    }

    @AfterAll
    static void tearDown() throws Exception {
        if (pg != null) pg.close();
    }

    private static final String UNACCENT_EXTENSION = "create extension if not exists unaccent with schema extensions;";

    /**
     * Extension unaccent (chỉ dùng cho tìm kiếm không dấu, không thuộc phạm vi test này) cần nạp thư viện C.
     * Trên máy có chính sách chặn nạp thư viện đó thì dùng hàm SQL thay thế trong DB test; DB thật vẫn dùng
     * extension thật. Trả về true nếu phải dùng hàm thay thế.
     */
    private static boolean prepareUnaccent(Statement st) throws SQLException {
        st.execute("CREATE SCHEMA IF NOT EXISTS extensions");
        try {
            st.execute("CREATE EXTENSION IF NOT EXISTS unaccent WITH SCHEMA extensions");
            return false;
        } catch (SQLException e) {
            st.execute("CREATE FUNCTION extensions.unaccent(text) RETURNS text LANGUAGE sql IMMUTABLE AS $$ SELECT $1 $$");
            return true;
        }
    }

    // =====================================================================
    // Điều kiện đăng bài bán: số dư ví khả dụng >= 50.000đ
    // =====================================================================

    @Test
    void createProductRequiresMinimumWalletBalance() throws Exception {
        Account seller = register();

        PSQLException ex = assertRpcFails("INSUFFICIENT_BALANCE", () -> createProduct(seller, 120_000, false));
        assertTrue(ex.getServerErrorMessage().getMessage().contains("50.000 đ"), ex.getMessage());

        assertNotNull(createProduct(seller, 0, true), "tặng miễn phí không cần số dư");

        setBalance(seller, 49_999, 200_000);
        assertRpcFails("INSUFFICIENT_BALANCE", () -> createProduct(seller, 120_000, false));   // tiền tạm giữ không tính

        setBalance(seller, 50_000, 0);
        assertEquals("APPROVED", createProduct(seller, 120_000, false).get("status").asText());

        Account mod = register();
        exec("UPDATE users SET role = 'MODERATOR' WHERE id = ?", mod.id);
        assertNotNull(createProduct(mod, 120_000, false), "nhân viên được miễn");

        setSetting("min_wallet_balance_to_post", "0");
        try {
            assertNotNull(createProduct(register(), 120_000, false), "0 = tắt quy định");
            setSetting("min_wallet_balance_to_post", "abc");
            assertRpcFails("INSUFFICIENT_BALANCE", () -> createProduct(register(), 120_000, false));   // sai -> 50k
        } finally {
            setSetting("min_wallet_balance_to_post", "50000");
        }
    }

    @Test
    void resubmittingOrTurningFreeListingIntoSaleRequiresBalance() throws Exception {
        Account seller = register();
        long freeId = createProduct(seller, 0, true).get("id").asLong();

        assertRpcFails("INSUFFICIENT_BALANCE", () -> updateProduct(seller, freeId, 90_000, false));
        assertNotNull(updateProduct(seller, freeId, 0, true), "vẫn là tin tặng -> sửa bình thường");

        setBalance(seller, 60_000, 0);
        long paidId = createProduct(seller, 90_000, false).get("id").asLong();
        setBalance(seller, 0, 0);
        assertNotNull(updateProduct(seller, paidId, 95_000, false), "sửa tin bán đang hiển thị không cần số dư");

        exec("UPDATE products SET status = 'REJECTED' WHERE id = ?", paidId);
        assertRpcFails("INSUFFICIENT_BALANCE", () -> updateProduct(seller, paidId, 95_000, false));
    }

    // =====================================================================
    // Đơn hàng: không đụng vào tiền khi không có ví
    // =====================================================================

    @Test
    void cashOrderWithPlatformFeeCannotBeAcceptedOrCompletedDirectly() throws Exception {
        Account seller = funded();
        Account buyer = register();
        long productId = createProduct(seller, 200_000, false).get("id").asLong();

        JsonNode order = placeOrder(buyer, productId, 200_000);
        assertEquals("CASH", order.get("payment_method").asText());
        assertEquals("PENDING_PAYMENT", order.get("payment_status").asText());
        assertEquals("SELLER", order.get("fee_payer").asText());
        BigDecimal fee = order.get("platform_fee_amount").decimalValue();
        assertTrue(fee.signum() > 0);
        assertEquals(0, BigDecimal.valueOf(200_000).compareTo(order.get("final_buyer_amount").decimalValue()),
                "người mua trả đúng giá");
        assertEquals(0, BigDecimal.valueOf(200_000).subtract(fee).compareTo(order.get("final_seller_amount").decimalValue()),
                "người bán thực nhận = giá - phí");
        long orderId = order.get("id").asLong();

        PSQLException ex = assertRpcFails("CONFLICT", () -> updateOrder(seller, orderId, "ACCEPT", null));
        assertTrue(ex.getServerErrorMessage().getMessage().contains("phí sàn"), ex.getMessage());
        assertEquals("PENDING", orderStatus(orderId));
        assertEquals("APPROVED", productStatus(productId));

        // Đơn đã chốt qua backend (giả lập: đã chấp nhận, không giữ phí): hoàn tất thẳng vẫn bị chặn
        exec("UPDATE order_requests SET status = 'ACCEPTED' WHERE id = ?", orderId);
        exec("UPDATE products SET status = 'IN_TRANSACTION' WHERE id = ?", productId);
        assertRpcFails("CONFLICT", () -> updateOrder(buyer, orderId, "COMPLETE", null));
        assertEquals("ACCEPTED", orderStatus(orderId));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM transactions WHERE order_id = ?", orderId));

        // Người bán huỷ đơn chưa giữ phí: không đụng tiền nên vẫn được
        updateOrder(seller, orderId, "REJECT", "Hết hàng");
        assertEquals("REJECTED", orderStatus(orderId));
        assertEquals("CANCELLED", paymentStatus(orderId), "giống backend: chưa giữ gì -> CANCELLED");
        assertEquals("APPROVED", productStatus(productId), "mở bán lại");
    }

    @Test
    void feeHeldOrdersAreHandledOnlyByBackend() throws Exception {
        Account seller = funded();
        Account buyer = register();
        long productId = createProduct(seller, 150_000, false).get("id").asLong();
        long orderId = placeOrder(buyer, productId, 150_000).get("id").asLong();

        // Đơn đã được backend chấp nhận và giữ phí sàn trong ví người bán
        exec("UPDATE order_requests SET payment_status = 'FEE_HELD', status = 'ACCEPTED' WHERE id = ?", orderId);
        exec("UPDATE products SET status = 'IN_TRANSACTION' WHERE id = ?", productId);
        for (String action : List.of("CANCEL", "COMPLETE", "DISPUTE")) {
            PSQLException ex = assertRpcFails("CONFLICT", () -> updateOrder(buyer, orderId, action, "Đổi ý không mua nữa"));
            assertTrue(ex.getServerErrorMessage().getMessage().contains("đang giữ phí sàn"), ex.getMessage());
        }
        assertRpcFails("CONFLICT", () -> updateOrder(seller, orderId, "REJECT", "Hết hàng"));
        assertRpcFails("CONFLICT", () -> updateOrder(seller, orderId, "COMPLETE", null));
        assertEquals("ACCEPTED", orderStatus(orderId));
        assertEquals("FEE_HELD", paymentStatus(orderId), "phí đang giữ không bị bỏ qua");
        assertEquals("IN_TRANSACTION", productStatus(productId));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM transactions WHERE order_id = ?", orderId));
    }

    @Test
    void walletPaymentWithdrawalsAndRefundsNoLongerExistInTheDatabase() throws Exception {
        Account seller = funded();
        Account buyer = register();
        long productId = createProduct(seller, 150_000, false).get("id").asLong();
        long orderId = placeOrder(buyer, productId, 150_000).get("id").asLong();

        // Không RPC / câu lệnh nào ghi được đơn ví, trạng thái tiền hay loại giao dịch đã bỏ: DB chặn bằng ràng buộc
        String walletTx = "INSERT INTO wallet_transactions (user_id, type, amount, balance_before, balance_after, "
                + "locked_before, locked_after) VALUES (" + buyer.id + ", '%s', 0, 0, 0, 0, 0)";
        for (Map.Entry<String, String> c : List.of(
                Map.entry("UPDATE order_requests SET payment_method = 'WALLET' WHERE id = " + orderId,
                        "chk_orders_payment_method"),
                Map.entry("INSERT INTO order_requests (product_id, buyer_id, seller_id, offered_price, payment_method) "
                        + "VALUES (" + productId + ", " + buyer.id + ", " + seller.id + ", 1000, 'WALLET')",
                        "chk_orders_payment_method"),
                Map.entry("UPDATE order_requests SET payment_status = 'ESCROW_LOCKED' WHERE id = " + orderId,
                        "chk_orders_payment_status"),
                Map.entry("UPDATE order_requests SET payment_status = 'REFUNDED' WHERE id = " + orderId,
                        "chk_orders_payment_status"),
                Map.entry(String.format(walletTx, "ORDER_LOCK"), "chk_wallet_tx_type"),
                Map.entry(String.format(walletTx, "WITHDRAW_HOLD"), "chk_wallet_tx_type"),
                Map.entry(String.format(walletTx, "REFUND"), "chk_wallet_tx_type"),
                Map.entry("INSERT INTO platform_wallet_transactions (type, amount, balance_before, balance_after) "
                        + "VALUES ('FEE_REFUND', 1000, 0, 1000)", "chk_platform_tx_type"),
                Map.entry("INSERT INTO platform_wallet_transactions (type, amount, balance_before, balance_after) "
                        + "VALUES ('FEE_INCOME', -1000, 1000, 0)", "chk_platform_tx_amount"))) {
            SQLException ex = assertThrows(SQLException.class, () -> exec(c.getKey()), c.getKey());
            assertEquals("23514", ex.getSQLState(), c.getKey() + " -> " + ex.getMessage());
            assertTrue(ex.getMessage().contains(c.getValue()), c.getKey() + " -> " + ex.getMessage());
        }
        assertEquals("CASH", queryString("SELECT payment_method FROM order_requests WHERE id = ?", orderId));
        assertNull(queryObject("SELECT to_regclass('public.wallet_withdrawal_requests')::text"), "không còn bảng rút tiền");
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM platform_settings "
                + "WHERE setting_key IN ('fee_payer', 'min_withdraw_amount')"), "không còn cài đặt đã bỏ");
    }

    @Test
    void markingSoldRejectsPendingOrdersWithoutMovingMoney() throws Exception {
        Account seller = funded();
        Account buyer1 = register();
        Account buyer2 = register();
        long productId = createProduct(seller, 120_000, false).get("id").asLong();
        long o1 = placeOrder(buyer1, productId, 120_000).get("id").asLong();
        long o2 = placeOrder(buyer2, productId, 110_000).get("id").asLong();
        long dealsBefore = completedDeals(seller);

        setStatus(seller, productId, "SOLD");
        assertEquals("SOLD", productStatus(productId));
        for (long id : List.of(o1, o2)) {
            assertEquals("REJECTED", orderStatus(id));
            assertEquals("CANCELLED", paymentStatus(id), "chưa giữ gì -> CANCELLED, giống backend");
        }
        assertEquals(dealsBefore + 1, completedDeals(seller));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM wallet_transactions WHERE user_id IN (?, ?, ?)",
                seller.id, buyer1.id, buyer2.id), "không bút toán ví nào");
    }

    @Test
    void freeOrderFlowStillWorksAndMatchesBackendRules() throws Exception {
        Account seller = funded();
        Account buyer = register();
        Account other = register();
        long productId = createProduct(seller, 0, true).get("id").asLong();
        JsonNode placed = placeOrder(buyer, productId, 0);
        long orderId = placed.get("id").asLong();
        long otherOrder = placeOrder(other, productId, 0).get("id").asLong();
        assertEquals("WAIVED", placed.get("payment_status").asText(), "phí 0đ -> WAIVED ngay khi tạo đơn");
        assertEquals("CASH", placed.get("payment_method").asText());
        assertEquals("SELLER", placed.get("fee_payer").asText());
        assertEquals(0, placed.get("platform_fee_amount").decimalValue().signum());

        JsonNode accepted = updateOrder(seller, orderId, "ACCEPT", null);
        assertEquals("ACCEPTED", orderStatus(orderId));
        assertEquals("WAIVED", accepted.get("payment_status").asText(), "không giữ gì");
        assertEquals("IN_TRANSACTION", productStatus(productId));
        assertEquals("REJECTED", orderStatus(otherOrder), "đơn khác tự bị từ chối");
        assertEquals("CANCELLED", paymentStatus(otherOrder));

        PSQLException ex = assertRpcFails("CONFLICT", () -> setStatus(seller, productId, "SOLD"));
        assertTrue(ex.getServerErrorMessage().getMessage().contains("đã chốt hẹn"), ex.getMessage());

        long sellerDeals = completedDeals(seller);
        long buyerDeals = completedDeals(buyer);
        JsonNode completed = updateOrder(buyer, orderId, "COMPLETE", null);
        assertEquals("COMPLETED", orderStatus(orderId));
        assertEquals("WAIVED", completed.get("payment_status").asText(), "giống backend: phí 0đ -> WAIVED");
        assertEquals("SOLD", productStatus(productId));
        assertEquals(sellerDeals + 1, completedDeals(seller), "người bán +1");
        assertEquals(buyerDeals, completedDeals(buyer), "giống backend: người mua không cộng");
        assertEquals(0, queryDecimal("SELECT platform_fee_amount FROM transactions WHERE order_id = ?", orderId).signum());
        assertEquals(0, queryDecimal("SELECT seller_receive_amount FROM transactions WHERE order_id = ?", orderId).signum());
    }

    @Test
    void feePreviewAndOrderJsonIgnoreLegacyFeePayer() throws Exception {
        // DB cũ còn sót fee_payer = BUYER và đơn cũ ghi BUYER: chế độ gọi thẳng luôn tính theo người bán chịu phí
        exec("INSERT INTO platform_settings (setting_key, value) VALUES ('fee_payer', 'BUYER') "
                + "ON CONFLICT (setting_key) DO UPDATE SET value = 'BUYER'");
        try {
            JsonNode preview = rpc("SELECT api_fee_preview(200000)::text");
            BigDecimal fee = preview.get("platform_fee_amount").decimalValue();
            assertTrue(fee.signum() > 0);
            assertEquals("SELLER", preview.get("fee_payer").asText());
            assertEquals(0, BigDecimal.valueOf(200_000).compareTo(preview.get("buyer_pay_amount").decimalValue()));
            assertEquals(0, BigDecimal.valueOf(200_000).subtract(fee).compareTo(
                    preview.get("seller_receive_amount").decimalValue()));

            Account seller = funded();
            Account buyer = register();
            long productId = createProduct(seller, 200_000, false).get("id").asLong();
            long orderId = placeOrder(buyer, productId, 200_000).get("id").asLong();
            assertEquals("SELLER", queryString("SELECT fee_payer FROM order_requests WHERE id = ?", orderId));

            exec("UPDATE order_requests SET fee_payer = 'BUYER', final_buyer_amount = 208000, final_seller_amount = 200000 "
                    + "WHERE id = ?", orderId);
            JsonNode mine = rpc("SELECT api_my_orders(p_token => ?, p_role => 'BUYER')::text", buyer.token).get(0);
            assertEquals(orderId, mine.get("id").asLong());
            assertEquals("CASH", mine.get("payment_method").asText());
            assertEquals("SELLER", mine.get("fee_payer").asText());
            assertEquals(0, BigDecimal.valueOf(200_000).compareTo(mine.get("final_buyer_amount").decimalValue()));
            assertEquals(0, BigDecimal.valueOf(200_000).subtract(fee).compareTo(mine.get("final_seller_amount").decimalValue()));
        } finally {
            exec("DELETE FROM platform_settings WHERE setting_key = 'fee_payer'");
        }
    }

    @Test
    void directFunctionsNoLongerReferenceRemovedPaymentFeatures() throws Exception {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("""
                     SELECT p.proname
                     FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
                     WHERE n.nspname = 'public' AND p.prokind = 'f'
                       AND NOT EXISTS (SELECT 1 FROM pg_depend d WHERE d.objid = p.oid AND d.deptype = 'e')
                       AND (pg_get_functiondef(p.oid) ~ '(ESCROW|WITHDRAW|wallet_withdrawal_requests|REFUND)'
                            OR pg_get_functiondef(p.oid)
                                ~ '''(WALLET|ORDER_LOCK|ORDER_UNLOCK|ORDER_PAY|ORDER_RECEIVE)'''
                            OR position('fee_payer'')' IN pg_get_functiondef(p.oid)) > 0)
                     ORDER BY 1""")) {
            StringBuilder found = new StringBuilder();
            while (rs.next()) {
                found.append(rs.getString(1)).append(' ');
            }
            assertEquals("", found.toString().trim(), "hàm còn dùng thanh toán ví / rút tiền / fee_payer");
        }
    }

    @Test
    void disputedOrderCanOnlyBeResolvedByAdmin() throws Exception {
        Account seller = funded();
        Account buyer = register();
        long productId = createProduct(seller, 0, true).get("id").asLong();
        long orderId = placeOrder(buyer, productId, 0).get("id").asLong();
        updateOrder(seller, orderId, "ACCEPT", null);
        updateOrder(buyer, orderId, "DISPUTE", "Hàng không đúng mô tả");

        assertRpcFails("CONFLICT", () -> updateOrder(buyer, orderId, "CANCEL", "Thôi"));
        assertRpcFails("CONFLICT", () -> updateOrder(seller, orderId, "REJECT", "Thôi"));
        assertRpcFails("CONFLICT", () -> updateOrder(buyer, orderId, "COMPLETE", null));
        assertEquals("DISPUTED", orderStatus(orderId));
        assertRpcFails("CONFLICT", () -> setStatus(seller, productId, "SOLD"));
    }

    // =====================================================================
    // Khoá theo sản phẩm dùng chung với backend
    // =====================================================================

    @Test
    void orderAndListingRpcsWaitForTheBackendProductLock() throws Exception {
        Account seller = funded();
        Account buyer = register();
        long productId = createProduct(seller, 0, true).get("id").asLong();
        long orderId = placeOrder(buyer, productId, 0).get("id").asLong();

        try (Connection backend = ds.getConnection()) {
            backend.setAutoCommit(false);
            try (PreparedStatement ps = backend.prepareStatement("SELECT pg_advisory_xact_lock(7301, ?)")) {
                ps.setInt(1, Math.toIntExact(productId));   // giống DbLocks.lockProductOrders
                ps.execute();
            }
            List<Executable> calls = List.of(
                    () -> placeOrder(register(), productId, 0),
                    () -> updateOrder(seller, orderId, "ACCEPT", null),
                    () -> setStatus(seller, productId, "HIDDEN"),
                    () -> rpc("SELECT api_delete_product(p_token => ?, p_product_id => ?)::text", seller.token, productId));
            for (Executable call : calls) {
                PSQLException ex = assertThrows(PSQLException.class, () -> withLockTimeout(call));
                assertEquals("55P03", ex.getSQLState(), "phải chờ khoá của backend: " + ex.getMessage());
            }
            backend.rollback();
        }
        assertEquals("PENDING", orderStatus(orderId));
        updateOrder(seller, orderId, "ACCEPT", null);   // nhả khoá xong thì chạy bình thường
        assertEquals("ACCEPTED", orderStatus(orderId));
    }

    // =====================================================================
    // Quyền của khoá publishable (anon)
    // =====================================================================

    @Test
    void anonCanOnlyCallApiFunctions() throws Exception {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("SET ROLE anon");
            try {
                try (ResultSet rs = st.executeQuery("SELECT api_fee_preview(100000)::text")) {
                    assertTrue(rs.next());
                }
                for (String sql : List.of(
                        "SELECT _require_balance_to_post(1)",
                        "SELECT _lock_product_orders(1)",
                        "SELECT count(*) FROM wallets",
                        "SELECT count(*) FROM wallet_transactions",
                        "SELECT count(*) FROM wallet_deposit_requests",
                        "SELECT count(*) FROM platform_wallet",
                        "SELECT count(*) FROM platform_wallet_transactions",
                        "SELECT count(*) FROM transactions",
                        "SELECT count(*) FROM v_platform_revenue",
                        "UPDATE wallets SET balance = 999999999")) {
                    SQLException ex = assertThrows(SQLException.class, () -> st.execute(sql), sql);
                    assertEquals("42501", ex.getSQLState(), sql + " -> " + ex.getMessage());
                }
            } finally {
                st.execute("RESET ROLE");
            }
        }
        assertEquals(29L, queryLong("SELECT count(*) FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace "
                + "WHERE n.nspname = 'public' AND p.proname LIKE 'api\\_%'"), "vẫn đúng 29 hàm API");
    }

    // =====================================================================
    // Hỗ trợ
    // =====================================================================

    record Account(long id, String token) {
    }

    private static Account register() throws Exception {
        int n = SEQ.incrementAndGet();
        JsonNode r = rpc("SELECT api_register(p_full_name => ?, p_email => ?, p_phone => ?, p_password => ?, "
                        + "p_university_id => ?)::text",
                "Người test " + n, "direct" + n + "-" + UUID.randomUUID().toString().substring(0, 6) + "@test.local",
                "09" + String.format("%08d", n), "matkhau123", universityId);
        return new Account(r.get("user").get("id").asLong(), r.get("token").asText());
    }

    /** Người bán đủ số dư để đăng bài bán. */
    private static Account funded() throws Exception {
        Account a = register();
        setBalance(a, 500_000, 0);
        return a;
    }

    private static JsonNode createProduct(Account seller, long price, boolean free) throws Exception {
        return rpc("SELECT api_create_product(p_token => ?, p_title => ?, p_price => ?, p_is_free => ?, "
                        + "p_condition => 'GOOD_85', p_category_id => ?, p_university_id => ?, p_pickup_spot => ?, "
                        + "p_image_urls => ?::text[])::text",
                seller.token, "Tin test số " + SEQ.incrementAndGet(), BigDecimal.valueOf(price), free, categoryId,
                universityId, SPOT, "{https://example.com/a.jpg}");
    }

    private static JsonNode updateProduct(Account seller, long productId, long price, boolean free) throws Exception {
        return rpc("SELECT api_update_product(p_token => ?, p_product_id => ?, p_title => ?, p_price => ?, "
                        + "p_is_free => ?, p_condition => 'GOOD_85', p_category_id => ?, p_university_id => ?, "
                        + "p_pickup_spot => ?, p_image_urls => ?::text[])::text",
                seller.token, productId, "Tin đã sửa " + SEQ.incrementAndGet(), BigDecimal.valueOf(price), free,
                categoryId, universityId, SPOT, "{https://example.com/b.jpg}");
    }

    private static JsonNode placeOrder(Account buyer, long productId, long price) throws Exception {
        String meetup = DisplayFormat.nowInVietnam().plusDays(1).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"));
        return rpc("SELECT api_place_order(p_token => ?, p_product_id => ?, p_offered_price => ?, "
                        + "p_meetup_location => ?, p_meetup_time => ?)::text",
                buyer.token, productId, BigDecimal.valueOf(price), SPOT, meetup);
    }

    private static JsonNode updateOrder(Account user, long orderId, String action, String reason) throws Exception {
        return rpc("SELECT api_update_order(p_token => ?, p_order_id => ?, p_action => ?, p_reason => ?)::text",
                user.token, orderId, action, reason);
    }

    private static JsonNode setStatus(Account user, long productId, String status) throws Exception {
        return rpc("SELECT api_set_product_status(p_token => ?, p_product_id => ?, p_status => ?)::text",
                user.token, productId, status);
    }

    private static void setBalance(Account a, long balance, long locked) throws Exception {
        exec("INSERT INTO wallets (user_id, balance, locked_balance) VALUES (?, ?, ?) "
                + "ON CONFLICT (user_id) DO UPDATE SET balance = EXCLUDED.balance, locked_balance = EXCLUDED.locked_balance",
                a.id, BigDecimal.valueOf(balance), BigDecimal.valueOf(locked));
    }

    private static void setSetting(String key, String value) throws Exception {
        exec("UPDATE platform_settings SET value = ? WHERE setting_key = ?", value, key);
    }

    private static String orderStatus(long id) throws Exception {
        return queryString("SELECT status FROM order_requests WHERE id = ?", id);
    }

    private static String paymentStatus(long id) throws Exception {
        return queryString("SELECT payment_status FROM order_requests WHERE id = ?", id);
    }

    private static String productStatus(long id) throws Exception {
        return queryString("SELECT status FROM products WHERE id = ?", id);
    }

    private static long completedDeals(Account a) throws Exception {
        return queryLong("SELECT COALESCE(completed_deals, 0) FROM users WHERE id = ?", a.id);
    }

    /** Gọi trong 1 kết nối có lock_timeout ngắn: hàm phải đứng chờ khoá của backend thay vì chạy luôn. */
    private static void withLockTimeout(Executable call) throws Throwable {
        LOCK_TIMEOUT.set(Boolean.TRUE);
        try {
            call.execute();
        } finally {
            LOCK_TIMEOUT.remove();
        }
    }

    private static final ThreadLocal<Boolean> LOCK_TIMEOUT = new ThreadLocal<>();

    private static JsonNode rpc(String sql, Object... params) throws Exception {
        try (Connection c = ds.getConnection()) {
            if (Boolean.TRUE.equals(LOCK_TIMEOUT.get())) {
                try (Statement st = c.createStatement()) {
                    st.execute("SET lock_timeout = '700ms'");
                }
            }
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                bind(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    return JSON.readTree(rs.getString(1));
                }
            }
        }
    }

    private static void exec(String sql, Object... params) throws Exception {
        try (Connection c = ds.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            ps.execute();
        }
    }

    private static long queryLong(String sql, Object... params) throws Exception {
        return ((Number) queryObject(sql, params)).longValue();
    }

    private static String queryString(String sql, Object... params) throws Exception {
        return (String) queryObject(sql, params);
    }

    private static BigDecimal queryDecimal(String sql, Object... params) throws Exception {
        return (BigDecimal) queryObject(sql, params);
    }

    private static Object queryObject(String sql, Object... params) throws Exception {
        try (Connection c = ds.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "không có dòng: " + sql);
                return rs.getObject(1);
            }
        }
    }

    private static void bind(PreparedStatement ps, Object... params) throws SQLException {
        for (int i = 0; i < params.length; i++) {
            ps.setObject(i + 1, params[i]);
        }
    }

    /** Lỗi nghiệp vụ của hàm api_*: SQLSTATE P0001 + hint là mã lỗi cho app. */
    private static PSQLException assertRpcFails(String hint, Executable call) {
        PSQLException ex = assertThrows(PSQLException.class, call);
        assertEquals("P0001", ex.getSQLState(), ex.getMessage());
        assertEquals(hint, ex.getServerErrorMessage().getHint(), ex.getMessage());
        return ex;
    }
}
