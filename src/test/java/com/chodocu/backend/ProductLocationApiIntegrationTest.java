package com.chodocu.backend;

import com.chodocu.backend.entity.Product;
import com.chodocu.backend.entity.Province;
import com.chodocu.backend.entity.User;
import com.chodocu.backend.entity.Ward;
import com.chodocu.backend.enums.ProductCondition;
import com.chodocu.backend.enums.Role;
import com.chodocu.backend.support.ApiTestBase;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MvcResult;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Tin đăng có khu vực Tỉnh / Thành phố -> Phường / Xã: đăng và sửa bắt buộc đủ một cặp hợp lệ, địa điểm giao dịch cụ thể
 * (pickupSpot) là văn bản tự do KHÔNG bắt buộc, phản hồi mang đủ trường khu vực, lọc danh sách theo tỉnh / phường xã,
 * tin cũ chưa có khu vực vẫn đọc được.
 */
class ProductLocationApiIntegrationTest extends ApiTestBase {

    private static final String PROVINCE_REQUIRED = "Vui lòng chọn Tỉnh / Thành phố";
    private static final String WARD_REQUIRED = "Vui lòng chọn Phường / Xã";
    private static final String WRONG_PAIR = "Phường / Xã không thuộc Tỉnh / Thành phố đã chọn";

    User admin;
    User seller;
    Province caoBang;
    Ward caoBangWard;

    @BeforeEach
    void setUp() {
        admin = newUser(Role.ADMIN);
        seller = newUser(Role.STUDENT);
        credit(admin, seller, 100_000); // đủ số dư tối thiểu để đăng tin bán
        caoBang = province("Cao Bằng");
        caoBangWard = ward(caoBang, 2);
    }

    // =====================================================================
    // Đăng tin
    // =====================================================================

    @Test
    void createProductStoresTheLocationAndReturnsIt() throws Exception {
        String title = "Tủ lạnh Toshiba cũ " + token();
        MvcResult res = mvc.perform(as(seller, post("/api/products")
                        .content(productBody(title, caoBang.getId(), caoBangWard.getId()).toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.title").value(title))
                .andExpect(jsonPath("$.data.status").value("PENDING"))
                .andExpect(jsonPath("$.data.provinceId").value(caoBang.getId()))
                .andExpect(jsonPath("$.data.provinceName").value("Cao Bằng"))
                .andExpect(jsonPath("$.data.wardId").value(caoBangWard.getId()))
                .andExpect(jsonPath("$.data.wardName").value(caoBangWard.getName()))
                .andExpect(jsonPath("$.data.pickupSpot").value("Cổng chợ trung tâm"))
                .andReturn();
        JsonNode created = data(res);
        long productId = created.get("id").asLong();
        for (String gone : List.of("universityId", "universityName", "universityShortName")) {
            assertFalse(created.has(gone), gone + " không còn trong tin: " + created);
        }

        Map<String, Object> row = jdbc.queryForMap("SELECT province_id, ward_id, pickup_spot FROM products WHERE id = ?", productId);
        assertEquals(caoBang.getId(), ((Number) row.get("province_id")).longValue());
        assertEquals(caoBangWard.getId(), ((Number) row.get("ward_id")).longValue());
        assertEquals("Cổng chợ trung tâm", row.get("pickup_spot"));

        // Chủ tin xem lại chi tiết và trong "tin của tôi" đều thấy khu vực
        mvc.perform(as(seller, get("/api/products/{id}", productId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.provinceName").value("Cao Bằng"))
                .andExpect(jsonPath("$.data.wardName").value(caoBangWard.getName()))
                .andExpect(jsonPath("$.data.seller.provinceName").value("Hà Nội"));
        MvcResult mine = mvc.perform(as(seller, get("/api/products/my-posts"))).andExpect(status().isOk()).andReturn();
        JsonNode posted = null;
        for (JsonNode p : data(mine)) {
            if (p.get("id").asLong() == productId) {
                posted = p;
            }
        }
        assertTrue(posted != null, "tin vừa đăng nằm trong my-posts");
        assertEquals("Cao Bằng", posted.get("provinceName").asText());
        assertEquals(caoBangWard.getName(), posted.get("wardName").asText());
    }

    @Test
    void createProductRequiresBothProvinceAndWard() throws Exception {
        mvc.perform(as(seller, post("/api/products").content(productBody("Quạt đứng " + token(), null, caoBangWard.getId()).toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, PROVINCE_REQUIRED));
        mvc.perform(as(seller, post("/api/products").content(productBody("Quạt đứng " + token(), caoBang.getId(), null).toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, WARD_REQUIRED));
        mvc.perform(as(seller, post("/api/products").content(productBody("Quạt đứng " + token(), null, null).toString())))
                .andExpect(failureContaining(HttpStatus.BAD_REQUEST, PROVINCE_REQUIRED, WARD_REQUIRED));
        // App cũ chỉ gửi universityId: thiếu khu vực nên bị từ chối
        ObjectNode legacy = productBody("Quạt đứng " + token(), null, null);
        legacy.put("universityId", 1);
        mvc.perform(as(seller, post("/api/products").content(legacy.toString())))
                .andExpect(failureContaining(HttpStatus.BAD_REQUEST, PROVINCE_REQUIRED, WARD_REQUIRED));

        assertEquals(0L, productCountOf(seller), "tin lỗi không được lưu");
    }

    @Test
    void createProductRejectsAMismatchedOrUnknownLocation() throws Exception {
        Province hcm = province("TP. Hồ Chí Minh");
        mvc.perform(as(seller, post("/api/products").content(productBody("Bàn học " + token(), hcm.getId(), caoBangWard.getId()).toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, WRONG_PAIR));
        mvc.perform(as(seller, post("/api/products").content(productBody("Bàn học " + token(), 999_999L, caoBangWard.getId()).toString())))
                .andExpect(failure(HttpStatus.NOT_FOUND, "Tỉnh / Thành phố không tồn tại"));
        mvc.perform(as(seller, post("/api/products").content(productBody("Bàn học " + token(), caoBang.getId(), 999_999_999L).toString())))
                .andExpect(failure(HttpStatus.NOT_FOUND, "Phường / Xã không tồn tại"));
        assertEquals(0L, productCountOf(seller), "tin lỗi không được lưu");
    }

    @Test
    void pickupSpotIsOptionalFreeTextThatIsTrimmed() throws Exception {
        // Không gửi, null, rỗng, toàn khoảng trắng -> lưu NULL
        for (String label : List.of("absent", "null", "empty", "blanks")) {
            ObjectNode body = productBody("Ghế xoay " + token(), caoBang.getId(), caoBangWard.getId());
            body.remove("pickupSpot");
            switch (label) {
                case "null" -> body.putNull("pickupSpot");
                case "empty" -> body.put("pickupSpot", "");
                case "blanks" -> body.put("pickupSpot", "   \t ");
                default -> { }
            }
            long id = data(mvc.perform(as(seller, post("/api/products").content(body.toString())))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.pickupSpot").value(nullValue()))
                    .andReturn()).get("id").asLong();
            assertNull(jdbc.queryForObject("SELECT pickup_spot FROM products WHERE id = ?", String.class, id), label);
        }

        // Văn bản tự do bất kỳ (không còn danh sách điểm hẹn an toàn của trường): bỏ khoảng trắng hai đầu
        ObjectNode padded = productBody("Ghế xoay " + token(), caoBang.getId(), caoBangWard.getId());
        padded.put("pickupSpot", "   Trước cửa quán phở Thìn, số 13 Lò Đúc   ");
        long id = data(mvc.perform(as(seller, post("/api/products").content(padded.toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pickupSpot").value("Trước cửa quán phở Thìn, số 13 Lò Đúc"))
                .andReturn()).get("id").asLong();
        assertEquals("Trước cửa quán phở Thìn, số 13 Lò Đúc",
                jdbc.queryForObject("SELECT pickup_spot FROM products WHERE id = ?", String.class, id));

        // Tối đa 255 ký tự
        ObjectNode longest = productBody("Ghế xoay " + token(), caoBang.getId(), caoBangWard.getId());
        longest.put("pickupSpot", "đ".repeat(255));
        mvc.perform(as(seller, post("/api/products").content(longest.toString()))).andExpect(status().isOk());
        ObjectNode tooLong = productBody("Ghế xoay " + token(), caoBang.getId(), caoBangWard.getId());
        tooLong.put("pickupSpot", "đ".repeat(256));
        mvc.perform(as(seller, post("/api/products").content(tooLong.toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, "Địa điểm giao dịch tối đa 255 ký tự"));
    }

    // =====================================================================
    // Sửa tin
    // =====================================================================

    @Test
    void updateProductRequiresAValidPairAndCanMoveTheListing() throws Exception {
        long id = createViaApi("Máy xay sinh tố " + token(), caoBang, caoBangWard);
        Province laiChau = province("Lai Châu");
        Ward laiChauWard = ward(laiChau, 1);

        // Chuyển sang khu vực khác + xóa địa điểm giao dịch cụ thể
        ObjectNode move = productBody("Máy xay sinh tố đã sửa " + token(), laiChau.getId(), laiChauWard.getId());
        move.putNull("pickupSpot");
        mvc.perform(as(seller, put("/api/products/{id}", id).content(move.toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.provinceId").value(laiChau.getId()))
                .andExpect(jsonPath("$.data.provinceName").value("Lai Châu"))
                .andExpect(jsonPath("$.data.wardId").value(laiChauWard.getId()))
                .andExpect(jsonPath("$.data.wardName").value(laiChauWard.getName()))
                .andExpect(jsonPath("$.data.pickupSpot").value(nullValue()));
        assertStoredLocation(id, laiChau, laiChauWard);
        assertNull(jdbc.queryForObject("SELECT pickup_spot FROM products WHERE id = ?", String.class, id));

        // Thiếu / sai cặp: bị từ chối và khu vực đã lưu không đổi
        mvc.perform(as(seller, put("/api/products/{id}", id).content(productBody("Sửa lỗi " + token(), null, laiChauWard.getId()).toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, PROVINCE_REQUIRED));
        mvc.perform(as(seller, put("/api/products/{id}", id).content(productBody("Sửa lỗi " + token(), laiChau.getId(), null).toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, WARD_REQUIRED));
        mvc.perform(as(seller, put("/api/products/{id}", id).content(productBody("Sửa lỗi " + token(), caoBang.getId(), laiChauWard.getId()).toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, WRONG_PAIR));
        mvc.perform(as(seller, put("/api/products/{id}", id).content(productBody("Sửa lỗi " + token(), laiChau.getId(), 999_999_999L).toString())))
                .andExpect(failure(HttpStatus.NOT_FOUND, "Phường / Xã không tồn tại"));
        assertStoredLocation(id, laiChau, laiChauWard);
    }

    @Test
    void anotherUserCannotMoveSomeoneElsesListing() throws Exception {
        long id = createViaApi("Đèn bàn " + token(), caoBang, caoBangWard);
        User stranger = newUser(Role.STUDENT);
        Province laiChau = province("Lai Châu");
        mvc.perform(as(stranger, put("/api/products/{id}", id)
                        .content(productBody("Đèn bàn của tôi", laiChau.getId(), ward(laiChau).getId()).toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, "Bạn chỉ có thể chỉnh sửa tin đăng của chính mình"));
        assertStoredLocation(id, caoBang, caoBangWard);
    }

    // =====================================================================
    // Lọc danh sách theo khu vực
    // =====================================================================

    @Test
    void searchFiltersByProvinceAndByWard() throws Exception {
        Province laiChau = province("Lai Châu");
        Ward laiChauA = ward(laiChau, 0);
        Ward laiChauB = ward(laiChau, 1);
        Province caMau = province("Cà Mau");
        Ward caMauWard = ward(caMau, 0);
        String tag = token();

        Product inLaiChauA = listing(tag, "lc-a", laiChau, laiChauA);
        Product inLaiChauB = listing(tag, "lc-b", laiChau, laiChauB);
        Product inCaMau = listing(tag, "cm", caMau, caMauWard);
        Product legacy = listing(tag, "legacy", null, null);

        // Không lọc: cả 4 tin (kể cả tin cũ chưa có khu vực)
        assertEquals(ids(inLaiChauA, inLaiChauB, inCaMau, legacy), searchIds(tag, null, null));
        // Lọc theo tỉnh
        assertEquals(ids(inLaiChauA, inLaiChauB), searchIds(tag, laiChau.getId(), null));
        assertEquals(ids(inCaMau), searchIds(tag, caMau.getId(), null));
        // Lọc theo phường / xã
        assertEquals(ids(inLaiChauA), searchIds(tag, null, laiChauA.getId()));
        assertEquals(ids(inLaiChauB), searchIds(tag, null, laiChauB.getId()));
        assertEquals(ids(inCaMau), searchIds(tag, null, caMauWard.getId()));
        // Cả hai: phải khớp cả hai; phường / xã không thuộc tỉnh thì không có kết quả (không lỗi)
        assertEquals(ids(inLaiChauB), searchIds(tag, laiChau.getId(), laiChauB.getId()));
        assertEquals(Set.of(), searchIds(tag, caMau.getId(), laiChauB.getId()));
        // Tỉnh không có tin nào
        assertEquals(Set.of(), searchIds(tag, 999_999L, null));
        assertEquals(Set.of(), searchIds(tag, null, 999_999_999L));

        // Khách (không đăng nhập) lọc được; phản hồi mang đúng tên khu vực của từng tin
        MvcResult res = mvc.perform(asGuest(get("/api/products").param("keyword", tag).param("provinceId", String.valueOf(laiChau.getId()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.totalElements").value(2))
                .andReturn();
        for (JsonNode p : data(res).get("content")) {
            assertEquals(laiChau.getId(), p.get("provinceId").asLong());
            assertEquals("Lai Châu", p.get("provinceName").asText());
            assertTrue(Set.of(laiChauA.getName(), laiChauB.getName()).contains(p.get("wardName").asText()), p.toString());
        }
    }

    @Test
    void provinceFilterWithoutKeywordCountsExactlyTheMatchingListings() throws Exception {
        Province laiChau = province("Lai Châu");
        String tag = token();
        listing(tag, "x1", laiChau, ward(laiChau, 3));
        listing(tag, "x2", laiChau, ward(laiChau, 4));
        listing(tag, "elsewhere", province("Cà Mau"), ward(province("Cà Mau"), 0));

        long expected = jdbc.queryForObject("SELECT COUNT(*) FROM products WHERE status = 'APPROVED' AND province_id = ?",
                Long.class, laiChau.getId());
        assertTrue(expected >= 2);
        MvcResult res = mvc.perform(asGuest(get("/api/products").param("provinceId", String.valueOf(laiChau.getId()))
                        .param("size", "50")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(expected))
                .andReturn();
        for (JsonNode p : data(res).get("content")) {
            assertEquals(laiChau.getId(), p.get("provinceId").asLong(), "tin lọt lưới: " + p);
            assertEquals("APPROVED", p.get("status").asText());
        }
    }

    @Test
    void oldClientsStillSendingUniversityIdAreNotBrokenButNoLongerFiltered() throws Exception {
        Province laiChau = province("Lai Châu");
        String tag = token();
        Product a = listing(tag, "a", laiChau, ward(laiChau, 0));
        Product b = listing(tag, "b", province("Cà Mau"), ward(province("Cà Mau"), 0));
        MvcResult res = mvc.perform(asGuest(get("/api/products").param("keyword", tag).param("universityId", "1")))
                .andExpect(status().isOk())
                .andReturn();
        Set<Long> found = new HashSet<>();
        data(res).get("content").forEach(p -> found.add(p.get("id").asLong()));
        assertEquals(ids(a, b), found, "tham số cũ bị bỏ qua, không lỗi");
    }

    // =====================================================================
    // Tin cũ chưa có khu vực
    // =====================================================================

    @Test
    void legacyListingWithoutLocationIsStillReadable() throws Exception {
        Product legacy = newProduct(seller, 90_000, null, null);

        mvc.perform(asGuest(get("/api/products/{id}", legacy.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(legacy.getId()))
                .andExpect(jsonPath("$.data.provinceId").value(nullValue()))
                .andExpect(jsonPath("$.data.provinceName").value(nullValue()))
                .andExpect(jsonPath("$.data.wardId").value(nullValue()))
                .andExpect(jsonPath("$.data.wardName").value(nullValue()))
                .andExpect(jsonPath("$.data.seller.provinceName").value("Hà Nội"));
        mvc.perform(as(seller, get("/api/products/my-posts"))).andExpect(status().isOk());
        mvc.perform(as(admin, get("/api/admin/products/{id}", legacy.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.provinceName").value(nullValue()))
                .andExpect(jsonPath("$.data.wardName").value(nullValue()));

        // Người mua đặt mua, yêu thích và xem đơn của tin cũ đều không lỗi
        User buyer = newUser(Role.STUDENT, null, null);
        mvc.perform(as(buyer, post("/api/wishlist/{id}", legacy.getId()))).andExpect(status().isOk());
        MvcResult wishlist = mvc.perform(as(buyer, get("/api/wishlist"))).andExpect(status().isOk()).andReturn();
        assertEquals(1, data(wishlist).size());
        assertTrue(data(wishlist).get(0).get("provinceName").isNull());
        long orderId = placeOrder(buyer, legacy, "CASH").getId();
        mvc.perform(as(buyer, get("/api/orders/{id}", orderId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.product.provinceName").value(nullValue()))
                .andExpect(jsonPath("$.data.buyer.provinceName").value(nullValue()))
                .andExpect(jsonPath("$.data.seller.provinceName").value("Hà Nội"));

        // Cập nhật tin cũ (đăng lại) bắt buộc phải chọn khu vực
        mvc.perform(as(seller, put("/api/products/{id}", legacy.getId()).content(productBody("Tin cũ " + token(), null, null).toString())))
                .andExpect(failureContaining(HttpStatus.BAD_REQUEST, PROVINCE_REQUIRED, WARD_REQUIRED));
        mvc.perform(as(seller, put("/api/products/{id}", legacy.getId())
                        .content(productBody("Tin cũ đã có khu vực " + token(), caoBang.getId(), caoBangWard.getId()).toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.provinceName").value("Cao Bằng"));
        assertStoredLocation(legacy.getId(), caoBang, caoBangWard);
    }

    // ---------------------------------------------------------------- hỗ trợ

    private ObjectNode productBody(String title, Long provinceId, Long wardId) {
        ObjectNode n = body();
        n.put("title", title);
        n.put("description", "Còn dùng tốt, đầy đủ phụ kiện");
        n.put("price", 150_000);
        n.put("condition", ProductCondition.GOOD_85.name());
        n.put("categoryId", category().getId());
        n.put("pickupSpot", "Cổng chợ trung tâm");
        if (provinceId != null) {
            n.put("provinceId", provinceId);
        }
        if (wardId != null) {
            n.put("wardId", wardId);
        }
        n.putArray("imageUrls").add("https://example.com/p1.jpg");
        return n;
    }

    private long createViaApi(String title, Province province, Ward ward) throws Exception {
        return data(mvc.perform(as(seller, post("/api/products").content(productBody(title, province.getId(), ward.getId()).toString())))
                .andExpect(status().isOk()).andReturn()).get("id").asLong();
    }

    /** Tin đang mở bán có tiêu đề chứa mã tag (để tìm lại đúng tin của test trong DB dùng chung). */
    private Product listing(String tag, String label, Province province, Ward ward) {
        return newListing(seller, "Tin kiểm tra " + label + " " + tag, province, ward);
    }

    private Set<Long> ids(Product... products) {
        Set<Long> ids = new HashSet<>();
        for (Product p : products) {
            ids.add(p.getId());
        }
        return ids;
    }

    /** Mã các tin tìm được theo mã tag + bộ lọc khu vực (mọi trang). */
    private Set<Long> searchIds(String tag, Long provinceId, Long wardId) throws Exception {
        var request = asGuest(get("/api/products").param("keyword", tag).param("size", "50"));
        if (provinceId != null) {
            request.param("provinceId", String.valueOf(provinceId));
        }
        if (wardId != null) {
            request.param("wardId", String.valueOf(wardId));
        }
        MvcResult res = mvc.perform(request).andExpect(status().isOk()).andReturn();
        return java.util.stream.StreamSupport.stream(data(res).get("content").spliterator(), false)
                .map(p -> p.get("id").asLong())
                .collect(Collectors.toSet());
    }

    private void assertStoredLocation(long productId, Province province, Ward ward) {
        Map<String, Object> row = jdbc.queryForMap("SELECT province_id, ward_id FROM products WHERE id = ?", productId);
        assertEquals(province.getId(), ((Number) row.get("province_id")).longValue(), "province_id đã lưu");
        assertEquals(ward.getId(), ((Number) row.get("ward_id")).longValue(), "ward_id đã lưu");
    }

    private long productCountOf(User user) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM products WHERE seller_id = ?", Long.class, user.getId());
    }
}
