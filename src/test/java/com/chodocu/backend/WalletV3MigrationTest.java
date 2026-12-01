package com.chodocu.backend;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Kiểm tra wallet_v3_direct_payment_migration.sql trên Postgres nhúng riêng (không dùng Spring, không chạm DB thật).
 * Mỗi kịch bản dùng một database mới trong cùng cụm Postgres nhúng:
 * <ol>
 *   <li>DB cài mới từ database_schema.sql: v3 không đổi gì và chạy lại nhiều lần được;</li>
 *   <li>DB giống production (schema cũ + ví v1 + v2, dữ liệu kiểu production, hàm cũ còn dùng ví / rút tiền):
 *       sau v3 cấu trúc trùng khớp DB cài mới và dữ liệu giữ nguyên; chạy tiếp supabase_direct_setup.sql (bước
 *       tiếp theo khi triển khai) thì cả hàm API cũng trùng khớp DB cài mới;</li>
 *   <li>còn dữ liệu của tính năng đã bỏ (đơn ví, lệnh rút tiền, giao dịch escrow / hoàn tiền) hoặc chưa có cấu trúc
 *       ví v2: v3 dừng với thông báo rõ ràng và không đổi gì.</li>
 * </ol>
 */
class WalletV3MigrationTest {

    private static final String SCHEMA = "database_schema.sql";
    private static final String WALLET_V1 = "wallet_migration.sql";
    private static final String WALLET_V2 = "wallet_v2_migration.sql";
    private static final String V3 = "wallet_v3_direct_payment_migration.sql";
    private static final String DIRECT = "supabase_direct_setup.sql";
    /** Bản chụp database_schema.sql trước ví v2 / v3 (cấu trúc production lúc đó). */
    private static final String LEGACY_SCHEMA = "/migration/legacy_database_schema.sql";
    private static final String UNACCENT_EXTENSION = "create extension if not exists unaccent with schema extensions;";
    private static final String STOPPED = "Dừng migration v3";
    private static final String NOTHING_WRITTEN = "Chưa có thay đổi nào được ghi";

    /** Bảng dữ liệu nghiệp vụ v3 không được đụng tới (bảng chưa có trong DB thì bỏ qua). */
    private static final List<String> DATA_TABLES = List.of("users", "products", "order_requests", "transactions",
            "wallets", "wallet_deposit_requests", "wallet_transactions", "wallet_withdrawal_requests",
            "platform_wallet", "platform_wallet_transactions");

    private static final AtomicInteger DB_SEQ = new AtomicInteger();

    static EmbeddedPostgres pg;

    @BeforeAll
    static void start() throws Exception {
        pg = EmbeddedPostgres.builder().setServerConfig("timezone", "UTC").start();
        try (Connection c = pg.getPostgresDatabase().getConnection(); Statement st = c.createStatement()) {
            // Role của Supabase (dùng chung cả cụm) để chạy cả nhánh REVOKE trong các file SQL
            st.execute("CREATE ROLE anon NOLOGIN");
            st.execute("CREATE ROLE authenticated NOLOGIN");
        }
    }

    @AfterAll
    static void stop() throws Exception {
        if (pg != null) pg.close();
    }

    // =====================================================================
    // (a) DB cài mới
    // =====================================================================

    @Test
    void v3ChangesNothingOnAFreshInstallAndCanRunRepeatedly() throws Exception {
        DataSource db = newDatabase();
        runFile(db, SCHEMA);
        Map<String, List<String>> installed = schemaSnapshot(db);
        assertTrue(installed.get("relations").stream().noneMatch(r -> r.startsWith("wallet_withdrawal_requests ")),
                "cài mới không có bảng rút tiền");
        assertTrue(installed.get("settings").stream()
                        .noneMatch(s -> s.startsWith("fee_payer=") || s.startsWith("min_withdraw_amount=")),
                "cài mới không có cấu hình đã bỏ");
        assertTrue(constraint(installed, "order_requests.chk_orders_payment_method").contains("'CASH'"));
        assertFalse(constraint(installed, "order_requests.chk_orders_payment_method").contains("WALLET"));

        runFile(db, V3);
        assertSameSchema(installed, schemaSnapshot(db), "chạy v3 trên DB cài mới");
        runFile(db, V3);
        assertSameSchema(installed, schemaSnapshot(db), "chạy v3 lần 2");
        runFile(db, SCHEMA);
        assertSameSchema(installed, schemaSnapshot(db), "chạy lại database_schema.sql sau v3");

        // Dữ liệu mẫu hợp lệ với mô hình mới: v3 qua được bước kiểm tra an toàn và không đổi dữ liệu
        runFile(db, "seed_data.sql");
        Map<String, List<String>> seeded = dataSnapshot(db);
        assertFalse(seeded.get("order_requests").isEmpty(), "seed phải có đơn mẫu");
        runFile(db, V3);
        assertEquals(seeded, dataSnapshot(db), "v3 không đổi dữ liệu mẫu");
        assertEquals(0L, queryLong(db, "SELECT count(*) FROM platform_settings "
                + "WHERE setting_key IN ('fee_payer', 'min_withdraw_amount')"));
    }

    // =====================================================================
    // (b) DB giống production -> trùng khớp DB cài mới
    // =====================================================================

    @Test
    void productionLikeDatabaseConvergesToAFreshInstall() throws Exception {
        DataSource fresh = newDatabase();
        runFile(fresh, SCHEMA);
        Map<String, List<String>> expected = schemaSnapshot(fresh);
        assertEquals(List.of(), expected.get("functions"), "database_schema.sql không tạo hàm nào");

        DataSource prod = newDatabase();
        buildProductionLike(prod, true);
        Map<String, List<String>> before = schemaSnapshot(prod);
        // Đúng là DB cũ: còn bảng rút tiền, đơn được phép WALLET, còn cấu hình đã bỏ và hàm cũ
        assertTrue(before.get("relations").stream().anyMatch(r -> r.startsWith("wallet_withdrawal_requests ")));
        assertTrue(constraint(before, "order_requests.chk_orders_payment_method").contains("WALLET"));
        assertTrue(constraint(before, "wallet_transactions.chk_wallet_tx_type").contains("WITHDRAW"));
        assertTrue(before.get("settings").stream().anyMatch(s -> s.startsWith("fee_payer=BUYER ")));
        assertTrue(before.get("settings").stream().anyMatch(s -> s.startsWith("min_withdraw_amount=")));
        assertEquals(7, before.get("functions").size(), before.get("functions").toString());
        Map<String, List<String>> data = dataSnapshot(prod);
        assertEquals(List.of(), data.remove("wallet_withdrawal_requests"), "production chưa có lệnh rút tiền nào");

        runFile(prod, V3);
        Map<String, List<String>> migrated = schemaSnapshot(prod);
        // Hàm cũ dùng ví / rút tiền / escrow / hoàn tiền bị xóa (kể cả hàm SQL chuẩn phụ thuộc trực tiếp vào bảng
        // rút tiền). Hàm không đụng tới tính năng đã bỏ còn lại; chạy lại supabase_direct_setup.sql sẽ dọn.
        assertEquals(List.of("_legacy_fee_payer()", "_legacy_order_notice(bigint,bigint)"), functionNames(migrated));
        assertSameSchema(withoutFunctions(expected), withoutFunctions(migrated), "DB production sau v3");
        assertEquals(data, dataSnapshot(prod), "v3 giữ nguyên dữ liệu nghiệp vụ");
        assertEquals("PD000001:COMPLETED:SELLER, PD000002:PENDING:BUYER, PD000003:PENDING_PAYMENT:SELLER, "
                        + "PD000004:-:SELLER, PD000005:PENDING_PAYMENT:SELLER",
                queryString(prod, "SELECT string_agg(order_code || ':' || coalesce(payment_status, '-') || ':' "
                        + "|| fee_payer, ', ' ORDER BY id) FROM order_requests"),
                "đơn cũ giữ nguyên trạng thái thanh toán (PENDING / PENDING_PAYMENT / COMPLETED)");
        SQLException walletOrder = assertThrows(SQLException.class, () -> runSql(prod,
                "UPDATE order_requests SET payment_method = 'WALLET' WHERE order_code = 'PD000003'"));
        assertEquals("23514", walletOrder.getSQLState(), "sau v3 không ghi được đơn ví");

        runFile(prod, V3);
        assertSameSchema(migrated, schemaSnapshot(prod), "chạy v3 lần 2 trên DB production");
        assertEquals(data, dataSnapshot(prod));

        // Bước tiếp theo khi triển khai: chạy lại supabase_direct_setup.sql -> trùng khớp cả hàm API
        runDirectSetup(fresh);
        runDirectSetup(prod);
        Map<String, List<String>> freshDirect = schemaSnapshot(fresh);
        assertTrue(freshDirect.get("functions").size() > 29, "file direct tạo các hàm api_* / hàm nội bộ");
        assertSameSchema(freshDirect, schemaSnapshot(prod), "DB production sau v3 + supabase_direct_setup.sql");
        assertEquals(data, dataSnapshot(prod), "file direct không đổi dữ liệu");
    }

    // =====================================================================
    // (c) Còn dữ liệu của tính năng đã bỏ -> dừng, không đổi gì
    // =====================================================================

    @Test
    void v3StopsWithoutChangingAnythingWhileRemovedFeaturesStillHaveData() throws Exception {
        // Câu lệnh tạo dữ liệu cũ -> các đoạn phải có trong thông báo lỗi
        Map<String, List<String>> cases = new LinkedHashMap<>();
        cases.put("UPDATE order_requests SET payment_method = 'WALLET', payment_status = 'ESCROW_LOCKED' "
                        + "WHERE order_code = 'PD000003'",
                List.of("còn 1 đơn thanh toán bằng ví", "PD000003", "đơn ví đang dở vẫn hoàn tất bình thường"));
        cases.put("INSERT INTO wallet_transactions (user_id, type, amount, balance_before, balance_after, "
                        + "locked_before, locked_after, reference_type) "
                        + "SELECT id, 'ORDER_LOCK', -20000, 20000, 0, 0, 20000, 'ORDER' FROM users "
                        + "WHERE email = 'buyer@v3.test'",
                List.of("sổ cái ví còn 1 giao dịch thuộc loại đã bỏ (ORDER_LOCK)"));
        cases.put("INSERT INTO wallet_withdrawal_requests (user_id, amount, bank_name, account_no, account_name, status) "
                        + "SELECT id, 50000, 'MB Bank', '0123456789', 'NGUOI BAN', 'REJECTED' FROM users "
                        + "WHERE email = 'seller@v3.test'",
                List.of("còn 1 lệnh rút tiền"));
        cases.put("UPDATE order_requests SET payment_status = 'REFUNDED' WHERE order_code = 'PD000001'",
                List.of("còn 1 đơn có trạng thái thanh toán đã bỏ (REFUNDED)"));
        cases.put("INSERT INTO platform_wallet_transactions (type, amount, balance_before, balance_after) "
                        + "VALUES ('FEE_INCOME', 8000, 0, 8000), ('FEE_REFUND', -8000, 8000, 0)",
                List.of("ví doanh thu sàn còn 1 giao dịch không phải thu phí sàn"));

        for (Map.Entry<String, List<String>> c : cases.entrySet()) {
            DataSource db = newDatabase();
            buildProductionLike(db, true);
            runSql(db, c.getKey());
            assertV3Stops(db, c.getValue());
        }

        // Chưa chạy ví v2: không có gì để nâng cấp, phải dừng chứ không tạo nửa vời
        DataSource withoutV2 = newDatabase();
        buildProductionLike(withoutV2, false);
        assertV3Stops(withoutV2, List.of("chưa có cấu trúc ví v2", "wallet_v2_migration.sql"));
    }

    private static void assertV3Stops(DataSource db, List<String> expectedParts) throws Exception {
        Map<String, List<String>> schemaBefore = schemaSnapshot(db);
        Map<String, List<String>> dataBefore = dataSnapshot(db);

        SQLException ex = assertThrows(SQLException.class, () -> runFile(db, V3));
        String message = ex.getMessage();
        assertTrue(message.contains(STOPPED), message);
        assertTrue(message.contains(NOTHING_WRITTEN), message);
        for (String part : expectedParts) {
            assertTrue(message.contains(part), "thiếu \"" + part + "\" trong: " + message);
        }
        // Cả file là 1 transaction: không bảng / ràng buộc / cấu hình / hàm / dữ liệu nào bị đổi
        assertSameSchema(schemaBefore, schemaSnapshot(db), "v3 bị dừng (" + expectedParts.get(0) + ")");
        assertEquals(dataBefore, dataSnapshot(db), "v3 bị dừng thì dữ liệu giữ nguyên");
    }

    // =====================================================================
    // DB giống production
    // =====================================================================

    /** Dữ liệu thật kiểu production trước khi có ví: đơn tiền mặt, trạng thái thanh toán cũ, fee_payer cũ. */
    private static final String PRODUCTION_DATA = """
            INSERT INTO universities (name, short_name, safe_meetup_spots)
            VALUES ('ĐH Bách Khoa', 'BK', 'Thư viện H1, Sảnh B1');
            INSERT INTO categories (name, slug) VALUES ('Giáo trình', 'giao-trinh');
            INSERT INTO users (email, password, full_name, role, university_id)
            SELECT v.email, 'khong-dung', v.full_name, v.role, u.id
            FROM (VALUES ('admin@v3.test', 'Quản trị viên', 'ADMIN'),
                         ('seller@v3.test', 'Người bán', 'STUDENT'),
                         ('buyer@v3.test', 'Người mua', 'STUDENT')) AS v(email, full_name, role)
            CROSS JOIN (SELECT id FROM universities) u;
            INSERT INTO products (title, price, is_free, status, seller_id, category_id, university_id, pickup_spot)
            SELECT v.title, v.price, v.price = 0, v.status, s.id, c.id, s.university_id, 'Thư viện H1'
            FROM (VALUES ('Giáo trình Giải tích', 200000, 'SOLD'),
                         ('Quạt bàn', 150000, 'APPROVED'),
                         ('Bàn học gấp', 120000, 'APPROVED'),
                         ('Đèn học', 90000, 'APPROVED'),
                         ('Sách tặng', 0, 'APPROVED')) AS v(title, price, status)
            CROSS JOIN (SELECT id, university_id FROM users WHERE email = 'seller@v3.test') s
            CROSS JOIN (SELECT id FROM categories) c;
            -- Đơn tiền mặt; trạng thái thanh toán PENDING (rất cũ) / PENDING_PAYMENT / COMPLETED / NULL;
            -- đơn rất cũ ghi fee_payer = BUYER
            INSERT INTO order_requests (product_id, buyer_id, seller_id, offered_price, meetup_location, meetup_time,
                                        status, platform_fee_rate, platform_fee_amount, final_seller_amount,
                                        final_buyer_amount, fee_payer, payment_status, order_code)
            SELECT p.id, b.id, p.seller_id, p.price, 'Thư viện H1', '2026-01-15T17:00', v.status, v.rate, v.fee,
                   v.seller_amount, v.buyer_amount, v.payer, v.payment_status, v.code
            FROM (VALUES ('Giáo trình Giải tích', 'COMPLETED', 0.04, 8000, 192000, 200000, 'SELLER', 'COMPLETED', 'PD000001'),
                         ('Quạt bàn', 'PENDING', 0.04, 6000, 150000, 156000, 'BUYER', 'PENDING', 'PD000002'),
                         ('Bàn học gấp', 'PENDING', 0.04, 5000, 115000, 120000, 'SELLER', 'PENDING_PAYMENT', 'PD000003'),
                         ('Đèn học', 'REJECTED', 0.03, 3000, 87000, 90000, 'SELLER', NULL, 'PD000004'),
                         ('Sách tặng', 'PENDING', 0, 0, 0, 0, 'SELLER', 'PENDING_PAYMENT', 'PD000005'))
                 AS v(title, status, rate, fee, seller_amount, buyer_amount, payer, payment_status, code)
            JOIN products p ON p.title = v.title
            CROSS JOIN (SELECT id FROM users WHERE email = 'buyer@v3.test') b;
            INSERT INTO transactions (order_id, buyer_id, seller_id, product_id, transaction_amount, platform_fee_rate,
                                      platform_fee_amount, seller_receive_amount)
            SELECT id, buyer_id, seller_id, product_id, offered_price, platform_fee_rate, platform_fee_amount,
                   final_seller_amount
            FROM order_requests WHERE status = 'COMPLETED';
            -- Admin từng đổi bên chịu phí sang người mua (cấu hình đã bỏ ở v3)
            UPDATE platform_settings SET value = 'BUYER' WHERE setting_key = 'fee_payer';
            """;

    /** Dữ liệu ví hợp lệ với mô hình mới (nạp tiền VietQR) - v3 không được chặn hay đổi. */
    private static final String PRODUCTION_WALLET_DATA = """
            INSERT INTO wallet_deposit_requests (user_id, deposit_code, amount, transfer_content, qr_url, status,
                                                 credited_amount, user_confirmed_at, approved_at)
            SELECT id, 'PASSUNI000001', 100000, 'PASSUNI000001', 'https://img.vietqr.io/image/test.png', 'APPROVED',
                   100000, TIMESTAMP '2026-01-10 08:00', TIMESTAMP '2026-01-10 08:05'
            FROM users WHERE email = 'seller@v3.test';
            INSERT INTO wallet_deposit_requests (user_id, deposit_code, amount, transfer_content, qr_url, status)
            SELECT id, 'PASSUNI000002', 50000, 'PASSUNI000002', 'https://img.vietqr.io/image/test.png', 'EXPIRED'
            FROM users WHERE email = 'buyer@v3.test';
            INSERT INTO wallet_transactions (user_id, type, amount, balance_before, balance_after, locked_before,
                                             locked_after, reference_type, reference_id, description)
            SELECT d.user_id, 'TOPUP', 100000, 0, 100000, 0, 0, 'DEPOSIT', d.id, 'Nạp tiền VietQR PASSUNI000001'
            FROM wallet_deposit_requests d WHERE d.deposit_code = 'PASSUNI000001';
            UPDATE wallets SET balance = 100000 WHERE user_id = (SELECT id FROM users WHERE email = 'seller@v3.test');
            """;

    /**
     * Hàm cũ ở schema public kiểu thời còn ví escrow / rút tiền / hoàn tiền (hàm gọi thẳng cũ hoặc hàm admin tự viết).
     * 5 hàm đầu phải bị v3 xóa. 2 hàm cuối không đụng tới tính năng đã bỏ nên v3 phải giữ lại: một hàm chỉ đọc
     * fee_payer, một hàm dùng loại thông báo hợp lệ 'ORDER_RECEIVED' / 'ORDER_COMPLETED' (không được nhầm với loại
     * giao dịch ví đã bỏ 'ORDER_RECEIVE').
     */
    private static final String LEGACY_FUNCTIONS = """
            CREATE FUNCTION _legacy_request_withdrawal(p_user_id bigint, p_amount numeric) RETURNS bigint
            LANGUAGE plpgsql AS $$
            DECLARE
                v_id bigint;
            BEGIN
                INSERT INTO wallet_withdrawal_requests (user_id, amount, bank_name, account_no, account_name)
                VALUES (p_user_id, p_amount, 'MB Bank', '0123456789', 'NGUOI BAN')
                RETURNING id INTO v_id;
                RETURN v_id;
            END
            $$;
            CREATE FUNCTION api_pay_order_with_wallet(p_order_id bigint) RETURNS void
            LANGUAGE plpgsql AS $$
            BEGIN
                UPDATE order_requests SET payment_method = 'WALLET', payment_status = 'ESCROW_LOCKED'
                WHERE id = p_order_id;
            END
            $$;
            CREATE FUNCTION api_admin_refund_order(p_order_id bigint) RETURNS void
            LANGUAGE plpgsql AS $$
            BEGIN
                UPDATE order_requests SET payment_status = 'REFUNDED' WHERE id = p_order_id;
                INSERT INTO platform_wallet_transactions (type, amount, balance_before, balance_after, order_id)
                VALUES ('FEE_REFUND', -1000, 1000, 0, p_order_id);
            END
            $$;
            CREATE FUNCTION pending_withdrawal_count() RETURNS bigint
            LANGUAGE sql STABLE
            RETURN (SELECT count(*) FROM wallet_withdrawal_requests WHERE status = 'PENDING');
            CREATE PROCEDURE close_pending_withdrawals()
            LANGUAGE plpgsql AS $$
            BEGIN
                UPDATE wallet_withdrawal_requests SET status = 'CANCELLED' WHERE status = 'PENDING';
            END
            $$;
            CREATE FUNCTION _legacy_fee_payer() RETURNS text
            LANGUAGE sql STABLE AS $$ SELECT value FROM platform_settings WHERE setting_key = 'fee_payer' $$;
            CREATE FUNCTION _legacy_order_notice(p_user_id bigint, p_order_id bigint) RETURNS void
            LANGUAGE plpgsql AS $$
            BEGIN
                INSERT INTO notifications (user_id, type, title, message, reference_id)
                SELECT p_user_id,
                       CASE WHEN o.payment_status = 'COMPLETED' THEN 'ORDER_COMPLETED' ELSE 'ORDER_RECEIVED' END,
                       'Đơn hàng', 'Cập nhật đơn ' || o.order_code, o.id
                FROM order_requests o
                WHERE o.id = p_order_id AND o.payment_method = 'CASH';
            END
            $$;
            """;

    /** Schema cũ (trước v2) + dữ liệu production -> ví v1 -> (tuỳ chọn) ví v2 + dữ liệu ví + hàm cũ. */
    private static void buildProductionLike(DataSource db, boolean withWalletV2) throws Exception {
        runSql(db, resource(LEGACY_SCHEMA));
        runSql(db, PRODUCTION_DATA);
        runFile(db, WALLET_V1);
        if (!withWalletV2) {
            return;
        }
        runFile(db, WALLET_V2);
        runSql(db, PRODUCTION_WALLET_DATA);
        runSql(db, LEGACY_FUNCTIONS);
    }

    // =====================================================================
    // Ảnh chụp cấu trúc / dữ liệu
    // =====================================================================

    /** Cấu trúc schema public (không gồm thứ tự cột, OID, đối tượng của extension) + cấu hình hệ thống. */
    private static Map<String, List<String>> schemaSnapshot(DataSource db) throws SQLException {
        Map<String, List<String>> s = new LinkedHashMap<>();
        s.put("extensions", rows(db, """
                SELECT e.extname || ' @' || n.nspname
                FROM pg_extension e JOIN pg_namespace n ON n.oid = e.extnamespace
                ORDER BY 1"""));
        s.put("relations", rows(db, """
                SELECT c.relname || ' kind=' || c.relkind::text || ' rls=' || c.relrowsecurity::text
                       || ' acl=' || coalesce(c.relacl::text, '-')
                FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p', 'v', 'm', 'S', 'f')
                ORDER BY 1"""));
        s.put("columns", rows(db, """
                SELECT table_name || '.' || column_name || ' ' || data_type
                       || coalesce('(' || character_maximum_length || ')', '')
                       || coalesce(' p=' || numeric_precision || ',' || numeric_scale, '')
                       || ' null=' || is_nullable || ' default=' || coalesce(column_default, '-')
                FROM information_schema.columns
                WHERE table_schema = 'public'
                ORDER BY 1"""));
        s.put("constraints", rows(db, """
                SELECT conrelid::regclass::text || '.' || conname || ' ' || pg_get_constraintdef(oid)
                FROM pg_constraint
                WHERE connamespace = 'public'::regnamespace AND conrelid <> 0
                ORDER BY 1"""));
        s.put("indexes", rows(db, """
                SELECT tablename || '.' || indexname || ' ' || indexdef
                FROM pg_indexes WHERE schemaname = 'public'
                ORDER BY 1"""));
        s.put("views", rows(db, """
                SELECT viewname || ' ' || definition FROM pg_views WHERE schemaname = 'public' ORDER BY 1"""));
        s.put("triggers", rows(db, """
                SELECT tgrelid::regclass::text || '.' || tgname || ' ' || pg_get_triggerdef(t.oid)
                FROM pg_trigger t JOIN pg_class c ON c.oid = t.tgrelid
                WHERE NOT t.tgisinternal AND c.relnamespace = 'public'::regnamespace
                ORDER BY 1"""));
        s.put("policies", rows(db, """
                SELECT tablename || '.' || policyname || ' ' || cmd || ' ' || roles::text
                       || ' using=' || coalesce(qual, '-') || ' check=' || coalesce(with_check, '-')
                FROM pg_policies WHERE schemaname = 'public'
                ORDER BY 1"""));
        s.put("functions", rows(db, """
                SELECT p.oid::regprocedure::text || ' | md5=' || md5(pg_get_functiondef(p.oid))
                       || ' | acl=' || coalesce(p.proacl::text, '-')
                FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
                WHERE n.nspname = 'public' AND p.prokind IN ('f', 'p')
                  AND NOT EXISTS (SELECT 1 FROM pg_depend d WHERE d.objid = p.oid AND d.deptype = 'e')
                ORDER BY 1"""));
        s.put("settings", rows(db, """
                SELECT setting_key || '=' || value || ' | ' || coalesce(description, '-')
                FROM platform_settings ORDER BY 1"""));
        return s;
    }

    /** Toàn bộ dòng của các bảng nghiệp vụ (bảng chưa có thì bỏ qua). */
    private static Map<String, List<String>> dataSnapshot(DataSource db) throws SQLException {
        Map<String, List<String>> s = new LinkedHashMap<>();
        for (String table : DATA_TABLES) {
            if (queryString(db, "SELECT to_regclass('public." + table + "')::text") != null) {
                s.put(table, rows(db, "SELECT row_to_json(t)::text FROM " + table + " t ORDER BY 1"));
            }
        }
        return s;
    }

    private static String constraint(Map<String, List<String>> snapshot, String name) {
        return snapshot.get("constraints").stream()
                .filter(c -> c.startsWith(name + " "))
                .findFirst()
                .orElseThrow(() -> new AssertionError("không thấy ràng buộc " + name));
    }

    private static List<String> functionNames(Map<String, List<String>> snapshot) {
        return snapshot.get("functions").stream().map(f -> f.substring(0, f.indexOf(" | "))).toList();
    }

    private static Map<String, List<String>> withoutFunctions(Map<String, List<String>> snapshot) {
        Map<String, List<String>> copy = new LinkedHashMap<>(snapshot);
        copy.remove("functions");
        return copy;
    }

    /** So từng phần, báo rõ dòng thiếu / thừa để dễ sửa khi schema và migration lệch nhau. */
    private static void assertSameSchema(Map<String, List<String>> expected, Map<String, List<String>> actual,
                                         String context) {
        assertEquals(expected.keySet(), actual.keySet(), context);
        StringBuilder diff = new StringBuilder();
        for (String section : expected.keySet()) {
            List<String> exp = expected.get(section);
            List<String> act = actual.get(section);
            if (exp.equals(act)) {
                continue;
            }
            List<String> missing = new ArrayList<>(exp);
            missing.removeAll(act);
            List<String> extra = new ArrayList<>(act);
            extra.removeAll(exp);
            diff.append("\n[").append(section).append("] thiếu: ").append(missing.isEmpty() ? exp : missing)
                    .append("\n[").append(section).append("] thừa: ").append(extra.isEmpty() ? act : extra);
        }
        assertEquals("", diff.toString(), context + ": cấu trúc DB khác nhau");
    }

    // =====================================================================
    // Hỗ trợ
    // =====================================================================

    /** Mỗi kịch bản một database mới (cùng cụm Postgres nhúng). */
    private static DataSource newDatabase() throws SQLException {
        String name = "mig_" + DB_SEQ.incrementAndGet();
        try (Connection c = pg.getPostgresDatabase().getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + name);
        }
        return pg.getDatabase("postgres", name);
    }

    private static void runFile(DataSource db, String file) throws IOException, SQLException {
        runSql(db, Files.readString(Path.of(file), StandardCharsets.UTF_8));
    }

    /**
     * Chạy cả script trên 1 kết nối riêng rồi đóng: script có BEGIN ... COMMIT mà lỗi giữa chừng thì transaction
     * dở bị hủy khi đóng kết nối, không ảnh hưởng lần kiểm tra sau.
     */
    private static void runSql(DataSource db, String sql) throws SQLException {
        try (Connection c = db.getConnection(); Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    /**
     * Chạy supabase_direct_setup.sql như SupabaseDirectSqlTest: máy chặn nạp thư viện C của extension unaccent
     * thì dùng hàm SQL thay thế (chỉ ở DB test).
     */
    private static void runDirectSetup(DataSource db) throws IOException, SQLException {
        String sql = Files.readString(Path.of(DIRECT), StandardCharsets.UTF_8);
        assertTrue(sql.contains(UNACCENT_EXTENSION), "file direct phải tạo extension unaccent");
        try (Connection c = db.getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE SCHEMA IF NOT EXISTS extensions");
            try {
                st.execute("CREATE EXTENSION IF NOT EXISTS unaccent WITH SCHEMA extensions");
            } catch (SQLException e) {
                st.execute("CREATE FUNCTION extensions.unaccent(text) RETURNS text LANGUAGE sql IMMUTABLE "
                        + "AS $$ SELECT $1 $$");
                sql = sql.replace(UNACCENT_EXTENSION, "");
            }
            st.execute(sql);
        }
    }

    private static String resource(String name) throws IOException {
        try (InputStream in = WalletV3MigrationTest.class.getResourceAsStream(name)) {
            assertNotNull(in, "thiếu file test " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static List<String> rows(DataSource db, String sql) throws SQLException {
        List<String> out = new ArrayList<>();
        try (Connection c = db.getConnection(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                out.add(rs.getString(1));
            }
        }
        return out;
    }

    private static String queryString(DataSource db, String sql) throws SQLException {
        List<String> r = rows(db, sql);
        assertEquals(1, r.size(), sql);
        return r.get(0);
    }

    private static long queryLong(DataSource db, String sql) throws SQLException {
        return Long.parseLong(queryString(db, sql));
    }
}
