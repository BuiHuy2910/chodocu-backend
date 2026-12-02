package com.chodocu.backend;

import com.chodocu.backend.dto.order.OrderResponse;
import com.chodocu.backend.entity.Product;
import com.chodocu.backend.entity.Province;
import com.chodocu.backend.entity.User;
import com.chodocu.backend.entity.Ward;
import com.chodocu.backend.enums.Role;
import com.chodocu.backend.support.ApiTestBase;
import com.chodocu.backend.support.VietnameseAlphabet;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Dữ liệu trang quản trị theo khu vực: thống kê tin theo tỉnh, lọc tin / hàng chờ duyệt theo TÊN tỉnh,
 * danh sách tài khoản / đơn hàng mang khu vực và danh sách ví (cột vị trí Object[] đổi chỗ khi thay trường bằng tỉnh + phường / xã
 * nên phải kiểm tra từng trường với dữ liệu thật, không chỉ xem có chạy hay không).
 */
class AdminLocationApiIntegrationTest extends ApiTestBase {

    User admin;
    User moderator;
    User seller;

    @BeforeEach
    void setUp() {
        admin = newUser(Role.ADMIN);
        moderator = newUser(Role.MODERATOR);
        seller = newUser(Role.STUDENT);
    }

    // =====================================================================
    // Thống kê tổng quan: tin theo tỉnh
    // =====================================================================

    @Test
    void dashboardCountsListingsPerProvinceWithTheRightNumbers() throws Exception {
        Province quangNinh = province("Quảng Ninh");
        Province bacNinh = province("Bắc Ninh");
        adminStatsCache.invalidate();
        Map<String, Long> before = statsByProvince(admin);

        // 3 tin ở Quảng Ninh (đủ trạng thái), 1 tin ở Bắc Ninh, 1 tin cũ chưa có khu vực (không tính vào đâu cả)
        newProduct(seller, 100_000, quangNinh, ward(quangNinh, 0));
        Product b = newProduct(seller, 100_000, quangNinh, ward(quangNinh, 1));
        Product c = newProduct(seller, 100_000, quangNinh, ward(quangNinh, 2));
        setStatus(b, "PENDING");
        setStatus(c, "SOLD");
        newProduct(seller, 100_000, bacNinh, ward(bacNinh, 0));
        newProduct(seller, 100_000, null, null);
        adminStatsCache.invalidate();

        MvcResult res = mvc.perform(as(admin, get("/api/admin/stats")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andReturn();
        JsonNode stats = data(res);
        Map<String, Long> after = fieldsToMap(stats.get("productsByProvince"));

        assertEquals(before.getOrDefault("Quảng Ninh", 0L) + 3, after.get("Quảng Ninh"), "3 tin mới ở Quảng Ninh");
        assertEquals(before.getOrDefault("Bắc Ninh", 0L) + 1, after.get("Bắc Ninh"), "1 tin mới ở Bắc Ninh");
        // Đối chiếu với câu SQL độc lập: đúng tên tỉnh, đúng số lượng, tin chưa có khu vực không được đếm
        assertEquals(productsPerProvinceInDb(), after);
        assertEquals(jdbc.queryForObject("SELECT COUNT(*) FROM products WHERE province_id IS NOT NULL", Long.class),
                after.values().stream().mapToLong(Long::longValue).sum());
        // Nhiều tin nhất trước
        List<Long> counts = new ArrayList<>(after.values());
        for (int i = 1; i < counts.size(); i++) {
            assertTrue(counts.get(i - 1) >= counts.get(i), "phải sắp giảm dần theo số tin: " + after);
        }
        // Tên khóa là tên tỉnh (không phải mã, không phải tên trường)
        Set<String> provinceNames = new HashSet<>(jdbc.queryForList("SELECT name FROM provinces", String.class));
        assertTrue(provinceNames.containsAll(after.keySet()), after.keySet().toString());

        // Trường cũ đã bỏ; các chỉ số khác vẫn còn
        assertFalse(stats.has("productsByUniversity"), "không còn thống kê theo trường");
        assertEquals(jdbc.queryForObject("SELECT COUNT(*) FROM products", Long.class), stats.get("totalProducts").asLong());
        assertEquals(jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE role = 'STUDENT'", Long.class),
                stats.get("totalStudents").asLong());
        assertTrue(stats.get("productsByCategory").isObject());

        // Kiểm duyệt viên xem được thống kê theo tỉnh (không có số liệu tài chính)
        adminStatsCache.invalidate();
        mvc.perform(as(moderator, get("/api/admin/stats")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.productsByProvince['Quảng Ninh']").value(after.get("Quảng Ninh")))
                .andExpect(jsonPath("$.data.totalPlatformFees").value(nullValue()));
    }

    // =====================================================================
    // Danh sách tin và hàng chờ duyệt: lọc theo TÊN tỉnh
    // =====================================================================

    @Test
    void adminProductListFiltersByProvinceName() throws Exception {
        Province laiChau = province("Lai Châu");
        Province caMau = province("Cà Mau");
        String tag = token();
        Product approved = listing(tag, "approved", laiChau, ward(laiChau, 0));
        Product pending = listing(tag, "pending", laiChau, ward(laiChau, 1));
        setStatus(pending, "PENDING");
        Product other = listing(tag, "other", caMau, ward(caMau, 0));
        Product legacy = listing(tag, "legacy", null, null);

        // Lọc theo tên tỉnh: chỉ tin của tỉnh đó, mọi trạng thái
        MvcResult res = mvc.perform(as(admin, get("/api/admin/products").param("province", "Lai Châu")
                        .param("keyword", tag).param("size", "100")))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals(ids(approved, pending), contentIds(res));
        for (JsonNode p : data(res).get("content")) {
            assertEquals("Lai Châu", p.get("provinceName").asText());
            assertTrue(p.get("wardName").asText().startsWith("Phường ") || p.get("wardName").asText().startsWith("Xã ")
                    || p.get("wardName").asText().startsWith("Đặc khu "), p.toString());
            assertEquals(seller.getEmail(), p.get("seller").get("email").asText(), "admin thấy đủ thông tin người bán");
        }
        // Kèm trạng thái
        assertEquals(ids(pending), contentIds(mvc.perform(as(admin, get("/api/admin/products").param("province", "Lai Châu")
                .param("status", "PENDING").param("keyword", tag))).andExpect(status().isOk()).andReturn()));
        // Không lọc (tham số rỗng / không gửi): đủ 4 tin kể cả tin cũ chưa có khu vực
        assertEquals(ids(approved, pending, other, legacy), contentIds(mvc.perform(as(admin, get("/api/admin/products")
                .param("province", "").param("keyword", tag).param("size", "100"))).andExpect(status().isOk()).andReturn()));
        assertEquals(ids(approved, pending, other, legacy), contentIds(mvc.perform(as(admin, get("/api/admin/products")
                .param("keyword", tag).param("size", "100"))).andExpect(status().isOk()).andReturn()));
        // Khớp chính xác tên tỉnh (không phải "bắt đầu bằng", không phân biệt dấu / hoa thường), tỉnh không tồn tại thì rỗng
        for (String notAProvince : List.of("Lai", "lai châu", "Lai Chau", "Tỉnh Lai Châu", "Không có tỉnh này")) {
            MvcResult none = mvc.perform(as(admin, get("/api/admin/products").param("province", notAProvince).param("keyword", tag)))
                    .andExpect(status().isOk()).andReturn();
            assertEquals(Set.of(), contentIds(none), "tên tỉnh \"" + notAProvince + "\" không khớp chính xác");
        }
        // Khoảng trắng thừa hai đầu được bỏ đi
        assertEquals(ids(approved, pending), contentIds(mvc.perform(as(admin, get("/api/admin/products")
                .param("province", "  Lai Châu ").param("keyword", tag))).andExpect(status().isOk()).andReturn()));

        // Tổng số khớp đúng câu SQL độc lập; kiểm duyệt viên cũng lọc được
        long expected = jdbc.queryForObject("SELECT COUNT(*) FROM products p JOIN provinces pv ON pv.id = p.province_id "
                + "WHERE pv.name = 'Lai Châu'", Long.class);
        mvc.perform(as(moderator, get("/api/admin/products").param("province", "Lai Châu")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(expected));
    }

    @Test
    void pendingQueueExposesProvincesAndFiltersByProvinceName() throws Exception {
        Province caoBang = province("Cao Bằng");
        Province caMau = province("Cà Mau");
        Province langSon = province("Lạng Sơn");
        String tag = token();
        Product p1 = listing(tag, "p1", caoBang, ward(caoBang, 0));
        Product p2 = listing(tag, "p2", caoBang, ward(caoBang, 1));
        Product p3 = listing(tag, "p3", caMau, ward(caMau, 0));
        Product legacy = listing(tag, "legacy", null, null);
        listing(tag, "approved", langSon, ward(langSon, 0)); // đã duyệt: không nằm trong hàng chờ
        for (Product p : List.of(p1, p2, p3, legacy)) {
            setStatus(p, "PENDING");
        }
        adminStatsCache.invalidate();

        // Không lọc
        MvcResult all = mvc.perform(as(moderator, get("/api/admin/products/pending-queue").param("keyword", tag).param("size", "100")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andReturn();
        JsonNode queue = data(all);
        assertFalse(queue.has("schools"), "không còn danh sách trường");
        assertEquals(ids(p1, p2, p3, legacy), idsOf(queue.get("page").get("content")), "tin cũ chưa có khu vực vẫn nằm trong hàng chờ");
        for (JsonNode p : queue.get("page").get("content")) {
            if (p.get("id").asLong() == legacy.getId()) {
                assertTrue(p.get("provinceName").isNull() && p.get("wardName").isNull(), p.toString());
            }
        }

        // Danh sách tỉnh của bộ lọc: đúng các tỉnh đang có tin chờ duyệt, theo thứ tự chữ cái tiếng Việt
        List<String> provinces = new ArrayList<>();
        queue.get("provinces").forEach(n -> provinces.add(n.asText()));
        List<String> expectedProvinces = jdbc.queryForList("SELECT DISTINCT pv.name FROM products p "
                + "JOIN provinces pv ON pv.id = p.province_id WHERE p.status = 'PENDING'", String.class).stream()
                .sorted(VietnameseAlphabet.ORDER).toList();
        assertEquals(expectedProvinces, provinces);
        assertTrue(provinces.containsAll(List.of("Cao Bằng", "Cà Mau")), provinces.toString());
        assertFalse(provinces.contains("Lạng Sơn"), "tin đã duyệt không tính vào hàng chờ");
        assertTrue(provinces.indexOf("Cà Mau") < provinces.indexOf("Cao Bằng"), "\"Cà Mau\" đứng trước \"Cao Bằng\"");
        assertEquals(jdbc.queryForObject("SELECT COUNT(*) FROM products WHERE status = 'PENDING'", Long.class),
                queue.get("totalPending").asLong());

        // Lọc theo tên tỉnh (tham số "province")
        adminStatsCache.invalidate();
        MvcResult filtered = mvc.perform(as(moderator, get("/api/admin/products/pending-queue").param("province", "Cao Bằng")
                        .param("keyword", tag)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode inCaoBang = data(filtered);
        assertEquals(ids(p1, p2), idsOf(inCaoBang.get("page").get("content")));
        assertEquals(2, inCaoBang.get("page").get("totalElements").asInt());
        for (JsonNode p : inCaoBang.get("page").get("content")) {
            assertEquals("Cao Bằng", p.get("provinceName").asText());
            assertEquals("PENDING", p.get("status").asText());
        }
        List<String> stillAll = new ArrayList<>();
        inCaoBang.get("provinces").forEach(n -> stillAll.add(n.asText()));
        assertEquals(expectedProvinces, stillAll, "bộ lọc tỉnh luôn liệt kê đủ các tỉnh có tin chờ duyệt");

        // Lọc theo tên tỉnh + từ khóa; tên không tồn tại thì rỗng; tham số cũ "school" bị bỏ qua
        assertEquals(ids(p3), idsOf(data(mvc.perform(as(moderator, get("/api/admin/products/pending-queue")
                .param("province", "Cà Mau").param("keyword", tag))).andExpect(status().isOk()).andReturn())
                .get("page").get("content")));
        assertEquals(Set.of(), idsOf(data(mvc.perform(as(moderator, get("/api/admin/products/pending-queue")
                .param("province", "Hà Nam").param("keyword", tag))).andExpect(status().isOk()).andReturn())
                .get("page").get("content")));
        assertEquals(ids(p1, p2, p3, legacy), idsOf(data(mvc.perform(as(moderator, get("/api/admin/products/pending-queue")
                .param("school", "KTX Khu B").param("keyword", tag).param("size", "100"))).andExpect(status().isOk()).andReturn())
                .get("page").get("content")), "tham số cũ \"school\" không còn tác dụng");
    }

    @Test
    void pendingQueueIsEmptyAndConsistentWhenNothingIsPending() throws Exception {
        // Tạm duyệt hết tin chờ duyệt đang có trong DB dùng chung, kiểm tra xong thì trả về như cũ
        List<Long> pendingIds = jdbc.queryForList("SELECT id FROM products WHERE status = 'PENDING'", Long.class);
        jdbc.update("UPDATE products SET status = 'APPROVED' WHERE status = 'PENDING'");
        try {
            adminStatsCache.invalidate();
            mvc.perform(as(admin, get("/api/admin/products/pending-queue")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.totalPending").value(0))
                    .andExpect(jsonPath("$.data.provinces.length()").value(0))
                    .andExpect(jsonPath("$.data.categories.length()").value(0))
                    .andExpect(jsonPath("$.data.page.content.length()").value(0));
            // Có tin chờ duyệt trở lại thì danh sách tỉnh hiện ngay (cache được xóa khi tin thay đổi qua service)
            Province caoBang = province("Cao Bằng");
            Product product = newProduct(seller, 100_000, caoBang, ward(caoBang, 0));
            setStatus(product, "PENDING");
            adminStatsCache.invalidate();
            mvc.perform(as(admin, get("/api/admin/products/pending-queue")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.totalPending").value(1))
                    .andExpect(jsonPath("$.data.provinces[0]").value("Cao Bằng"))
                    .andExpect(jsonPath("$.data.provinces.length()").value(1));
            setStatus(product, "APPROVED");
        } finally {
            if (!pendingIds.isEmpty()) {
                jdbc.update("UPDATE products SET status = 'PENDING' WHERE id IN ("
                        + pendingIds.stream().map(String::valueOf).collect(Collectors.joining(",")) + ")");
            }
            adminStatsCache.invalidate();
        }
    }

    // =====================================================================
    // Danh sách tài khoản và đơn hàng
    // =====================================================================

    @Test
    void adminUserListShowsEachUsersLocation() throws Exception {
        Province tuyenQuang = province("Tuyên Quang");
        Ward ward = ward(tuyenQuang, 4);
        String tag = token();
        User located = account("users-" + tag + "-a", tuyenQuang, ward);
        User legacy = account("users-" + tag + "-b", null, null);

        MvcResult res = mvc.perform(as(admin, get("/api/admin/users").param("keyword", "users-" + tag).param("size", "50")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2))
                .andReturn();
        Map<Long, JsonNode> byId = new LinkedHashMap<>();
        data(res).get("content").forEach(u -> byId.put(u.get("id").asLong(), u));
        JsonNode a = byId.get(located.getId());
        assertEquals("Tuyên Quang", a.get("provinceName").asText());
        assertEquals(ward.getName(), a.get("wardName").asText());
        assertEquals(tuyenQuang.getId(), a.get("provinceId").asLong());
        assertEquals(ward.getId(), a.get("wardId").asLong());
        JsonNode b = byId.get(legacy.getId());
        assertTrue(b.get("provinceName").isNull() && b.get("wardName").isNull() && b.get("provinceId").isNull(), b.toString());
        for (JsonNode u : byId.values()) {
            assertFalse(u.has("studentId") || u.has("universityName") || u.has("universityShortName"), u.toString());
            assertTrue(u.get("email").asText().startsWith("users-" + tag), u.toString());
        }
    }

    @Test
    void adminOrderListCarriesTheLocationOfTheProductAndBothParties() throws Exception {
        Province soc = province("Sơn La");
        Province tay = province("Tây Ninh");
        Province vinh = province("Vĩnh Long");
        User locatedSeller = newUser(Role.STUDENT, soc, ward(soc, 1));
        User locatedBuyer = newUser(Role.STUDENT, tay, ward(tay, 2));
        Product product = newProduct(locatedSeller, 150_000, vinh, ward(vinh, 3));
        OrderResponse order = placeOrder(locatedBuyer, product, "CASH");

        MvcResult res = mvc.perform(as(admin, get("/api/admin/orders").param("keyword", order.getOrderCode())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.content[0].orderCode").value(order.getOrderCode()))
                .andExpect(jsonPath("$.data.content[0].meetupLocation").value(MEETUP_PLACE))
                .andReturn();
        JsonNode row = data(res).get("content").get(0);
        assertEquals("Vĩnh Long", row.get("product").get("provinceName").asText());
        assertEquals(ward(vinh, 3).getName(), row.get("product").get("wardName").asText());
        assertEquals("Sơn La", row.get("seller").get("provinceName").asText());
        assertEquals(ward(soc, 1).getName(), row.get("seller").get("wardName").asText());
        assertEquals("Tây Ninh", row.get("buyer").get("provinceName").asText());
        assertEquals(ward(tay, 2).getName(), row.get("buyer").get("wardName").asText());
        // Tin trong đơn mang người bán với khu vực của người bán (khác khu vực của tin)
        assertEquals("Sơn La", row.get("product").get("seller").get("provinceName").asText());
    }

    // =====================================================================
    // Danh sách ví: ánh xạ cột theo vị trí (Object[]) với dữ liệu thật
    // =====================================================================

    @Test
    void walletListMapsEveryColumnToTheRightFieldIncludingTheNewLocationNames() throws Exception {
        String tag = token();
        Province quangTri = province("Quảng Trị");
        Ward quangTriWard = ward(quangTri, 6);
        User funded = account("walletloc-" + tag + "-a", quangTri, quangTriWard);
        User legacy = account("walletloc-" + tag + "-b", null, null);
        User provinceOnly = account("walletloc-" + tag + "-c", province("Cà Mau"), null);

        // Ví có cả số dư khả dụng lẫn phí sàn đang giữ (2 số khác nhau để phát hiện lệch cột)
        credit(admin, funded, 100_000);
        User buyer = newUser(Role.STUDENT);
        Product product = newProduct(funded, 200_000);
        OrderResponse order = placeOrder(buyer, product, "CASH");
        orderService.acceptOrder(order.getId(), funded.getEmail(), null);
        long fee = order.getPlatformFeeAmount().longValue();
        assertTrue(fee > 0 && fee != 100_000 - fee, "phí giữ phải khác số dư còn lại để kiểm tra lệch cột");

        MvcResult res = mvc.perform(as(admin, get("/api/admin/wallets").param("keyword", "walletloc-" + tag).param("size", "50")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.totalElements").value(3))
                .andExpect(jsonPath("$.data.meta.walletCount").exists())
                .andExpect(jsonPath("$.data.meta.reconciled").value(true))
                .andReturn();
        JsonNode content = data(res).get("content");
        assertEquals(3, content.size());
        // Ví nhiều tiền nhất trước; cùng 0 đồng thì tài khoản mới hơn trước
        assertEquals(List.of(funded.getId(), provinceOnly.getId(), legacy.getId()),
                StreamSupport.stream(content.spliterator(), false).map(r -> r.get("userId").asLong()).toList());

        // Từng dòng đối chiếu với câu SQL độc lập
        for (JsonNode row : content) {
            long userId = row.get("userId").asLong();
            Map<String, Object> db = jdbc.queryForMap("SELECT u.full_name, u.email, u.phone, u.role, u.active, p.name AS province_name, "
                    + "w.name AS ward_name, COALESCE(wl.balance, 0) AS balance, COALESCE(wl.locked_balance, 0) AS locked "
                    + "FROM users u LEFT JOIN provinces p ON p.id = u.province_id LEFT JOIN wards w ON w.id = u.ward_id "
                    + "LEFT JOIN wallets wl ON wl.user_id = u.id WHERE u.id = ?", userId);
            String who = "ví của user #" + userId + ": " + row;
            assertEquals(db.get("full_name"), row.get("fullName").asText(), who);
            assertEquals(db.get("email"), row.get("email").asText(), who);
            assertEquals(db.get("phone"), row.get("phone").asText(), who);
            assertEquals(db.get("role"), row.get("role").asText(), who);
            assertEquals(db.get("active"), row.get("active").asBoolean(), who);
            assertEquals(db.get("province_name"), row.get("provinceName").isNull() ? null : row.get("provinceName").asText(), who);
            assertEquals(db.get("ward_name"), row.get("wardName").isNull() ? null : row.get("wardName").asText(), who);
            assertEquals(0, ((BigDecimal) db.get("balance")).compareTo(row.get("balance").decimalValue()), who);
            assertEquals(0, ((BigDecimal) db.get("locked")).compareTo(row.get("lockedBalance").decimalValue()), who);
            assertEquals(0, ((BigDecimal) db.get("balance")).add((BigDecimal) db.get("locked"))
                    .compareTo(row.get("totalBalance").decimalValue()), who);
        }

        // Cụ thể từng người
        JsonNode first = content.get(0);
        assertEquals("Quảng Trị", first.get("provinceName").asText());
        assertEquals(quangTriWard.getName(), first.get("wardName").asText());
        assertEquals(100_000 - fee, first.get("balance").asLong());
        assertEquals(fee, first.get("lockedBalance").asLong());
        assertEquals(100_000, first.get("totalBalance").asLong());
        assertTrue(first.get("updatedAt").asText().matches("\\d{2}/\\d{2}/\\d{4} \\d{2}:\\d{2}"), first.get("updatedAt").asText());
        JsonNode second = content.get(1);
        assertEquals("Cà Mau", second.get("provinceName").asText());
        assertTrue(second.get("wardName").isNull(), "chỉ có tỉnh, chưa có phường / xã");
        assertEquals(0, second.get("balance").asLong());
        assertEquals("", second.get("updatedAt").asText(), "chưa có ví nên chưa có thời điểm cập nhật");
        JsonNode third = content.get(2);
        assertTrue(third.get("provinceName").isNull() && third.get("wardName").isNull(), "tài khoản cũ chưa có khu vực");
        assertEquals(0, third.get("lockedBalance").asLong());
        assertFalse(content.get(0).has("universityShortName"), "không còn tên viết tắt của trường");

        // Chi tiết 1 ví cũng mang tên tỉnh + phường / xã
        mvc.perform(as(admin, get("/api/admin/wallets/{id}", funded.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.provinceName").value("Quảng Trị"))
                .andExpect(jsonPath("$.data.wardName").value(quangTriWard.getName()))
                .andExpect(jsonPath("$.data.balance").value(100_000 - fee))
                .andExpect(jsonPath("$.data.lockedBalance").value(fee))
                .andExpect(jsonPath("$.data.feeHeld").value(fee))
                .andExpect(jsonPath("$.data.lockedConsistent").value(true));
        mvc.perform(as(admin, get("/api/admin/wallets/{id}", legacy.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.provinceName").value(nullValue()))
                .andExpect(jsonPath("$.data.wardName").value(nullValue()));
        assertLedgerConsistent(funded);
    }

    @Test
    void walletSearchStillFindsByNameEmailPhoneAndId() throws Exception {
        String tag = token();
        User user = account("walletfind-" + tag, province("Gia Lai"), ward(province("Gia Lai"), 0));
        credit(admin, user, 10_000);
        for (String keyword : List.of("walletfind-" + tag, user.getFullName().toLowerCase(), user.getPhone(), "#" + user.getId(),
                String.valueOf(user.getId()))) {
            MvcResult res = mvc.perform(as(admin, get("/api/admin/wallets").param("keyword", keyword).param("size", "50")))
                    .andExpect(status().isOk()).andReturn();
            Set<Long> found = StreamSupport.stream(data(res).get("content").spliterator(), false)
                    .map(r -> r.get("userId").asLong()).collect(Collectors.toSet());
            assertTrue(found.contains(user.getId()), "tìm \"" + keyword + "\" phải thấy ví: " + found);
        }
    }

    // ---------------------------------------------------------------- hỗ trợ

    private Map<String, Long> statsByProvince(User viewer) throws Exception {
        MvcResult res = mvc.perform(as(viewer, get("/api/admin/stats"))).andExpect(status().isOk()).andReturn();
        return fieldsToMap(data(res).get("productsByProvince"));
    }

    private static Map<String, Long> fieldsToMap(JsonNode object) {
        Map<String, Long> map = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> it = object.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            map.put(e.getKey(), e.getValue().asLong());
        }
        return map;
    }

    private Map<String, Long> productsPerProvinceInDb() {
        Map<String, Long> map = new LinkedHashMap<>();
        jdbc.queryForList("SELECT pv.name AS name, COUNT(*) AS n FROM products p JOIN provinces pv ON pv.id = p.province_id "
                + "GROUP BY pv.name").forEach(r -> map.put((String) r.get("name"), ((Number) r.get("n")).longValue()));
        return map;
    }

    private void setStatus(Product product, String status) {
        jdbc.update("UPDATE products SET status = ? WHERE id = ?", status, product.getId());
    }

    /** Tin đang mở bán có tiêu đề chứa mã tag (để tìm lại đúng tin của test trong DB dùng chung). */
    private Product listing(String tag, String label, Province province, Ward ward) {
        return newListing(seller, "Tin kiểm tra " + label + " " + tag, province, ward);
    }

    /** Tài khoản có email theo tiền tố cho trước để tìm lại bằng từ khóa. */
    private User account(String emailPrefix, Province province, Ward ward) {
        return userRepository.save(User.builder()
                .email(emailPrefix + "@test.local")
                .password("$2a$10$abcdefghijklmnopqrstuuJ0Wq2CVcA0tP6R8cM2D1u8m0VxzS4ZK")
                .fullName("Khách " + UUID.randomUUID().toString().substring(0, 6))
                .phone("09" + String.format("%08d", Math.abs(emailPrefix.hashCode()) % 100_000_000))
                .role(Role.STUDENT)
                .province(province)
                .ward(ward)
                .build());
    }

    private Set<Long> ids(Product... products) {
        Set<Long> ids = new HashSet<>();
        for (Product p : products) {
            ids.add(p.getId());
        }
        return ids;
    }

    private Set<Long> idsOf(JsonNode content) {
        return StreamSupport.stream(content.spliterator(), false).map(p -> p.get("id").asLong()).collect(Collectors.toSet());
    }

    private Set<Long> contentIds(MvcResult result) throws Exception {
        return idsOf(data(result).get("content"));
    }
}
