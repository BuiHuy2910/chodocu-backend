package com.chodocu.backend;

import com.chodocu.backend.dto.chat.ChatMessageRequest;
import com.chodocu.backend.dto.order.OrderCreateRequest;
import com.chodocu.backend.dto.order.OrderResponse;
import com.chodocu.backend.entity.Product;
import com.chodocu.backend.entity.User;
import com.chodocu.backend.enums.Role;
import com.chodocu.backend.exception.BadRequestException;
import com.chodocu.backend.service.ChatService;
import com.chodocu.backend.support.ApiTestBase;
import com.chodocu.backend.util.DisplayFormat;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Điểm hẹn gặp là văn bản TỰ DO do người dùng nhập (không còn danh sách điểm giao dịch an toàn của trường):
 * đặt mua và tin nhắn hẹn gặp trong chat đều bắt buộc có địa điểm không trống, tối đa 255 ký tự, tự bỏ khoảng trắng hai đầu;
 * luật giờ hẹn không đổi.
 */
class MeetupLocationApiIntegrationTest extends ApiTestBase {

    private static final String LOCATION_REQUIRED = "Vui lòng nhập địa điểm hẹn gặp.";
    private static final String LOCATION_TOO_LONG = "Địa điểm hẹn gặp tối đa 255 ký tự.";

    @Autowired ChatService chatService;

    User admin;
    User seller;
    User buyer;

    @BeforeEach
    void setUp() {
        admin = newUser(Role.ADMIN);
        seller = newUser(Role.STUDENT);
        buyer = newUser(Role.STUDENT);
        credit(admin, seller, 100_000); // đủ số dư để giữ phí sàn khi chấp nhận đơn
    }

    // =====================================================================
    // Đặt mua
    // =====================================================================

    @Test
    void anyNonBlankFreeTextLocationCreatesTheOrder() throws Exception {
        // Không có danh sách điểm "an toàn" để đối chiếu nữa: địa chỉ nhà, quán cà phê, số điện thoại, emoji... đều được
        List<String> places = List.of(
                "Quán cà phê Highlands, 12 Nguyễn Huệ",
                "Sảnh chung cư Park 7 - tòa P2",
                "Nhà người bán (sẽ nhắn địa chỉ chi tiết qua chat)",
                "🏠 Nhà văn hóa phường",
                "Trước cổng số 5, gọi 0912 345 678 khi đến",
                "123");
        for (String place : places) {
            Product product = newProduct(seller, 120_000);
            MvcResult res = mvc.perform(as(buyer, post("/api/orders").content(orderBody(product, place).toString())))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true))
                    .andExpect(jsonPath("$.data.meetupLocation").value(place))
                    .andReturn();
            long orderId = data(res).get("id").asLong();
            assertEquals(place, jdbc.queryForObject("SELECT meetup_location FROM order_requests WHERE id = ?", String.class, orderId));
            // Thẻ hẹn gặp tự gửi vào khung chat mang đúng địa điểm đó
            assertEquals(place, jdbc.queryForObject("SELECT meetup_location FROM chat_messages WHERE product_id = ? "
                    + "AND message_type = 'MEETUP'", String.class, product.getId()));
        }
    }

    @Test
    void locationIsTrimmedAndKeptWhenTheSellerAcceptsAndWhenReadingOrders() throws Exception {
        Product product = newProduct(seller, 120_000);
        MvcResult res = mvc.perform(as(buyer, post("/api/orders")
                        .content(orderBody(product, "   Công viên 23/9, cạnh tượng đài   ").toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.meetupLocation").value("Công viên 23/9, cạnh tượng đài"))
                .andReturn();
        long orderId = data(res).get("id").asLong();
        assertEquals("Công viên 23/9, cạnh tượng đài",
                jdbc.queryForObject("SELECT meetup_location FROM order_requests WHERE id = ?", String.class, orderId));

        mvc.perform(as(seller, put("/api/orders/{id}/accept", orderId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.data.meetupLocation").value("Công viên 23/9, cạnh tượng đài"));

        // Tin hệ thống báo người mua nêu đúng địa điểm đã nhập
        String system = jdbc.queryForObject("SELECT content FROM chat_messages WHERE product_id = ? AND message_type = 'SYSTEM' "
                + "ORDER BY id DESC LIMIT 1", String.class, product.getId());
        assertTrue(system.contains("Hẹn gặp tại Công viên 23/9, cạnh tượng đài lúc"), system);

        for (User viewer : List.of(buyer, seller)) {
            mvc.perform(as(viewer, get("/api/orders/{id}", orderId)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.meetupLocation").value("Công viên 23/9, cạnh tượng đài"));
        }
        mvc.perform(as(seller, get("/api/orders/my-sales")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].meetupLocation").value("Công viên 23/9, cạnh tượng đài"));
        mvc.perform(as(buyer, get("/api/orders/my-purchases")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].meetupLocation").value("Công viên 23/9, cạnh tượng đài"));
    }

    @Test
    void blankOrMissingLocationIsRejected() throws Exception {
        Product product = newProduct(seller, 120_000);
        for (String blank : new String[]{"", "   ", "\t \n"}) {
            mvc.perform(as(buyer, post("/api/orders").content(orderBody(product, blank).toString())))
                    .andExpect(failure(HttpStatus.BAD_REQUEST, LOCATION_REQUIRED));
        }
        ObjectNode missing = orderBody(product, "x");
        missing.remove("meetupLocation");
        mvc.perform(as(buyer, post("/api/orders").content(missing.toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, LOCATION_REQUIRED));
        ObjectNode explicitNull = orderBody(product, "x");
        explicitNull.putNull("meetupLocation");
        mvc.perform(as(buyer, post("/api/orders").content(explicitNull.toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, LOCATION_REQUIRED));
        assertEquals(0L, orderCount(product), "yêu cầu lỗi không tạo đơn");
    }

    @Test
    void locationLongerThan255CharactersIsRejected() throws Exception {
        Product tooLong = newProduct(seller, 120_000);
        mvc.perform(as(buyer, post("/api/orders").content(orderBody(tooLong, "đ".repeat(256)).toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, LOCATION_TOO_LONG));
        assertEquals(0L, orderCount(tooLong), "yêu cầu lỗi không tạo đơn");

        // Đúng 255 ký tự thì được
        Product longest = newProduct(seller, 120_000);
        String place = "ê".repeat(255);
        mvc.perform(as(buyer, post("/api/orders").content(orderBody(longest, place).toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.meetupLocation").value(place));
        assertEquals(place, jdbc.queryForObject("SELECT meetup_location FROM order_requests WHERE product_id = ?",
                String.class, longest.getId()));
    }

    @Test
    void theServiceAppliesTheSameRulesWithoutTheWebLayerValidation() {
        // Gọi thẳng service (không qua @Valid): luật nằm ở MeetupRules.requireLocation
        for (String blank : new String[]{null, "", "   "}) {
            Product product = newProduct(seller, 100_000);
            BadRequestException ex = assertThrows(BadRequestException.class,
                    () -> orderService.createOrderRequest(orderRequest(product, blank), buyer.getEmail()));
            assertEquals(LOCATION_REQUIRED, ex.getMessage());
            assertEquals(0L, orderCount(product));
        }
        Product product = newProduct(seller, 100_000);
        BadRequestException tooLong = assertThrows(BadRequestException.class,
                () -> orderService.createOrderRequest(orderRequest(product, "a".repeat(256)), buyer.getEmail()));
        assertEquals(LOCATION_TOO_LONG, tooLong.getMessage());
        assertEquals(0L, orderCount(product));

        // Khoảng trắng hai đầu không tính vào độ dài: 255 ký tự thật + khoảng trắng vẫn hợp lệ, lưu bản đã cắt
        OrderResponse ok = orderService.createOrderRequest(orderRequest(product, "  " + "a".repeat(255) + "  "), buyer.getEmail());
        assertEquals("a".repeat(255), ok.getMeetupLocation());
        assertEquals("a".repeat(255), jdbc.queryForObject("SELECT meetup_location FROM order_requests WHERE id = ?",
                String.class, ok.getId()));
    }

    @Test
    void meetupTimeRulesAreUnchanged() throws Exception {
        Product product = newProduct(seller, 120_000);
        ObjectNode noTime = orderBody(product, "Cổng chợ");
        noTime.put("meetupTime", "ngày mai 5 giờ chiều");
        mvc.perform(as(buyer, post("/api/orders").content(noTime.toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, "Vui lòng chọn ngày và giờ hẹn gặp."));
        ObjectNode past = orderBody(product, "Cổng chợ");
        past.put("meetupTime", DisplayFormat.nowInVietnam().minusDays(1).withSecond(0).withNano(0)
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")));
        mvc.perform(as(buyer, post("/api/orders").content(past.toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, "Giờ hẹn phải sau thời điểm hiện tại."));
        ObjectNode far = orderBody(product, "Cổng chợ");
        far.put("meetupTime", DisplayFormat.nowInVietnam().plusDays(45).withSecond(0).withNano(0)
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")));
        mvc.perform(as(buyer, post("/api/orders").content(far.toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, "Chỉ được hẹn trong vòng 30 ngày tới."));
        assertEquals(0L, orderCount(product));
    }

    // =====================================================================
    // Tin nhắn hẹn gặp trong chat
    // =====================================================================

    @Test
    void chatMeetupMessageAcceptsFreeTextFromEitherSide() throws Exception {
        Product product = newProduct(seller, 120_000);

        MvcResult res = mvc.perform(as(buyer, post("/api/chat/send")
                        .content(meetupMessage(seller, product, "  Ngã tư Hàng Xanh, cạnh trạm xăng  ", null).toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.messageType").value("MEETUP"))
                .andExpect(jsonPath("$.data.meetupLocation").value("Ngã tư Hàng Xanh, cạnh trạm xăng"))
                .andExpect(jsonPath("$.data.sender.id").value(buyer.getId()))
                .andReturn();
        String content = data(res).get("content").asText();
        assertTrue(content.startsWith("Mình đề xuất hẹn gặp tại Ngã tư Hàng Xanh, cạnh trạm xăng lúc "), content);
        long messageId = data(res).get("id").asLong();
        assertEquals("Ngã tư Hàng Xanh, cạnh trạm xăng", jdbc.queryForObject(
                "SELECT meetup_location FROM chat_messages WHERE id = ?", String.class, messageId));

        // Người bán đề xuất lại địa điểm khác, kèm lời nhắn riêng
        mvc.perform(as(seller, post("/api/chat/send")
                        .content(meetupMessage(buyer, product, "Nhà mình ở hẻm 45/3 Lê Văn Sỹ", "Bạn ghé nhà mình nhé").toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.meetupLocation").value("Nhà mình ở hẻm 45/3 Lê Văn Sỹ"))
                .andExpect(jsonPath("$.data.content").value("Bạn ghé nhà mình nhé"));

        // Cả hai thấy thẻ hẹn gặp trong lịch sử trò chuyện
        MvcResult history = mvc.perform(as(buyer, get("/api/chat/messages/{partnerId}", seller.getId())))
                .andExpect(status().isOk()).andReturn();
        List<String> places = new ArrayList<>();
        for (JsonNode m : data(history)) {
            if ("MEETUP".equals(m.get("messageType").asText())) {
                places.add(m.get("meetupLocation").asText());
            }
        }
        assertEquals(List.of("Ngã tư Hàng Xanh, cạnh trạm xăng", "Nhà mình ở hẻm 45/3 Lê Văn Sỹ"), places);
    }

    @Test
    void chatMeetupMessageNeedsANonBlankLocationUpTo255Characters() throws Exception {
        Product product = newProduct(seller, 120_000);
        for (String blank : new String[]{"", "   "}) {
            mvc.perform(as(buyer, post("/api/chat/send").content(meetupMessage(seller, product, blank, null).toString())))
                    .andExpect(failure(HttpStatus.BAD_REQUEST, LOCATION_REQUIRED));
        }
        ObjectNode missing = meetupMessage(seller, product, "x", null);
        missing.remove("meetupLocation");
        mvc.perform(as(buyer, post("/api/chat/send").content(missing.toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, LOCATION_REQUIRED));
        mvc.perform(as(buyer, post("/api/chat/send").content(meetupMessage(seller, product, "đ".repeat(256), null).toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, LOCATION_TOO_LONG));
        mvc.perform(as(buyer, post("/api/chat/send").content(meetupMessage(seller, product, "đ".repeat(255), null).toString())))
                .andExpect(status().isOk());

        // Luật giờ hẹn không đổi
        ObjectNode badTime = meetupMessage(seller, product, "Cổng chợ", null);
        badTime.put("meetupTime", "sáng mai");
        mvc.perform(as(buyer, post("/api/chat/send").content(badTime.toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, "Vui lòng chọn ngày và giờ hẹn gặp."));

        // Tin gửi qua WebSocket không đi qua @Valid: ChatService tự kiểm tra lại
        assertEquals(LOCATION_REQUIRED, assertThrows(BadRequestException.class,
                () -> chatService.sendMessage(chatRequest(seller, product, "  "), buyer.getEmail())).getMessage());
        assertEquals(LOCATION_TOO_LONG, assertThrows(BadRequestException.class,
                () -> chatService.sendMessage(chatRequest(seller, product, "a".repeat(256)), buyer.getEmail())).getMessage());
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM chat_messages WHERE product_id = ? AND message_type = 'MEETUP' "
                + "AND sender_id = ?", Long.class, product.getId(), buyer.getId()), "chỉ tin hợp lệ (255 ký tự) được lưu");
    }

    // ---------------------------------------------------------------- hỗ trợ

    private ObjectNode orderBody(Product product, String meetupLocation) {
        ObjectNode n = body();
        n.put("productId", product.getId());
        n.put("offeredPrice", product.getPrice());
        n.put("meetupLocation", meetupLocation);
        n.put("meetupTime", meetupTime());
        return n;
    }

    private OrderCreateRequest orderRequest(Product product, String meetupLocation) {
        OrderCreateRequest r = new OrderCreateRequest();
        r.setProductId(product.getId());
        r.setOfferedPrice(product.getPrice());
        r.setMeetupLocation(meetupLocation);
        r.setMeetupTime(meetupTime());
        return r;
    }

    private ObjectNode meetupMessage(User receiver, Product product, String meetupLocation, String content) {
        ObjectNode n = body();
        n.put("receiverId", receiver.getId());
        n.put("productId", product.getId());
        n.put("messageType", "MEETUP");
        n.put("meetupLocation", meetupLocation);
        n.put("meetupTime", meetupTime());
        n.put("offeredPrice", BigDecimal.valueOf(110_000));
        if (content != null) {
            n.put("content", content);
        }
        return n;
    }

    private ChatMessageRequest chatRequest(User receiver, Product product, String meetupLocation) {
        ChatMessageRequest r = new ChatMessageRequest();
        r.setReceiverId(receiver.getId());
        r.setProductId(product.getId());
        r.setMessageType("MEETUP");
        r.setMeetupLocation(meetupLocation);
        r.setMeetupTime(meetupTime());
        return r;
    }

    private long orderCount(Product product) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM order_requests WHERE product_id = ?", Long.class, product.getId());
    }
}
