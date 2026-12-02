package com.chodocu.backend;

import com.chodocu.backend.support.IntegrationTestBase;
import org.junit.jupiter.api.Test;

import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Toàn vẹn danh mục khu vực do location_migration.sql nạp (file chạy 2 lần khi dựng DB test nên cũng là kiểm tra chạy lại
 * không làm đổi dữ liệu): 34 tỉnh / thành phố, 3.321 phường / xã / đặc khu theo đơn vị hành chính từ 01/07/2025,
 * cấu trúc cột / khóa ngoại / chỉ mục, phần dữ liệu cũ được giữ nguyên và khu vực của dữ liệu mẫu.
 */
class LocationDatasetIntegrationTest extends IntegrationTestBase {

    /** 34 tỉnh / thành phố: mã chính thức -> tên ngắn hiển thị (không có tiền tố "Tỉnh " / "Thành phố "). */
    private static final Map<Long, String> PROVINCES = new LinkedHashMap<>();

    static {
        String[] names = {
                "1=Hà Nội", "4=Cao Bằng", "8=Tuyên Quang", "11=Điện Biên", "12=Lai Châu", "14=Sơn La", "15=Lào Cai",
                "19=Thái Nguyên", "20=Lạng Sơn", "22=Quảng Ninh", "24=Bắc Ninh", "25=Phú Thọ", "31=Hải Phòng",
                "33=Hưng Yên", "37=Ninh Bình", "38=Thanh Hóa", "40=Nghệ An", "42=Hà Tĩnh", "44=Quảng Trị", "46=Huế",
                "48=Đà Nẵng", "51=Quảng Ngãi", "52=Gia Lai", "56=Khánh Hòa", "66=Đắk Lắk", "68=Lâm Đồng", "75=Đồng Nai",
                "79=TP. Hồ Chí Minh", "80=Tây Ninh", "82=Đồng Tháp", "86=Vĩnh Long", "91=An Giang", "92=Cần Thơ",
                "96=Cà Mau"};
        for (String entry : names) {
            int eq = entry.indexOf('=');
            PROVINCES.put(Long.parseLong(entry.substring(0, eq)), entry.substring(eq + 1));
        }
    }

    /** Số phường / xã / đặc khu của từng tỉnh (mã tỉnh -> số lượng), tổng 3.321. */
    private static final Map<Long, Integer> WARDS_PER_PROVINCE = new LinkedHashMap<>();

    static {
        long[][] counts = {{1, 126}, {4, 56}, {8, 124}, {11, 45}, {12, 38}, {14, 75}, {15, 99}, {19, 92}, {20, 65},
                {22, 54}, {24, 99}, {25, 148}, {31, 114}, {33, 104}, {37, 129}, {38, 166}, {40, 130}, {42, 69},
                {44, 78}, {46, 40}, {48, 94}, {51, 96}, {52, 135}, {56, 65}, {66, 102}, {68, 124}, {75, 95},
                {79, 168}, {80, 96}, {82, 102}, {86, 124}, {91, 102}, {92, 103}, {96, 64}};
        for (long[] c : counts) {
            WARDS_PER_PROVINCE.put(c[0], (int) c[1]);
        }
    }

    @Test
    void catalogHasThirtyFourProvincesAndAllWards() {
        assertEquals(34L, count("SELECT COUNT(*) FROM provinces"));
        assertEquals(3321L, count("SELECT COUNT(*) FROM wards"));
        assertEquals(PROVINCES, mapOf("SELECT id, name FROM provinces ORDER BY id"), "mã và tên của 34 tỉnh / thành phố");
        assertEquals(3321, WARDS_PER_PROVINCE.values().stream().mapToInt(Integer::intValue).sum(),
                "bảng số phường / xã của test phải cộng đúng 3.321");
    }

    @Test
    void provinceNamesAreShortDisplayNames() {
        List<String> names = jdbc.queryForList("SELECT name FROM provinces", String.class);
        for (String name : names) {
            assertFalse(name.startsWith("Tỉnh ") || name.startsWith("Thành phố "), "bỏ tiền tố: " + name);
        }
        // Chỉ TP. Hồ Chí Minh có dạng viết tắt; 5 thành phố trực thuộc trung ương còn lại là tên gốc
        assertTrue(names.contains("TP. Hồ Chí Minh"));
        for (String city : List.of("Hà Nội", "Huế", "Hải Phòng", "Đà Nẵng", "Cần Thơ")) {
            assertTrue(names.contains(city), city);
        }
        assertEquals(1L, count("SELECT COUNT(*) FROM provinces WHERE name LIKE 'TP.%'"));
    }

    @Test
    void wardTypesFollowTheOfficialPrefixes() {
        assertEquals(687L, count("SELECT COUNT(*) FROM wards WHERE name LIKE 'Phường %'"));
        assertEquals(2621L, count("SELECT COUNT(*) FROM wards WHERE name LIKE 'Xã %'"));
        assertEquals(13L, count("SELECT COUNT(*) FROM wards WHERE name LIKE 'Đặc khu %'"));
        assertEquals(0L, count("SELECT COUNT(*) FROM wards WHERE name NOT LIKE 'Phường %' AND name NOT LIKE 'Xã %' "
                + "AND name NOT LIKE 'Đặc khu %'"), "mọi phường / xã đều có tiền tố loại đơn vị");

        // 13 đặc khu: mã -> (mã tỉnh, tên)
        Map<Long, String> specialZones = new TreeMap<>();
        jdbc.queryForList("SELECT id, province_id, name FROM wards WHERE name LIKE 'Đặc khu %' ORDER BY id")
                .forEach(r -> specialZones.put(((Number) r.get("id")).longValue(),
                        r.get("province_id") + ":" + r.get("name")));
        Map<Long, String> expected = new TreeMap<>();
        expected.put(6994L, "22:Đặc khu Vân Đồn");
        expected.put(7192L, "22:Đặc khu Cô Tô");
        expected.put(11914L, "31:Đặc khu Cát Hải");
        expected.put(11948L, "31:Đặc khu Bạch Long Vĩ");
        expected.put(19742L, "44:Đặc khu Cồn Cỏ");
        expected.put(20333L, "48:Đặc khu Hoàng Sa");
        expected.put(21548L, "51:Đặc khu Lý Sơn");
        expected.put(22736L, "56:Đặc khu Trường Sa");
        expected.put(23272L, "68:Đặc khu Phú Quý");
        expected.put(26732L, "79:Đặc khu Côn Đảo");
        expected.put(31078L, "91:Đặc khu Phú Quốc");
        expected.put(31105L, "91:Đặc khu Thổ Châu");
        expected.put(31108L, "91:Đặc khu Kiên Hải");
        assertEquals(expected, specialZones);
    }

    @Test
    void everyWardBelongsToAnExistingProvinceAndEveryProvinceHasWards() {
        assertEquals(0L, count("SELECT COUNT(*) FROM wards w LEFT JOIN provinces p ON p.id = w.province_id WHERE p.id IS NULL"),
                "không có phường / xã mồ côi");
        assertEquals(0L, count("SELECT COUNT(*) FROM provinces p WHERE NOT EXISTS (SELECT 1 FROM wards w WHERE w.province_id = p.id)"),
                "tỉnh nào cũng có phường / xã");

        Map<Long, Integer> perProvince = new LinkedHashMap<>();
        jdbc.queryForList("SELECT province_id, COUNT(*) AS n FROM wards GROUP BY province_id ORDER BY province_id")
                .forEach(r -> perProvince.put(((Number) r.get("province_id")).longValue(), ((Number) r.get("n")).intValue()));
        assertEquals(WARDS_PER_PROVINCE, perProvince, "số phường / xã của từng tỉnh");

        // Khóa ngoại thật sự có trong DB (không chỉ đúng dữ liệu hiện tại)
        assertEquals(1L, count("SELECT COUNT(*) FROM pg_constraint c WHERE c.conrelid = 'wards'::regclass AND c.contype = 'f' "
                + "AND c.confrelid = 'provinces'::regclass"));
    }

    @Test
    void catalogNamesAreCleanAndNotDuplicated() {
        for (String table : List.of("provinces", "wards")) {
            for (String name : jdbc.queryForList("SELECT name FROM " + table, String.class)) {
                assertEquals(name.strip(), name, table + ": khoảng trắng đầu / cuối: \"" + name + "\"");
                assertFalse(name.contains("  "), table + ": khoảng trắng đôi: \"" + name + "\"");
                assertTrue(Normalizer.isNormalized(name, Normalizer.Form.NFC), table + ": chưa chuẩn hóa NFC: " + name);
                assertTrue(name.codePoints().noneMatch(Character::isISOControl), table + ": ký tự điều khiển: " + name);
            }
        }
        assertEquals(0L, count("SELECT COUNT(*) FROM (SELECT province_id, name FROM wards GROUP BY province_id, name "
                + "HAVING COUNT(*) > 1) d"), "không có 2 phường / xã trùng tên trong cùng một tỉnh");
        assertEquals(0L, count("SELECT COUNT(*) FROM (SELECT name FROM provinces GROUP BY name HAVING COUNT(*) > 1) d"));
        assertEquals(0L, count("SELECT COUNT(*) FROM wards WHERE length(name) > 150 OR length(name) < 6"));
        // Tiền tố loại đơn vị luôn viết hoa chữ cái đầu (nguồn dữ liệu có đúng 1 dòng viết thường: mã 6325)
        assertEquals(0L, count("SELECT COUNT(*) FROM wards WHERE name ~ '^(phường|xã|đặc khu) '"));
        // Dấu nháy trong tên riêng (H’Leo, M’gar...) được giữ nguyên là dấu nháy cong U+2019
        assertEquals(7L, count("SELECT COUNT(*) FROM wards WHERE name LIKE '%’%'"));
        assertEquals(0L, count("SELECT COUNT(*) FROM wards WHERE name LIKE '%''%'"));
    }

    @Test
    void knownWardsSitUnderTheirOfficialProvince() {
        Map<Long, String> expected = new LinkedHashMap<>();
        expected.put(4L, "1:Phường Ba Đình");
        expected.put(9700L, "1:Xã Ba Vì");
        expected.put(26824L, "79:Phường Thủ Đức");
        expected.put(25942L, "79:Phường Dĩ An");
        expected.put(26800L, "79:Phường Linh Xuân");
        expected.put(26740L, "79:Phường Sài Gòn");
        expected.put(31078L, "91:Đặc khu Phú Quốc");
        expected.put(6325L, "20:Xã Bắc Sơn");
        for (Map.Entry<Long, String> e : expected.entrySet()) {
            Map<String, Object> row = jdbc.queryForMap("SELECT province_id, name FROM wards WHERE id = ?", e.getKey());
            assertEquals(e.getValue(), row.get("province_id") + ":" + row.get("name"), "phường / xã mã " + e.getKey());
        }
        // Phường Ba Đình (mã 4) thuộc Hà Nội: ghép với TP. Hồ Chí Minh là cặp sai
        assertEquals(0L, count("SELECT COUNT(*) FROM wards WHERE id = 4 AND province_id = 79"));
        assertEquals(1L, count("SELECT COUNT(*) FROM wards WHERE id = 4 AND province_id = 1"));
    }

    @Test
    void usersAndProductsCarryNullableLocationColumnsWithGuardedForeignKeys() {
        for (String table : List.of("users", "products")) {
            for (String column : List.of("province_id", "ward_id")) {
                Map<String, Object> info = jdbc.queryForMap("SELECT data_type, is_nullable FROM information_schema.columns "
                        + "WHERE table_schema = 'public' AND table_name = ? AND column_name = ?", table, column);
                assertEquals("bigint", info.get("data_type"), table + "." + column);
                assertEquals("YES", info.get("is_nullable"), table + "." + column + ": dòng cũ chưa có khu vực để NULL");
            }
            // Khóa ngoại -> provinces / wards, xóa tỉnh / phường xã thì chỉ bỏ liên kết (ON DELETE SET NULL)
            assertEquals(2L, count("SELECT COUNT(*) FROM pg_constraint c WHERE c.conrelid = '" + table + "'::regclass "
                    + "AND c.contype = 'f' AND c.confdeltype = 'n' AND c.confrelid IN ('provinces'::regclass, 'wards'::regclass)"),
                    table + ": khóa ngoại tới provinces / wards");
        }
        for (String index : List.of("idx_wards_province", "idx_users_province", "idx_products_province", "idx_products_ward")) {
            assertEquals(1L, count("SELECT COUNT(*) FROM pg_indexes WHERE schemaname = 'public' AND indexname = '" + index + "'"),
                    "chỉ mục " + index);
        }
    }

    @Test
    void legacyUniversityStructureIsKeptForRollbackSafety() {
        // location_migration.sql chỉ THÊM: bảng / cột cũ vẫn còn (backend cũ và các RPC cũ vẫn chạy được trên cùng DB)
        assertEquals(1L, count("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'public' "
                + "AND table_name = 'universities'"));
        for (String column : List.of("users.university_id", "products.university_id", "products.pickup_spot",
                "users.student_id", "users.dorm_area")) {
            String[] parts = column.split("\\.");
            assertEquals(1L, count("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = 'public' "
                    + "AND table_name = '" + parts[0] + "' AND column_name = '" + parts[1] + "'"), column);
        }
        assertEquals("YES", jdbc.queryForObject("SELECT is_nullable FROM information_schema.columns WHERE table_schema = 'public' "
                + "AND table_name = 'products' AND column_name = 'pickup_spot'", String.class), "pickup_spot không bắt buộc");
    }

    @Test
    void sampleDataSeededForADevelopmentDatabaseCarriesValidLocations() {
        // DataInitializer chạy khi dựng context (DB test trống): khu vực lấy từ danh mục đã nạp sẵn
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("admin@chodocu.edu.vn", "TP. Hồ Chí Minh");
        expected.put("minhthu@student.vnuhcm.edu.vn", "TP. Hồ Chí Minh");
        expected.put("hoangyen@hcmut.edu.vn", "TP. Hồ Chí Minh");
        expected.put("hoangphuc@uit.edu.vn", "TP. Hồ Chí Minh");
        expected.put("ngocanh@hcmus.edu.vn", "Hà Nội");
        for (Map.Entry<String, String> e : expected.entrySet()) {
            Map<String, Object> row = jdbc.queryForMap("SELECT p.name AS province_name, w.province_id = u.province_id AS same_province "
                    + "FROM users u JOIN provinces p ON p.id = u.province_id JOIN wards w ON w.id = u.ward_id "
                    + "WHERE u.email = ?", e.getKey());
            assertEquals(e.getValue(), row.get("province_name"), e.getKey());
            assertEquals(Boolean.TRUE, row.get("same_province"), e.getKey() + ": phường / xã phải thuộc đúng tỉnh");
        }
        String sampleSellers = "('admin@chodocu.edu.vn', 'minhthu@student.vnuhcm.edu.vn', 'hoangyen@hcmut.edu.vn', "
                + "'hoangphuc@uit.edu.vn', 'ngocanh@hcmus.edu.vn')";
        assertTrue(count("SELECT COUNT(*) FROM products p JOIN users u ON u.id = p.seller_id WHERE u.email IN " + sampleSellers) > 0,
                "có tin mẫu");
        assertEquals(0L, count("SELECT COUNT(*) FROM products p JOIN users u ON u.id = p.seller_id WHERE u.email IN "
                + sampleSellers + " AND (p.province_id IS NULL OR p.ward_id IS NULL)"), "tin mẫu đều có khu vực");
    }

    // ---------------------------------------------------------------- hỗ trợ

    private long count(String sql) {
        Long n = jdbc.queryForObject(sql, Long.class);
        return n == null ? 0 : n;
    }

    private Map<Long, String> mapOf(String sql) {
        Map<Long, String> map = new LinkedHashMap<>();
        jdbc.queryForList(sql).forEach(r -> map.put(((Number) r.get("id")).longValue(), (String) r.get("name")));
        return map;
    }
}
