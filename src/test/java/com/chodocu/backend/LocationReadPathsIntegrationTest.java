package com.chodocu.backend;

import com.chodocu.backend.dto.order.OrderResponse;
import com.chodocu.backend.entity.Product;
import com.chodocu.backend.entity.Province;
import com.chodocu.backend.entity.User;
import com.chodocu.backend.entity.Ward;
import com.chodocu.backend.enums.Role;
import com.chodocu.backend.support.ApiTestBase;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Mọi đường đọc người dùng / tin đăng / đơn / chat phải nạp được tỉnh + phường / xã (spring.jpa.open-in-view=false:
 * thiếu EntityGraph / JOIN FETCH hay đọc ngoài transaction sẽ lỗi LazyInitializationException khi đổi sang JSON),
 * và mỗi đối tượng phải mang khu vực CỦA CHÍNH NÓ: tin, người bán và người mua ở 3 tỉnh khác nhau để phát hiện nhầm chỗ.
 */
class LocationReadPathsIntegrationTest extends ApiTestBase {

    @Test
    void everyReadPathReturnsTheLocationOfTheRightEntity() throws Exception {
        User admin = newUser(Role.ADMIN);
        Province sellerProvince = province("Cao Bằng");
        Ward sellerWard = ward(sellerProvince, 1);
        Province productProvince = province("Lai Châu");
        Ward productWard = ward(productProvince, 2);
        Province buyerProvince = province("Cà Mau");
        Ward buyerWard = ward(buyerProvince, 3);
        User seller = newUser(Role.STUDENT, sellerProvince, sellerWard);
        User buyer = newUser(Role.STUDENT, buyerProvince, buyerWard);
        credit(admin, seller, 100_000);
        String tag = token();
        Product product = newListing(seller, "Máy giặt cũ " + tag, productProvince, productWard);

        // Người mua yêu thích tin, nhắn hỏi, rồi đặt mua
        mvc.perform(as(buyer, post("/api/wishlist/{id}", product.getId()))).andExpect(status().isOk());
        mvc.perform(as(buyer, post("/api/chat/send").content(body().put("receiverId", seller.getId())
                .put("productId", product.getId()).put("content", "Máy còn bảo hành không bạn?").toString())))
                .andExpect(status().isOk());
        OrderResponse order = placeOrder(buyer, product, "CASH");

        // ---- Người mua
        JsonNode detail = read(buyer, "/api/products/" + product.getId());
        assertLocation(detail, productProvince, productWard, "chi tiết tin");
        assertLocation(detail.get("seller"), sellerProvince, sellerWard, "người bán trong chi tiết tin");
        assertTrue(detail.get("seller").get("email").isNull(), "người bán chỉ lộ thông tin công khai");

        JsonNode found = readPage(buyer, "/api/products?keyword=" + tag.toLowerCase()).get(0);
        assertLocation(found, productProvince, productWard, "tin trong danh sách");
        assertLocation(found.get("seller"), sellerProvince, sellerWard, "người bán trong danh sách");

        JsonNode wished = read(buyer, "/api/wishlist").get(0);
        assertLocation(wished, productProvince, productWard, "tin yêu thích");
        assertLocation(wished.get("seller"), sellerProvince, sellerWard, "người bán của tin yêu thích");

        assertOrderLocations(read(buyer, "/api/orders/my-purchases").get(0), productProvince, productWard,
                sellerProvince, sellerWard, buyerProvince, buyerWard, "đơn đã mua");
        assertOrderLocations(read(buyer, "/api/orders/" + order.getId()), productProvince, productWard,
                sellerProvince, sellerWard, buyerProvince, buyerWard, "chi tiết đơn của người mua");

        JsonNode inbox = read(buyer, "/api/chat/conversations");
        assertEquals(1, inbox.size());
        assertLocation(inbox.get(0).get("partner"), sellerProvince, sellerWard, "đối tác trong hộp thư của người mua");
        JsonNode history = read(buyer, "/api/chat/messages/" + seller.getId());
        assertTrue(history.size() >= 2, "tin hỏi + thẻ hẹn gặp tự động: " + history);
        for (JsonNode message : history) {
            boolean fromBuyer = message.get("sender").get("id").asLong() == buyer.getId();
            assertLocation(message.get("sender"), fromBuyer ? buyerProvince : sellerProvince,
                    fromBuyer ? buyerWard : sellerWard, "người gửi tin nhắn");
            assertLocation(message.get("receiver"), fromBuyer ? sellerProvince : buyerProvince,
                    fromBuyer ? sellerWard : buyerWard, "người nhận tin nhắn");
        }
        mvc.perform(as(buyer, get("/api/notifications"))).andExpect(status().isOk());

        // ---- Người bán
        assertOrderLocations(read(seller, "/api/orders/my-sales").get(0), productProvince, productWard,
                sellerProvince, sellerWard, buyerProvince, buyerWard, "đơn đã bán");
        JsonNode mine = read(seller, "/api/products/my-posts");
        boolean listed = false;
        for (JsonNode p : mine) {
            if (p.get("id").asLong() == product.getId()) {
                assertLocation(p, productProvince, productWard, "tin của tôi");
                listed = true;
            }
        }
        assertTrue(listed, "tin nằm trong my-posts");
        JsonNode sellerInbox = read(seller, "/api/chat/conversations");
        assertLocation(sellerInbox.get(0).get("partner"), buyerProvince, buyerWard, "đối tác trong hộp thư của người bán");

        // Chấp nhận rồi hoàn tất: phản hồi của từng bước mang đủ khu vực
        JsonNode accepted = send(seller, put("/api/orders/{id}/accept", order.getId()));
        assertOrderLocations(accepted, productProvince, productWard, sellerProvince, sellerWard, buyerProvince, buyerWard,
                "đơn sau khi chấp nhận");
        JsonNode completed = send(buyer, put("/api/orders/{id}/complete", order.getId()));
        assertOrderLocations(completed, productProvince, productWard, sellerProvince, sellerWard, buyerProvince, buyerWard,
                "đơn sau khi hoàn tất");
        mvc.perform(as(seller, get("/api/notifications"))).andExpect(status().isOk());

        // ---- Admin
        JsonNode adminOrder = readPage(admin, "/api/admin/orders?keyword=" + order.getOrderCode()).get(0);
        assertOrderLocations(adminOrder, productProvince, productWard, sellerProvince, sellerWard, buyerProvince, buyerWard,
                "đơn trong trang admin");
        assertEquals(seller.getEmail(), adminOrder.get("seller").get("email").asText(), "admin thấy đủ thông tin");
        JsonNode adminProduct = read(admin, "/api/admin/products/" + product.getId());
        assertLocation(adminProduct, productProvince, productWard, "tin trong trang admin");
        assertLocation(adminProduct.get("seller"), sellerProvince, sellerWard, "người bán trong trang admin");
        JsonNode adminUser = readPage(admin, "/api/admin/users?keyword=" + buyer.getEmail()).get(0);
        assertLocation(adminUser, buyerProvince, buyerWard, "người dùng trong trang admin");
        JsonNode adminList = readPage(admin, "/api/admin/products?keyword=" + tag.toLowerCase()).get(0);
        assertLocation(adminList, productProvince, productWard, "tin trong danh sách admin");
        assertLocation(adminList.get("seller"), sellerProvince, sellerWard, "người bán trong danh sách admin");
    }

    @Test
    void moderationActionsReturnTheListingWithItsLocation() throws Exception {
        User admin = newUser(Role.ADMIN);
        User seller = newUser(Role.STUDENT, province("Cao Bằng"), ward(province("Cao Bằng"), 0));
        Province province = province("Lạng Sơn");
        Ward ward = ward(province, 4);
        Product product = newListing(seller, "Bàn là hơi nước " + token(), province, ward);
        jdbc.update("UPDATE products SET status = 'PENDING' WHERE id = ?", product.getId());
        adminStatsCache.invalidate();

        assertLocation(send(admin, put("/api/admin/products/{id}/approve", product.getId())), province, ward, "sau khi duyệt");
        assertLocation(send(admin, put("/api/admin/products/{id}/hide", product.getId()).param("hidden", "true")),
                province, ward, "sau khi ẩn");
        assertLocation(send(admin, put("/api/admin/products/{id}/hide", product.getId()).param("hidden", "false")),
                province, ward, "sau khi hiện lại");
        assertLocation(send(admin, put("/api/admin/products/{id}/reject", product.getId())
                .content("{\"reason\":\"Ảnh mờ, vui lòng chụp lại\"}")), province, ward, "sau khi từ chối");

        // Người bán sửa tin bị từ chối (gửi lại): khu vực mới được lưu và trả về
        Province other = province("Bắc Ninh");
        Ward otherWard = ward(other, 0);
        credit(admin, seller, 60_000);
        JsonNode resubmitted = send(seller, put("/api/products/{id}", product.getId()).content(body()
                .put("title", "Bàn là hơi nước (gửi lại)")
                .put("price", 90_000)
                .put("condition", "GOOD_85")
                .put("categoryId", category().getId())
                .put("provinceId", other.getId())
                .put("wardId", otherWard.getId())
                .set("imageUrls", JSON.createArrayNode().add("https://example.com/again.jpg")).toString()));
        assertLocation(resubmitted, other, otherWard, "sau khi gửi lại");
        assertEquals("PENDING", resubmitted.get("status").asText());
    }

    // ---------------------------------------------------------------- hỗ trợ

    /** GET và trả "data". */
    private JsonNode read(User user, String url) throws Exception {
        MvcResult res = mvc.perform(as(user, get(url))).andExpect(status().isOk()).andReturn();
        JsonNode data = data(res);
        assertNotNull(data, text(res));
        return data;
    }

    /** GET trang dữ liệu và trả "data.content". */
    private JsonNode readPage(User user, String url) throws Exception {
        JsonNode content = read(user, url).get("content");
        assertTrue(content.size() >= 1, "không có dữ liệu: " + url);
        return content;
    }

    /** Gửi PUT / POST và trả "data". */
    private JsonNode send(User user, MockHttpServletRequestBuilder request) throws Exception {
        MvcResult res = mvc.perform(as(user, request)).andExpect(status().isOk()).andReturn();
        return data(res);
    }

    private static void assertLocation(JsonNode node, Province province, Ward ward, String what) {
        assertEquals(province.getId(), node.get("provinceId").asLong(), what + ": provinceId");
        assertEquals(province.getName(), node.get("provinceName").asText(), what + ": provinceName");
        assertEquals(ward.getId(), node.get("wardId").asLong(), what + ": wardId");
        assertEquals(ward.getName(), node.get("wardName").asText(), what + ": wardName");
    }

    private static void assertOrderLocations(JsonNode order, Province productProvince, Ward productWard,
                                             Province sellerProvince, Ward sellerWard,
                                             Province buyerProvince, Ward buyerWard, String what) {
        assertLocation(order.get("product"), productProvince, productWard, what + " / tin");
        assertLocation(order.get("seller"), sellerProvince, sellerWard, what + " / người bán");
        assertLocation(order.get("buyer"), buyerProvince, buyerWard, what + " / người mua");
        assertLocation(order.get("product").get("seller"), sellerProvince, sellerWard, what + " / người bán của tin");
        assertEquals(MEETUP_PLACE, order.get("meetupLocation").asText(), what + " / điểm hẹn");
    }
}
