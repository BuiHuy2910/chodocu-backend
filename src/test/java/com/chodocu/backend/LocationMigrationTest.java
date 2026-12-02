package com.chodocu.backend;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Kiểm tra location_migration.sql (khu vực Tỉnh / Thành phố -> Phường / Xã) trên Postgres nhúng riêng, không dùng
 * Spring, không chạm DB thật. Mỗi kịch bản dùng một database mới trong cùng cụm Postgres nhúng:
 * <ol>
 *   <li>DB cài mới (database_schema.sql -> migration): nạp đủ 34 tỉnh / thành phố và 3.321 phường / xã / đặc khu;
 *       CHỈ thêm bảng / cột / chỉ mục / chính sách mới (không đổi, không xóa gì có sẵn); chạy lại nhiều lần không ghi
 *       lại dòng danh mục nào và sửa lại dòng danh mục bị lệch;</li>
 *   <li>gán tỉnh cho dữ liệu cũ theo trường (universities): chỉ nơi RÕ RÀNG ở TP. Hồ Chí Minh, không bao giờ ghi đè,
 *       chạy lại thì điền nốt các dòng backend cũ tạo thêm; thử trên dữ liệu dựng riêng và trên seed_data.sql thật;</li>
 *   <li>quyền: provinces / wards bật RLS, anon / authenticated chỉ đọc (kể cả khi Supabase cấp sẵn mọi quyền cho bảng
 *       mới); Postgres thường không có 2 role đó vẫn chạy được;</li>
 *   <li>an toàn: thiếu bảng nền thì dừng và không đổi gì, lỗi giữa chừng thì không để lại gì; bảng / cột trường cũ vẫn
 *       còn nên backend cũ chạy bình thường.</li>
 * </ol>
 */
class LocationMigrationTest {

    private static final String SCHEMA = "database_schema.sql";
    private static final String SEED = "seed_data.sql";
    private static final String WALLET_V1 = "wallet_migration.sql";
    private static final String WALLET_V2 = "wallet_v2_migration.sql";
    private static final String V3 = "wallet_v3_direct_payment_migration.sql";
    private static final String DIRECT = "supabase_direct_setup.sql";
    private static final String MIGRATION = "location_migration.sql";
    private static final String UNACCENT_EXTENSION = "create extension if not exists unaccent with schema extensions;";
    private static final String STOPPED = "Dừng migration khu vực";
    private static final String NOTHING_WRITTEN = "Chưa có thay đổi nào được ghi";

    /** Mã 34 tỉnh / thành phố chính thức, tăng dần. */
    private static final List<Long> PROVINCE_IDS = List.of(1L, 4L, 8L, 11L, 12L, 14L, 15L, 19L, 20L, 22L, 24L, 25L,
            31L, 33L, 37L, 38L, 40L, 42L, 44L, 46L, 48L, 51L, 52L, 56L, 66L, 68L, 75L, 79L, 80L, 82L, 86L, 91L, 92L, 96L);

    private static final AtomicInteger DB_SEQ = new AtomicInteger();

    /** Cụm có sẵn role anon / authenticated như Supabase. */
    static EmbeddedPostgres pg;
    /** Cụm Postgres thường: không có 2 role đó. */
    static EmbeddedPostgres plainPg;

    @BeforeAll
    static void start() throws Exception {
        pg = EmbeddedPostgres.builder().setServerConfig("timezone", "UTC").start();
        try (Connection c = pg.getPostgresDatabase().getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE ROLE anon NOLOGIN");
            st.execute("CREATE ROLE authenticated NOLOGIN");
        }
        plainPg = EmbeddedPostgres.builder().setServerConfig("timezone", "UTC").start();
    }

    @AfterAll
    static void stop() throws Exception {
        try {
            if (pg != null) pg.close();
        } finally {
            if (plainPg != null) plainPg.close();
        }
    }

    // =====================================================================
    // (a) DB cài mới
    // =====================================================================

    @Test
    void freshInstallLoadsTheWholeCatalogue() throws Exception {
        DataSource db = freshInstall();

        assertEquals(34L, queryLong(db, "SELECT count(*) FROM provinces"));
        assertEquals(3321L, queryLong(db, "SELECT count(*) FROM wards"));
        assertEquals(PROVINCE_IDS, queryLongs(db, "SELECT id FROM provinces ORDER BY id"));
        assertEquals("Hà Nội", queryString(db, "SELECT name FROM provinces WHERE id = 1"));
        assertEquals("TP. Hồ Chí Minh", queryString(db, "SELECT name FROM provinces WHERE id = 79"));

        // 687 phường + 2.621 xã + 13 đặc khu, mọi tên đều có loại đơn vị ở đầu
        assertEquals(687L, queryLong(db, "SELECT count(*) FROM wards WHERE name LIKE 'Phường %'"));
        assertEquals(2621L, queryLong(db, "SELECT count(*) FROM wards WHERE name LIKE 'Xã %'"));
        assertEquals(13L, queryLong(db, "SELECT count(*) FROM wards WHERE name LIKE 'Đặc khu %'"));
        assertEquals(0L, queryLong(db, "SELECT count(*) FROM wards WHERE name !~ '^(Phường|Xã|Đặc khu) [^ ]'"));
        assertEquals("Xã Bắc Sơn", queryString(db, "SELECT name FROM wards WHERE id = 6325"), "tiền tố viết thường ở nguồn đã chuẩn hóa");
        assertEquals(20L, queryLong(db, "SELECT province_id FROM wards WHERE id = 6325"));

        // TP. Hồ Chí Minh: 113 phường + 54 xã + 1 đặc khu (Côn Đảo)
        assertEquals(113L, queryLong(db, "SELECT count(*) FROM wards WHERE province_id = 79 AND name LIKE 'Phường %'"));
        assertEquals(54L, queryLong(db, "SELECT count(*) FROM wards WHERE province_id = 79 AND name LIKE 'Xã %'"));
        assertEquals("Đặc khu Côn Đảo", queryString(db, "SELECT name FROM wards WHERE province_id = 79 AND name LIKE 'Đặc khu %'"));

        // Mọi phường / xã thuộc 1 tỉnh có thật; mọi tỉnh đều có phường / xã
        assertEquals(0L, queryLong(db, "SELECT count(*) FROM wards w LEFT JOIN provinces p ON p.id = w.province_id WHERE p.id IS NULL"));
        assertEquals(0L, queryLong(db, "SELECT count(*) FROM provinces p WHERE NOT EXISTS (SELECT 1 FROM wards w WHERE w.province_id = p.id)"));
        // Không trùng tên trong cùng tỉnh, không khoảng trắng thừa
        assertEquals(0L, queryLong(db, "SELECT count(*) FROM (SELECT 1 FROM wards GROUP BY province_id, name HAVING count(*) > 1) d"));
        assertEquals(0L, queryLong(db, "SELECT count(*) FROM (SELECT name FROM provinces UNION ALL SELECT name FROM wards) n "
                + "WHERE n.name <> btrim(n.name) OR n.name ~ '\\s{2,}'"));

        // Chỉ 2 cấp: không có bảng / cột quận huyện
        assertNull(queryString(db, "SELECT to_regclass('public.districts')::text"));
        assertEquals(0L, queryLong(db, "SELECT count(*) FROM information_schema.columns "
                + "WHERE table_schema = 'public' AND column_name ~* 'district'"));
    }

    @Test
    void migrationOnlyAddsLocationStructureAndKeepsEverythingElse() throws Exception {
        DataSource db = newDatabase();
        runFile(db, SCHEMA);
        Map<String, List<String>> before = schemaSnapshot(db);
        runFile(db, MIGRATION);
        Map<String, List<String>> after = schemaSnapshot(db);

        // Không có gì đang có bị đổi hay mất (backend cũ vẫn chạy được với DB đã migrate)
        for (String section : before.keySet()) {
            List<String> lost = new ArrayList<>(before.get(section));
            lost.removeAll(after.get(section));
            assertEquals(List.of(), lost, "[" + section + "] có thứ đang có bị đổi / mất sau migration");
        }

        assertEquals(List.of("provinces", "wards"), firstWords(added(before, after, "relations")));
        assertEquals(List.of("products.province_id", "products.ward_id", "provinces.id", "provinces.name", "users.province_id",
                        "users.ward_id", "wards.id", "wards.name", "wards.province_id"),
                firstWords(added(before, after, "columns")));
        assertEquals(List.of(), added(before, after, "functions"), "migration không tạo hàm nào ở schema public");
        assertEquals(List.of(), added(before, after, "triggers"));
        assertEquals(List.of(), added(before, after, "views"));
        assertEquals(List.of(), added(before, after, "extensions"));

        // 4 cột mới cho phép NULL (dòng cũ chưa có khu vực), kiểu BIGINT
        assertEquals(4L, queryLong(db, "SELECT count(*) FROM information_schema.columns WHERE table_schema = 'public' "
                + "AND table_name IN ('users', 'products') AND column_name IN ('province_id', 'ward_id') "
                + "AND is_nullable = 'YES' AND data_type = 'bigint'"));

        // Khóa ngoại: xóa tỉnh / phường xã thì cột của người dùng / tin đăng về NULL, wards -> provinces không tự xóa dây chuyền
        List<String> constraints = added(before, after, "constraints");
        assertEquals(7, constraints.size(), constraints.toString());
        for (String table : List.of("users", "products")) {
            assertTrue(constraints.contains(table + "." + table + "_province_id_fkey FOREIGN KEY (province_id) REFERENCES provinces(id) ON DELETE SET NULL"),
                    constraints.toString());
            assertTrue(constraints.contains(table + "." + table + "_ward_id_fkey FOREIGN KEY (ward_id) REFERENCES wards(id) ON DELETE SET NULL"),
                    constraints.toString());
        }
        assertTrue(constraints.contains("wards.wards_province_id_fkey FOREIGN KEY (province_id) REFERENCES provinces(id)"),
                constraints.toString());

        List<String> indexes = added(before, after, "indexes");
        assertEquals(6, indexes.size(), indexes.toString());
        for (String name : List.of("wards.idx_wards_province ", "users.idx_users_province ", "products.idx_products_province ",
                "products.idx_products_ward ", "provinces.provinces_pkey ", "wards.wards_pkey ")) {
            assertTrue(indexes.stream().anyMatch(i -> i.startsWith(name)), name + " trong " + indexes);
        }

        // Cái cũ còn nguyên: bảng trường, cột trường của người dùng / tin đăng, chỉ mục, điểm giao dịch cũ
        assertNotNull(queryString(db, "SELECT to_regclass('public.universities')::text"));
        assertEquals(2L, queryLong(db, "SELECT count(*) FROM information_schema.columns WHERE table_schema = 'public' "
                + "AND table_name IN ('users', 'products') AND column_name = 'university_id'"));
        assertEquals(1L, queryLong(db, "SELECT count(*) FROM pg_indexes WHERE indexname = 'idx_products_university'"));
        assertEquals(1L, queryLong(db, "SELECT count(*) FROM information_schema.columns WHERE table_schema = 'public' "
                + "AND table_name = 'products' AND column_name = 'pickup_spot'"));
    }

    @Test
    void rerunningTheMigrationChangesNothingAndRewritesNoCatalogueRow() throws Exception {
        DataSource db = freshInstall();
        Map<String, List<String>> schema = schemaSnapshot(db);
        List<String> provinces = rowVersions(db, "provinces");
        List<String> wards = rowVersions(db, "wards");
        assertEquals(34, provinces.size());
        assertEquals(3321, wards.size());

        runFile(db, MIGRATION);
        runFile(db, MIGRATION);

        assertSameSchema(schema, schemaSnapshot(db), "chạy lại migration");
        assertEquals(provinces, rowVersions(db, "provinces"), "chạy lại không được ghi lại dòng tỉnh nào (xmin đổi)");
        assertEquals(wards, rowVersions(db, "wards"), "chạy lại không được ghi lại dòng phường / xã nào (xmin đổi)");
    }

    @Test
    void rerunRepairsDriftedCatalogueRowsAndTouchesNothingElse() throws Exception {
        DataSource db = freshInstall();
        List<String> provinceContent = rows(db, "SELECT id || '|' || name FROM provinces ORDER BY id");
        List<String> wardContent = rows(db, "SELECT id || '|' || province_id || '|' || name FROM wards ORDER BY id");
        Map<String, String> provinceVersions = versions(db, "provinces");
        Map<String, String> wardVersions = versions(db, "wards");

        List<Long> hcmWards = queryLongs(db, "SELECT id FROM wards WHERE province_id = 79 ORDER BY id LIMIT 2");
        long moved = hcmWards.get(0);
        long deleted = hcmWards.get(1);
        exec(db, "UPDATE provinces SET name = 'Hà Nội (sai)' WHERE id = 1");
        exec(db, "UPDATE wards SET name = 'Xã Sai Tên' WHERE id = 6325");
        exec(db, "UPDATE wards SET province_id = 1 WHERE id = ?", moved);
        exec(db, "DELETE FROM wards WHERE id = ?", deleted);
        assertNotEquals(wardContent, rows(db, "SELECT id || '|' || province_id || '|' || name FROM wards ORDER BY id"));

        runFile(db, MIGRATION);

        assertEquals(provinceContent, rows(db, "SELECT id || '|' || name FROM provinces ORDER BY id"), "tỉnh được sửa lại");
        assertEquals(wardContent, rows(db, "SELECT id || '|' || province_id || '|' || name FROM wards ORDER BY id"),
                "phường / xã được sửa lại, dòng bị xóa được nạp lại");
        // Chỉ đúng các dòng bị lệch được ghi lại; mọi dòng khác giữ nguyên phiên bản (xmin)
        Map<String, String> provinceAfter = versions(db, "provinces");
        for (Map.Entry<String, String> e : provinceVersions.entrySet()) {
            if (e.getKey().equals("1")) {
                assertNotEquals(e.getValue(), provinceAfter.get("1"), "tỉnh bị sửa tên phải được ghi lại");
            } else {
                assertEquals(e.getValue(), provinceAfter.get(e.getKey()), "tỉnh " + e.getKey() + " không được đụng tới");
            }
        }
        Map<String, String> wardAfter = versions(db, "wards");
        for (Map.Entry<String, String> e : wardVersions.entrySet()) {
            boolean drifted = List.of("6325", String.valueOf(moved), String.valueOf(deleted)).contains(e.getKey());
            if (drifted) {
                assertNotEquals(e.getValue(), wardAfter.get(e.getKey()), "phường / xã " + e.getKey() + " phải được ghi lại");
            } else {
                assertEquals(e.getValue(), wardAfter.get(e.getKey()), "phường / xã " + e.getKey() + " không được đụng tới");
            }
        }
    }

    @Test
    void schemaFileRunAfterTheMigrationKeepsTheLocationStructure() throws Exception {
        DataSource db = freshInstall();
        Map<String, List<String>> schema = schemaSnapshot(db);
        List<String> wards = rowVersions(db, "wards");

        runFile(db, SCHEMA);

        assertSameSchema(schema, schemaSnapshot(db), "chạy lại database_schema.sql sau migration khu vực");
        assertEquals(wards, rowVersions(db, "wards"));
        assertEquals(34L, queryLong(db, "SELECT count(*) FROM provinces"));
    }

    // =====================================================================
    // (b) Gán tỉnh cho dữ liệu cũ theo trường
    // =====================================================================

    /** Trường cũ dựng cho test: tên / tên ngắn / địa chỉ và có nằm RÕ RÀNG ở TP. Hồ Chí Minh hay không. */
    private record Univ(String key, String name, String shortName, String address, boolean clearlyHoChiMinhCity) {
    }

    private static final List<Univ> UNIVERSITIES = List.of(
            // Dấu hiệu rõ ràng: TP.HCM / ĐHQG-HCM
            new Univ("tphcm", "Đại học Quốc gia TP.HCM", "ĐHQG-HCM", "Khu phố 6, Linh Trung", true),
            new Univ("thuduc", "Học viện Công nghệ Số", "HVCNS", "Khu phố 6, Linh Trung, Thủ Đức", true),
            // Dĩ An: giữa chuỗi (sau là dấu phẩy) và ở cuối chuỗi
            new Univ("dian_giua", "Trường Kỹ thuật Công nghiệp", "KTCN", "Số 1, Dĩ An, Bình Dương", true),
            new Univ("dian_cuoi", "Trường Nghề", "TN", "Phường Dĩ An", true),
            // Không phân biệt hoa thường với chữ không dấu
            new Univ("hcmc", "Campus hcmc", "CH", "1 Đường A", true),
            new Univ("hcmcity", "Foreign University", "FU", "Ho Chi Minh City, Vietnam", true),
            new Univ("tp_cach", "Trường Y Tế", "TYT", "12 Nguyễn Văn Bảo, TP Hồ Chí Minh", true),
            new Univ("thanhpho", "Trường Hoa Sen", "HSU", "Thành phố Hồ Chí Minh", true),
            new Univ("khongdau", "Truong Quoc Te", "TQT", "Thanh pho Ho Chi Minh", true),
            new Univ("tphcm_lien", "Trường TPHCM", "TP", "Số 5", true),
            new Univ("dhqg_cach", "Khu DHQG HCM", "KDHQG", "Số 6", true),
            // KHÔNG đủ dấu hiệu: "ĐHQG" đứng một mình (còn có ĐHQG Hà Nội), "Hồ Chí Minh" đứng một mình (tên đường / học viện),
            // "Dĩ Anh" (chỉ trùng 5 ký tự đầu), UEL (địa chỉ chỉ ghi P. Linh Xuân), trường không có địa chỉ
            new Univ("dhqg_hn", "Đại học Quốc gia Hà Nội", "ĐHQG", "144 Xuân Thủy, Cầu Giấy, Hà Nội", false),
            new Univ("hocvien", "Học viện Chính trị Quốc gia Hồ Chí Minh", "HVCT", "135 Nguyễn Phong Sắc, Cầu Giấy, Hà Nội", false),
            new Univ("dianh", "Đại học Dĩ Anh", "DAH", "Hà Nội", false),
            new Univ("uel", "Đại học Kinh tế - Luật (UEL)", "ĐH Kinh Tế - Luật", "Quốc lộ 1A, Khu phố 3, P. Linh Xuân", false),
            new Univ("khongdiachi", "Đại học Đà Nẵng", "DHDN", null, false));

    @Test
    void backfillAssignsHoChiMinhCityOnlyToUniversitiesClearlyThere() throws Exception {
        DataSource db = newDatabase();
        runFile(db, SCHEMA);
        for (Univ u : UNIVERSITIES) {
            exec(db, "INSERT INTO universities (name, short_name, address) VALUES (?, ?, ?)", u.name(), u.shortName(), u.address());
            insertUser(db, "u_" + u.key() + "@t.local", u.shortName());
        }
        insertUser(db, "seller@t.local", null);
        insertUser(db, "noun@t.local", null);
        for (Univ u : UNIVERSITIES) {
            insertProduct(db, "P_" + u.key(), "seller@t.local", u.shortName());
        }
        insertProduct(db, "P_noun", "seller@t.local", null);
        String legacyUsers = legacyFingerprint(db, "users");
        String legacyProducts = legacyFingerprint(db, "products");
        long clear = UNIVERSITIES.stream().filter(Univ::clearlyHoChiMinhCity).count();
        long unclear = UNIVERSITIES.size() - clear;

        List<String> notices = runNotices(db, MIGRATION);

        Map<String, String> users = pairs(db, "SELECT email, province_id::text FROM users");
        Map<String, String> products = pairs(db, "SELECT title, province_id::text FROM products");
        assertEquals(UNIVERSITIES.size() + 2, users.size());
        assertEquals(UNIVERSITIES.size() + 1, products.size());
        for (Univ u : UNIVERSITIES) {
            String expected = u.clearlyHoChiMinhCity() ? "79" : null;
            assertEquals(expected, users.get("u_" + u.key() + "@t.local"), "người dùng của trường " + u.key());
            assertEquals(expected, products.get("P_" + u.key()), "tin đăng của trường " + u.key());
        }
        assertNull(users.get("seller@t.local"), "người dùng không có trường thì không gán");
        assertNull(users.get("noun@t.local"));
        assertNull(products.get("P_noun"), "tin không có trường thì không gán");
        assertEquals(0L, queryLong(db, "SELECT count(*) FROM users WHERE ward_id IS NOT NULL"), "chỉ gán tỉnh, phường / xã để NULL");
        assertEquals(0L, queryLong(db, "SELECT count(*) FROM products WHERE ward_id IS NOT NULL"));
        // Chỉ cột province_id được điền, mọi cột cũ giữ nguyên
        assertEquals(legacyUsers, legacyFingerprint(db, "users"));
        assertEquals(legacyProducts, legacyFingerprint(db, "products"));

        // Báo cáo cho người chạy migration: số dòng đã gán và các trường chưa nhận diện
        assertTrue(notices.contains("Gán tỉnh tự động: " + clear + " người dùng, " + clear + " tin đăng -> TP. Hồ Chí Minh (mã tỉnh 79)."),
                notices.toString());
        String left = notices.stream().filter(n -> n.startsWith("Còn ")).findFirst().orElse("");
        assertTrue(left.startsWith("Còn " + unclear + " người dùng, " + unclear + " tin đăng có trường cũ nhưng chưa có tỉnh"), left);
        for (Univ u : UNIVERSITIES) {
            assertEquals(!u.clearlyHoChiMinhCity(), left.contains(u.name()), "báo cáo trường chưa nhận diện: " + u.key() + " / " + left);
        }
    }

    @Test
    void backfillNeverOverwritesAndRerunFillsRowsTheOldBackendAddedLater() throws Exception {
        DataSource db = newDatabase();
        runFile(db, SCHEMA);
        exec(db, "INSERT INTO universities (name, short_name, address) VALUES ('Đại học Thủ Đức', 'DHTD', 'Thủ Đức')");
        exec(db, "INSERT INTO universities (name, short_name, address) VALUES ('Đại học Kinh tế - Luật (UEL)', 'UEL', 'P. Linh Xuân')");
        insertUser(db, "keep_province@t.local", "DHTD");
        insertUser(db, "keep_ward@t.local", "DHTD");
        insertUser(db, "first@t.local", "DHTD");
        insertProduct(db, "keep_province", "keep_province@t.local", "DHTD");
        insertProduct(db, "first", "keep_province@t.local", "DHTD");
        runFile(db, MIGRATION);
        assertEquals("79", pairs(db, "SELECT email, province_id::text FROM users").get("first@t.local"));

        // Người dùng đã tự chọn Hà Nội (không ghi đè); dòng có phường / xã mà thiếu tỉnh cũng không đụng tới
        long hanoiWard = queryLong(db, "SELECT min(id) FROM wards WHERE province_id = 1");
        exec(db, "UPDATE users SET province_id = 1 WHERE email = 'keep_province@t.local'");
        exec(db, "UPDATE users SET province_id = NULL, ward_id = ? WHERE email = 'keep_ward@t.local'", hanoiWard);
        exec(db, "UPDATE products SET province_id = 1 WHERE title = 'keep_province'");
        // Backend CŨ vẫn chạy trong lúc chờ triển khai: tạo thêm dòng chỉ có trường cũ
        insertUser(db, "later_thuduc@t.local", "DHTD");
        insertUser(db, "later_uel@t.local", "UEL");
        insertProduct(db, "later_thuduc", "keep_province@t.local", "DHTD");
        insertProduct(db, "later_uel", "keep_province@t.local", "UEL");

        List<String> notices = runNotices(db, MIGRATION);

        Map<String, String> users = pairs(db, "SELECT email, province_id::text FROM users");
        assertEquals("1", users.get("keep_province@t.local"), "không ghi đè tỉnh người dùng đã chọn");
        assertNull(users.get("keep_ward@t.local"), "dòng đã có phường / xã thì không đụng tới");
        assertEquals(hanoiWard, queryLong(db, "SELECT ward_id FROM users WHERE email = 'keep_ward@t.local'"));
        assertEquals("79", users.get("first@t.local"), "dòng đã gán ở lần chạy trước giữ nguyên");
        assertEquals("79", users.get("later_thuduc@t.local"), "dòng backend cũ tạo thêm được điền nốt");
        assertNull(users.get("later_uel@t.local"), "trường không nhận diện vẫn để NULL");
        Map<String, String> products = pairs(db, "SELECT title, province_id::text FROM products");
        assertEquals("1", products.get("keep_province"));
        assertEquals("79", products.get("first"));
        assertEquals("79", products.get("later_thuduc"));
        assertNull(products.get("later_uel"));
        assertTrue(notices.contains("Gán tỉnh tự động: 1 người dùng, 1 tin đăng -> TP. Hồ Chí Minh (mã tỉnh 79)."), notices.toString());

        // Lần chạy thứ ba: không còn gì để điền, không dòng nào đổi
        List<String> usersBefore = rows(db, "SELECT row_to_json(u)::text FROM users u ORDER BY id");
        List<String> productsBefore = rows(db, "SELECT row_to_json(p)::text FROM products p ORDER BY id");
        List<String> third = runNotices(db, MIGRATION);
        assertEquals(usersBefore, rows(db, "SELECT row_to_json(u)::text FROM users u ORDER BY id"));
        assertEquals(productsBefore, rows(db, "SELECT row_to_json(p)::text FROM products p ORDER BY id"));
        assertTrue(third.contains("Gán tỉnh tự động: 0 người dùng, 0 tin đăng -> TP. Hồ Chí Minh (mã tỉnh 79)."), third.toString());
    }

    @Test
    void backfillOnTheRealSampleData() throws Exception {
        DataSource db = newDatabase();
        runFile(db, SCHEMA);
        runFile(db, SEED);
        long users = queryLong(db, "SELECT count(*) FROM users");
        long products = queryLong(db, "SELECT count(*) FROM products");
        long usersOfUel = queryLong(db, "SELECT count(*) FROM users x JOIN universities un ON un.id = x.university_id "
                + "WHERE un.short_name = 'ĐH Kinh Tế - Luật'");
        long productsOfUel = queryLong(db, "SELECT count(*) FROM products x JOIN universities un ON un.id = x.university_id "
                + "WHERE un.short_name = 'ĐH Kinh Tế - Luật'");
        assertTrue(users >= 20 && usersOfUel > 0, "seed phải có người dùng của UEL: " + users + " / " + usersOfUel);
        assertTrue(products > 0 && productsOfUel > 0, "seed phải có tin đăng của UEL: " + products + " / " + productsOfUel);
        assertEquals(0L, queryLong(db, "SELECT count(*) FROM users WHERE university_id IS NULL"), "seed: mọi người dùng đều có trường");

        List<String> notices = runNotices(db, MIGRATION);

        // Mọi trường mẫu nằm rõ ràng ở TP. Hồ Chí Minh (Thủ Đức / TP.HCM), trừ UEL (địa chỉ chỉ ghi P. Linh Xuân)
        assertEquals(0L, queryLong(db, "SELECT count(*) FROM users x JOIN universities un ON un.id = x.university_id "
                + "WHERE un.short_name <> 'ĐH Kinh Tế - Luật' AND x.province_id IS DISTINCT FROM 79"));
        assertEquals(0L, queryLong(db, "SELECT count(*) FROM products x JOIN universities un ON un.id = x.university_id "
                + "WHERE un.short_name <> 'ĐH Kinh Tế - Luật' AND x.province_id IS DISTINCT FROM 79"));
        assertEquals(0L, queryLong(db, "SELECT count(*) FROM users x JOIN universities un ON un.id = x.university_id "
                + "WHERE un.short_name = 'ĐH Kinh Tế - Luật' AND (x.province_id IS NOT NULL OR x.ward_id IS NOT NULL)"));
        assertEquals(0L, queryLong(db, "SELECT count(*) FROM products x JOIN universities un ON un.id = x.university_id "
                + "WHERE un.short_name = 'ĐH Kinh Tế - Luật' AND (x.province_id IS NOT NULL OR x.ward_id IS NOT NULL)"));
        assertEquals(users - usersOfUel, queryLong(db, "SELECT count(*) FROM users WHERE province_id = 79"));
        assertEquals(products - productsOfUel, queryLong(db, "SELECT count(*) FROM products WHERE province_id = 79"));
        assertEquals(0L, queryLong(db, "SELECT count(*) FROM users WHERE ward_id IS NOT NULL"));
        assertEquals(0L, queryLong(db, "SELECT count(*) FROM products WHERE ward_id IS NOT NULL"));
        assertTrue(notices.contains("Gán tỉnh tự động: " + (users - usersOfUel) + " người dùng, " + (products - productsOfUel)
                + " tin đăng -> TP. Hồ Chí Minh (mã tỉnh 79)."), notices.toString());
        String left = notices.stream().filter(n -> n.startsWith("Còn ")).findFirst().orElse("");
        assertTrue(left.contains("Trường chưa nhận diện: ĐH Kinh Tế - Luật (UEL)."), left);

        // Triển khai theo thứ tự khác (migration TRƯỚC, seed SAU, rồi chạy lại migration) cho đúng cùng kết quả
        DataSource other = newDatabase();
        runFile(other, SCHEMA);
        runFile(other, MIGRATION);
        runFile(other, SEED);
        assertEquals(0L, queryLong(other, "SELECT count(*) FROM users WHERE province_id IS NOT NULL"), "seed chưa có tỉnh");
        runFile(other, MIGRATION);
        assertEquals(rows(db, "SELECT id || '|' || coalesce(province_id::text, '-') FROM users ORDER BY id"),
                rows(other, "SELECT id || '|' || coalesce(province_id::text, '-') FROM users ORDER BY id"));
        assertEquals(rows(db, "SELECT id || '|' || coalesce(province_id::text, '-') FROM products ORDER BY id"),
                rows(other, "SELECT id || '|' || coalesce(province_id::text, '-') FROM products ORDER BY id"));
    }

    // =====================================================================
    // (c) Backend cũ vẫn chạy được với DB đã migrate; dọn dẹp tùy chọn về sau
    // =====================================================================

    @Test
    void oldBackendStillWorksAgainstAMigratedDatabase() throws Exception {
        DataSource db = freshInstall();
        exec(db, "INSERT INTO universities (name, short_name) VALUES ('Trường cũ', 'TC')");
        // Đúng như backend cũ: chỉ biết cột trường, không biết cột khu vực
        exec(db, "INSERT INTO users (email, password, full_name, student_id, university_id, dorm_area, verified_student) "
                + "VALUES ('old@t.local', 'x', 'Người cũ', 'SV1', (SELECT id FROM universities WHERE short_name = 'TC'), 'KTX A', TRUE)");
        exec(db, "INSERT INTO products (title, price, pickup_spot, university_id, seller_id) VALUES "
                + "('Tin cũ', 100000, 'Sảnh A', (SELECT id FROM universities WHERE short_name = 'TC'), "
                + "(SELECT id FROM users WHERE email = 'old@t.local'))");
        assertNull(queryString(db, "SELECT province_id FROM users WHERE email = 'old@t.local'"));
        assertNull(queryString(db, "SELECT ward_id FROM products WHERE title = 'Tin cũ'"));
        assertEquals(1L, queryLong(db, "SELECT count(*) FROM users u JOIN universities un ON un.id = u.university_id "
                + "JOIN products p ON p.seller_id = u.id AND p.university_id = un.id WHERE u.email = 'old@t.local'"));

        // Xóa phường / xã đang được dùng: cột về NULL (không chặn, không xóa dây chuyền); xóa tỉnh còn phường / xã thì bị chặn
        long ward = queryLong(db, "SELECT min(id) FROM wards WHERE province_id = 1");
        exec(db, "UPDATE users SET province_id = 1, ward_id = ? WHERE email = 'old@t.local'", ward);
        exec(db, "DELETE FROM wards WHERE id = ?", ward);
        assertEquals(1L, queryLong(db, "SELECT province_id FROM users WHERE email = 'old@t.local'"));
        assertNull(queryString(db, "SELECT ward_id FROM users WHERE email = 'old@t.local'"));
        assertEquals(1L, queryLong(db, "SELECT count(*) FROM users WHERE email = 'old@t.local'"));
        SQLException blocked = assertThrows(SQLException.class, () -> exec(db, "DELETE FROM provinces WHERE id = 1"));
        assertEquals("23503", blocked.getSQLState(), blocked.getMessage());
    }

    @Test
    void migrationAlsoRunsOnceTheLegacyUniversityStructureIsCleanedUp() throws Exception {
        DataSource db = freshInstall();
        long ward = queryLong(db, "SELECT min(id) FROM wards WHERE province_id = 79");
        exec(db, "INSERT INTO users (email, password, full_name, province_id, ward_id) VALUES ('new@t.local', 'x', 'Người mới', 79, ?)", ward);
        exec(db, "INSERT INTO products (title, price, seller_id, province_id, ward_id) VALUES "
                + "('Tin mới', 100000, (SELECT id FROM users WHERE email = 'new@t.local'), 79, ?)", ward);

        // Dọn dẹp tùy chọn đúng như ghi chú ở cuối phần giới thiệu của file migration
        exec(db, "ALTER TABLE products DROP COLUMN IF EXISTS university_id");
        exec(db, "ALTER TABLE users DROP COLUMN IF EXISTS university_id");
        exec(db, "DROP TABLE IF EXISTS universities");
        Map<String, List<String>> schema = schemaSnapshot(db);
        List<String> users = rows(db, "SELECT row_to_json(u)::text FROM users u ORDER BY id");
        List<String> products = rows(db, "SELECT row_to_json(p)::text FROM products p ORDER BY id");

        List<String> notices = runNotices(db, MIGRATION);

        assertTrue(notices.stream().anyMatch(n -> n.startsWith("Bỏ qua gán tỉnh tự động")), notices.toString());
        assertSameSchema(schema, schemaSnapshot(db), "chạy lại migration sau khi dọn trường cũ");
        assertEquals(users, rows(db, "SELECT row_to_json(u)::text FROM users u ORDER BY id"));
        assertEquals(products, rows(db, "SELECT row_to_json(p)::text FROM products p ORDER BY id"));

        // DB đã dọn trường cũ từ trước khi chạy migration lần đầu
        DataSource cleaned = newDatabase();
        runFile(cleaned, SCHEMA);
        exec(cleaned, "ALTER TABLE products DROP COLUMN IF EXISTS university_id");
        exec(cleaned, "ALTER TABLE users DROP COLUMN IF EXISTS university_id");
        exec(cleaned, "DROP TABLE IF EXISTS universities");
        runFile(cleaned, MIGRATION);
        assertEquals(34L, queryLong(cleaned, "SELECT count(*) FROM provinces"));
        assertEquals(3321L, queryLong(cleaned, "SELECT count(*) FROM wards"));
    }

    // =====================================================================
    // (d) Quyền: chỉ đọc cho anon / authenticated
    // =====================================================================

    @Test
    void supabaseRolesCanOnlyReadProvincesAndWardsEvenWhenNewTablesAreOpenByDefault() throws Exception {
        DataSource db = newDatabase();
        // Supabase cấp sẵn mọi quyền cho anon / authenticated trên bảng mới tạo ở schema public: mô phỏng đúng điều đó
        exec(db, "ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT ALL ON TABLES TO anon, authenticated");
        runFile(db, SCHEMA);
        exec(db, "CREATE TABLE probe_open_by_default (id INT)");
        assertTrue(hasPrivilege(db, "anon", "probe_open_by_default", "INSERT"), "mô phỏng Supabase: bảng mới mở sẵn mọi quyền");

        runFile(db, MIGRATION);
        List<String> acl = rows(db, "SELECT relname || ' ' || relrowsecurity::text || ' ' || coalesce(relacl::text, '-') "
                + "FROM pg_class WHERE relname IN ('provinces', 'wards') AND relkind = 'r' ORDER BY relname");
        assertEquals(2, acl.size());
        for (String table : List.of("provinces", "wards")) {
            assertTrue(queryBool(db, "SELECT relrowsecurity::text FROM pg_class WHERE relname = '" + table + "'"), table + " phải bật RLS");
            for (String role : List.of("anon", "authenticated")) {
                assertTrue(hasPrivilege(db, role, table, "SELECT"), role + " đọc được " + table);
                for (String privilege : List.of("INSERT", "UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER")) {
                    assertFalse(hasPrivilege(db, role, table, privilege), role + " không được " + privilege + " " + table);
                }
            }
        }
        List<String> policies = rows(db, "SELECT tablename || '|' || policyname || '|' || cmd || '|' || roles::text || '|' || qual "
                + "FROM pg_policies WHERE schemaname = 'public' AND tablename IN ('provinces', 'wards') ORDER BY 1");
        assertEquals(List.of("provinces|provinces public read|SELECT|{anon,authenticated}|true",
                "wards|wards public read|SELECT|{anon,authenticated}|true"), policies);

        // Dùng thật bằng từng role: đọc được, ghi bị từ chối
        for (String role : List.of("anon", "authenticated")) {
            try (Connection c = db.getConnection(); Statement st = c.createStatement()) {
                st.execute("SET ROLE " + role);
                assertEquals(34L, countOf(st, "SELECT count(*) FROM provinces"), role);
                assertEquals(3321L, countOf(st, "SELECT count(*) FROM wards"), role);
                assertDenied(st, "INSERT INTO provinces (id, name) VALUES (9999, 'Tỉnh giả')");
                assertDenied(st, "INSERT INTO wards (id, province_id, name) VALUES (999999, 1, 'Phường giả')");
                assertDenied(st, "UPDATE provinces SET name = 'Sửa trộm' WHERE id = 1");
                assertDenied(st, "UPDATE wards SET name = 'Sửa trộm' WHERE id = 6325");
                assertDenied(st, "DELETE FROM wards WHERE id = 6325");
                assertDenied(st, "DELETE FROM provinces WHERE id = 1");
                assertDenied(st, "TRUNCATE wards");
            }
        }
        assertEquals("Hà Nội", queryString(db, "SELECT name FROM provinces WHERE id = 1"));
        assertEquals("Xã Bắc Sơn", queryString(db, "SELECT name FROM wards WHERE id = 6325"));

        // Chạy lại: quyền và chính sách y nguyên (không nhân đôi chính sách)
        runFile(db, MIGRATION);
        assertEquals(acl, rows(db, "SELECT relname || ' ' || relrowsecurity::text || ' ' || coalesce(relacl::text, '-') "
                + "FROM pg_class WHERE relname IN ('provinces', 'wards') AND relkind = 'r' ORDER BY relname"));
        assertEquals(policies, rows(db, "SELECT tablename || '|' || policyname || '|' || cmd || '|' || roles::text || '|' || qual "
                + "FROM pg_policies WHERE schemaname = 'public' AND tablename IN ('provinces', 'wards') ORDER BY 1"));
    }

    @Test
    void runsOnPlainPostgresWithoutSupabaseRoles() throws Exception {
        DataSource db = newDatabase(plainPg);
        runFile(db, SCHEMA);
        assertEquals(0L, queryLong(db, "SELECT count(*) FROM pg_roles WHERE rolname IN ('anon', 'authenticated')"));

        List<String> notices = runNotices(db, MIGRATION);
        runFile(db, MIGRATION);

        assertTrue(notices.stream().anyMatch(n -> n.contains("Không có role anon / authenticated")), notices.toString());
        assertEquals(34L, queryLong(db, "SELECT count(*) FROM provinces"));
        assertEquals(3321L, queryLong(db, "SELECT count(*) FROM wards"));
        for (String table : List.of("provinces", "wards")) {
            assertTrue(queryBool(db, "SELECT relrowsecurity::text FROM pg_class WHERE relname = '" + table + "'"));
        }
        assertEquals(0L, queryLong(db, "SELECT count(*) FROM pg_policies WHERE tablename IN ('provinces', 'wards')"),
                "không có role thì không tạo chính sách / cấp quyền");
    }

    @Test
    void legacyDirectSetupStillAppliesAfterTheMigrationAndNeverOpensWritesOnTheCatalogue() throws Exception {
        DataSource db = newDatabase();
        for (String file : List.of(SCHEMA, WALLET_V1, WALLET_V2, V3, MIGRATION)) {
            runFile(db, file);
        }
        runDirectSetup(db);

        assertEquals(34L, queryLong(db, "SELECT count(*) FROM provinces"));
        assertEquals(3321L, queryLong(db, "SELECT count(*) FROM wards"));
        for (String role : List.of("anon", "authenticated")) {
            for (String table : List.of("provinces", "wards")) {
                for (String privilege : List.of("INSERT", "UPDATE", "DELETE", "TRUNCATE")) {
                    assertFalse(hasPrivilege(db, role, table, privilege), role + " không được " + privilege + " " + table);
                }
            }
        }
        // File direct thu hồi quyền đọc của 2 bảng mới (đúng như ghi chú trong migration): chạy lại migration cấp lại
        runFile(db, MIGRATION);
        for (String role : List.of("anon", "authenticated")) {
            for (String table : List.of("provinces", "wards")) {
                assertTrue(hasPrivilege(db, role, table, "SELECT"), role + " đọc lại được " + table);
                assertFalse(hasPrivilege(db, role, table, "INSERT"), role + " vẫn không ghi được " + table);
            }
        }
    }

    // =====================================================================
    // (e) An toàn: dừng sớm, lỗi giữa chừng không để lại gì
    // =====================================================================

    @Test
    void stopsWithoutChangingAnythingWhenTheBaseTablesAreMissing() throws Exception {
        DataSource empty = newDatabase();
        SQLException noTables = assertThrows(SQLException.class, () -> runFile(empty, MIGRATION));
        assertTrue(noTables.getMessage().contains(STOPPED), noTables.getMessage());
        assertTrue(noTables.getMessage().contains(NOTHING_WRITTEN), noTables.getMessage());
        assertNull(queryString(empty, "SELECT to_regclass('public.provinces')::text"));
        assertNull(queryString(empty, "SELECT to_regclass('public.wards')::text"));

        // Có users nhưng chưa có products: vẫn dừng, không thêm cột nào vào users
        DataSource onlyUsers = newDatabase();
        exec(onlyUsers, "CREATE TABLE users (id BIGSERIAL PRIMARY KEY, email VARCHAR(255))");
        SQLException noProducts = assertThrows(SQLException.class, () -> runFile(onlyUsers, MIGRATION));
        assertTrue(noProducts.getMessage().contains(STOPPED), noProducts.getMessage());
        assertNull(queryString(onlyUsers, "SELECT to_regclass('public.provinces')::text"));
        assertEquals(0L, queryLong(onlyUsers, "SELECT count(*) FROM information_schema.columns "
                + "WHERE table_name = 'users' AND column_name IN ('province_id', 'ward_id')"));

        // Chạy database_schema.sql rồi chạy lại migration thì được
        runFile(empty, SCHEMA);
        runFile(empty, MIGRATION);
        assertEquals(3321L, queryLong(empty, "SELECT count(*) FROM wards"));
    }

    @Test
    void failureHalfwayLeavesNothingBehindAndTheFileCanBeRerun() throws Exception {
        DataSource db = newDatabase();
        runFile(db, SCHEMA);
        // Bảng wards đã có sẵn nhưng khác cấu trúc: migration lỗi ở bước tạo chỉ mục, SAU khi đã tạo bảng provinces
        exec(db, "CREATE TABLE wards (id BIGINT PRIMARY KEY, name VARCHAR(150) NOT NULL)");

        SQLException failure = assertThrows(SQLException.class, () -> runFile(db, MIGRATION));
        assertTrue(failure.getMessage().contains("province_id"), failure.getMessage());

        // Cả file là 1 transaction: không còn bảng provinces, không có cột mới nào ở users / products
        assertNull(queryString(db, "SELECT to_regclass('public.provinces')::text"));
        assertEquals(0L, queryLong(db, "SELECT count(*) FROM information_schema.columns WHERE table_schema = 'public' "
                + "AND table_name IN ('users', 'products') AND column_name IN ('province_id', 'ward_id')"));
        assertEquals(0L, queryLong(db, "SELECT count(*) FROM wards"));

        // Gỡ nguyên nhân rồi chạy lại: thành công đầy đủ
        exec(db, "DROP TABLE wards");
        runFile(db, MIGRATION);
        assertEquals(34L, queryLong(db, "SELECT count(*) FROM provinces"));
        assertEquals(3321L, queryLong(db, "SELECT count(*) FROM wards"));
    }

    // =====================================================================
    // Ảnh chụp cấu trúc
    // =====================================================================

    /** Cấu trúc schema public (không gồm thứ tự cột, OID, đối tượng của extension). */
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
        return s;
    }

    private static void assertSameSchema(Map<String, List<String>> expected, Map<String, List<String>> actual, String context) {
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
            diff.append("\n[").append(section).append("] thiếu: ").append(missing)
                    .append("\n[").append(section).append("] thừa: ").append(extra);
        }
        assertEquals("", diff.toString(), context + ": cấu trúc DB khác nhau");
    }

    /** Các dòng có ở sau mà chưa có ở trước (theo từng phần của ảnh chụp). */
    private static List<String> added(Map<String, List<String>> before, Map<String, List<String>> after, String section) {
        List<String> added = new ArrayList<>(after.get(section));
        added.removeAll(before.get(section));
        return added;
    }

    /** Từ đầu tiên của mỗi dòng (tên bảng / cột), sắp tăng dần. */
    private static List<String> firstWords(List<String> lines) {
        return lines.stream().map(l -> l.substring(0, l.indexOf(' '))).sorted().toList();
    }

    /** "id:xmin" từng dòng: xmin đổi nghĩa là dòng đó đã bị ghi lại. */
    private static List<String> rowVersions(DataSource db, String table) throws SQLException {
        return rows(db, "SELECT id || ':' || xmin::text FROM " + table + " ORDER BY id");
    }

    private static Map<String, String> versions(DataSource db, String table) throws SQLException {
        Map<String, String> m = new LinkedHashMap<>();
        for (String line : rowVersions(db, table)) {
            String[] parts = line.split(":");
            m.put(parts[0], parts[1]);
        }
        return m;
    }

    /** Dấu vân tay các cột cũ (trước migration) của 1 bảng: migration chỉ được phép điền cột khu vực. */
    private static String legacyFingerprint(DataSource db, String table) throws SQLException {
        String columns = table.equals("users")
                ? "id, email, password, full_name, student_id, university_id, dorm_area, role, active, rating, completed_deals"
                : "id, title, price, pickup_spot, status, category_id, university_id, seller_id";
        return queryString(db, "SELECT md5(string_agg(concat_ws('|', " + columns + "), ',' ORDER BY id)) FROM " + table);
    }

    // =====================================================================
    // Dữ liệu dựng
    // =====================================================================

    private static void insertUser(DataSource db, String email, String universityShortName) throws SQLException {
        exec(db, "INSERT INTO users (email, password, full_name, student_id, university_id, dorm_area) "
                        + "VALUES (?, 'x', ?, 'SV', (SELECT id FROM universities WHERE short_name = ?), 'KTX A')",
                email, email, universityShortName);
    }

    private static void insertProduct(DataSource db, String title, String sellerEmail, String universityShortName)
            throws SQLException {
        exec(db, "INSERT INTO products (title, price, pickup_spot, university_id, seller_id) VALUES "
                        + "(?, 100000, 'Sảnh A', (SELECT id FROM universities WHERE short_name = ?), "
                        + "(SELECT id FROM users WHERE email = ?))",
                title, universityShortName, sellerEmail);
    }

    // =====================================================================
    // Hỗ trợ
    // =====================================================================

    /** DB cài mới: database_schema.sql rồi migration. */
    private static DataSource freshInstall() throws Exception {
        DataSource db = newDatabase();
        runFile(db, SCHEMA);
        runFile(db, MIGRATION);
        return db;
    }

    private static DataSource newDatabase() throws SQLException {
        return newDatabase(pg);
    }

    /** Mỗi kịch bản một database mới (cùng cụm Postgres nhúng). */
    private static DataSource newDatabase(EmbeddedPostgres cluster) throws SQLException {
        String name = "loc_" + DB_SEQ.incrementAndGet();
        try (Connection c = cluster.getPostgresDatabase().getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + name);
        }
        return cluster.getDatabase("postgres", name);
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

    /** Chạy migration và trả về các dòng RAISE NOTICE (thông báo cho người chạy). */
    private static List<String> runNotices(DataSource db, String file) throws IOException, SQLException {
        String sql = Files.readString(Path.of(file), StandardCharsets.UTF_8);
        List<String> notices = new ArrayList<>();
        try (Connection c = db.getConnection(); Statement st = c.createStatement()) {
            st.execute(sql);
            for (SQLWarning w = st.getWarnings(); w != null; w = w.getNextWarning()) {
                notices.add(w.getMessage());
            }
            for (SQLWarning w = c.getWarnings(); w != null; w = w.getNextWarning()) {
                notices.add(w.getMessage());
            }
        }
        return notices;
    }

    /** Một câu lệnh có tham số (chỉ dùng cho dữ liệu dựng của test). */
    private static void exec(DataSource db, String sql, Object... params) throws SQLException {
        try (Connection c = db.getConnection()) {
            if (params.length == 0) {
                try (Statement st = c.createStatement()) {
                    st.execute(sql);
                }
                return;
            }
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                for (int i = 0; i < params.length; i++) {
                    ps.setObject(i + 1, params[i]);
                }
                ps.executeUpdate();
            }
        }
    }

    /**
     * Chạy supabase_direct_setup.sql như WalletV3MigrationTest: máy chặn nạp thư viện C của extension unaccent thì dùng
     * hàm SQL thay thế (chỉ ở DB test).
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

    private static boolean hasPrivilege(DataSource db, String role, String table, String privilege) throws SQLException {
        return queryBool(db, "SELECT has_table_privilege('" + role + "', 'public." + table + "', '" + privilege + "')::text");
    }

    private static void assertDenied(Statement st, String sql) {
        SQLException e = assertThrows(SQLException.class, () -> st.execute(sql), sql);
        assertEquals("42501", e.getSQLState(), sql + " -> " + e.getMessage());
    }

    private static long countOf(Statement st, String sql) throws SQLException {
        try (ResultSet rs = st.executeQuery(sql)) {
            assertTrue(rs.next());
            return rs.getLong(1);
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

    /** Hai cột chữ -> bản đồ (cột 2 có thể NULL). */
    private static Map<String, String> pairs(DataSource db, String sql) throws SQLException {
        Map<String, String> out = new LinkedHashMap<>();
        try (Connection c = db.getConnection(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                out.put(rs.getString(1), rs.getString(2));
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

    private static boolean queryBool(DataSource db, String sql) throws SQLException {
        return Boolean.parseBoolean(queryString(db, sql));
    }

    private static List<Long> queryLongs(DataSource db, String sql) throws SQLException {
        return rows(db, sql).stream().map(Long::parseLong).toList();
    }
}
