package com.chodocu.backend;

import com.chodocu.backend.entity.Product;
import com.chodocu.backend.entity.Province;
import com.chodocu.backend.entity.User;
import com.chodocu.backend.enums.Role;
import com.chodocu.backend.support.ApiTestBase;
import com.chodocu.backend.util.DisplayFormat;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Luồng đầu-cuối qua HTTP đúng như app gọi (đặt mua -> người bán chấp nhận -> hoàn tất) để trả lời: khi đơn hoàn tất,
 * ví người bán có bị trừ phí sàn không, và hệ thống có tự cập nhật không (chỉ MỘT yêu cầu hoàn tất, không cần thao tác
 * thủ công nào của admin, không cần tác vụ nền): ví / sổ cái người bán, ví doanh thu sàn, trạng thái đơn và tin,
 * số liệu bảng điều khiển admin (bộ nhớ đệm tự làm mới), thông báo cho hai bên.
 */
class OrderCompletionApiIntegrationTest extends ApiTestBase {

    /** Giá đơn 250.000 đ: bậc phí mặc định "100.000 - 1 triệu" là 4% = 10.000 đ (đã tròn theo bước 1.000 đ). */
    private static final long PRICE = 250_000;
    private static final long FEE = 10_000;
    private static final long START_BALANCE = 100_000;

    private User admin;
    private User seller;
    private User buyer;
    private Product product;

    @BeforeEach
    void setUp() {
        admin = newUser(Role.ADMIN);
        Province sellerProvince = province("Hải Phòng");
        seller = newUser(Role.STUDENT, sellerProvince, ward(sellerProvince, 2));
        Province buyerProvince = province("TP. Hồ Chí Minh");
        buyer = newUser(Role.STUDENT, buyerProvince, ward(buyerProvince, 5));
        credit(admin, seller, START_BALANCE);
        product = newProduct(seller, PRICE, sellerProvince, ward(sellerProvince, 3));
    }

    // =====================================================================
    // Hoàn tất đơn: ví người bán bị trừ phí sàn ngay trong yêu cầu hoàn tất
    // =====================================================================

    @Test
    void buyerConfirmsAndTheSellerWalletIsChargedAutomatically() throws Exception {
        assertCompletedAndCharged(placeAndAccept(), buyer);
    }

    @Test
    void sellerConfirmsWithTheSameResult() throws Exception {
        assertCompletedAndCharged(placeAndAccept(), seller);
    }

    @Test
    void adminCompletionChargesTheSameFee() throws Exception {
        assertCompletedAndCharged(placeAndAccept(), admin);
    }

    @Test
    void confirmingTwiceNeverChargesTwice() throws Exception {
        long orderId = placeAndAccept();
        call(buyer, put("/api/orders/{id}/complete", orderId));
        long ledgerRows = ledgerCount(seller);

        mvc.perform(as(seller, put("/api/orders/{id}/complete", orderId)))
                .andExpect(failure(HttpStatus.BAD_REQUEST, "Chỉ có thể hoàn tất đơn đang ở trạng thái Đang giao dịch"));
        mvc.perform(as(buyer, put("/api/orders/{id}/complete", orderId)))
                .andExpect(failure(HttpStatus.BAD_REQUEST, "Chỉ có thể hoàn tất đơn đang ở trạng thái Đang giao dịch"));

        assertWallet(START_BALANCE - FEE, 0);
        assertEquals(ledgerRows, ledgerCount(seller), "không thêm bút toán nào");
        assertEquals(1L, ledgerCount(seller, orderId, "PLATFORM_FEE"));
        assertEquals(1L, platformTxCount(orderId, "FEE_INCOME"));
        assertLedgerConsistent(seller);
    }

    @Test
    void cancellingAfterAcceptanceGivesTheHeldFeeBackAndChargesNothing() throws Exception {
        long orderId = placeAndAccept();
        BigDecimal platformBefore = platformBalance();

        JsonNode cancelled = call(buyer, put("/api/orders/{id}/reject", orderId)
                .content("{\"reason\":\"Đổi ý, không mua nữa\"}"));
        assertEquals("CANCELLED", cancelled.get("status").asText());
        assertEquals("FEE_RELEASED", cancelled.get("paymentStatus").asText());

        assertWallet(START_BALANCE, 0);
        assertEquals(1L, ledgerCount(seller, orderId, "FEE_HOLD"));
        assertEquals(1L, ledgerCount(seller, orderId, "FEE_RELEASE"));
        assertEquals(0L, ledgerCount(seller, orderId, "PLATFORM_FEE"), "đơn hủy không thu phí");
        assertEquals(0L, platformTxCount(orderId, "FEE_INCOME"));
        assertEquals(0, platformBefore.compareTo(platformBalance()), "ví doanh thu sàn không đổi");
        assertEquals("APPROVED", productStatus(product.getId()), "tin mở bán lại");
        assertLedgerConsistent(seller);
    }

    // ---------------------------------------------------------------- các bước dùng chung

    /** Người mua đặt mua, người bán chấp nhận (phí sàn được giữ trong ví người bán); trả về id đơn. */
    private long placeAndAccept() throws Exception {
        assertWallet(START_BALANCE, 0);

        JsonNode preview = call(buyer, get("/api/orders/fee-preview").param("amount", String.valueOf(PRICE)));
        assertEquals(FEE, preview.get("platformFeeAmount").asLong(), "biểu phí công bố: " + preview);
        assertEquals(PRICE - FEE, preview.get("sellerReceiveAmount").asLong(), "biểu phí công bố: " + preview);

        JsonNode placed = call(buyer, post("/api/orders").content(body()
                .put("productId", product.getId())
                .put("offeredPrice", PRICE)
                .put("meetupLocation", MEETUP_PLACE)
                .put("meetupTime", meetupTime())
                .put("paymentMethod", "CASH").toString()));
        long orderId = placed.get("id").asLong();
        assertEquals("PENDING", placed.get("status").asText());
        assertEquals("PENDING_PAYMENT", placed.get("paymentStatus").asText());
        assertEquals(FEE, placed.get("platformFeeAmount").asLong(), "phí sàn chốt ngay khi đặt mua");
        assertWallet(START_BALANCE, 0); // mới đặt mua: chưa động tới ví người bán

        JsonNode accepted = call(seller, put("/api/orders/{id}/accept", orderId));
        assertEquals("ACCEPTED", accepted.get("status").asText());
        assertEquals("FEE_HELD", accepted.get("paymentStatus").asText());
        assertWallet(START_BALANCE - FEE, FEE); // khả dụng giảm, phí chuyển sang "đang giữ", tổng ví chưa đổi
        assertEquals("IN_TRANSACTION", productStatus(product.getId()));
        return orderId;
    }

    /**
     * Một người xác nhận hoàn tất (1 yêu cầu duy nhất) rồi kiểm tra NGAY mọi thứ đã tự cập nhật xong:
     * phí sàn bị trừ hẳn khỏi ví người bán, ví doanh thu sàn được cộng, đơn / tin đổi trạng thái, bảng điều khiển
     * (đang nằm trong bộ nhớ đệm) tự làm mới, hai bên nhận thông báo.
     */
    private void assertCompletedAndCharged(long orderId, User actor) throws Exception {
        adminStatsCache.invalidate();
        JsonNode statsBefore = call(admin, get("/api/admin/stats")); // số liệu ngay trước khi hoàn tất (đã vào bộ nhớ đệm)
        BigDecimal platformBefore = platformBalance();

        JsonNode completed = complete(actor, orderId);

        assertEquals("COMPLETED", completed.get("status").asText());
        assertEquals("COMPLETED", completed.get("paymentStatus").asText());
        assertEquals(FEE, completed.get("platformFeeAmount").asLong());
        assertEquals(PRICE - FEE, completed.get("finalSellerAmount").asLong());
        assertEquals(PRICE, completed.get("finalBuyerAmount").asLong());

        // Ví người bán: phí đã giữ lúc chấp nhận bị trừ hẳn, không còn "đang giữ"; tổng ví giảm đúng bằng phí sàn
        assertWallet(START_BALANCE - FEE, 0);
        JsonNode hold = ledgerRow(orderId, "FEE_HOLD");
        assertEquals(-FEE, hold.get("amount").asLong());
        assertEquals(START_BALANCE, hold.get("balanceBefore").asLong());
        assertEquals(START_BALANCE - FEE, hold.get("balanceAfter").asLong());
        assertEquals(0L, hold.get("lockedBefore").asLong());
        assertEquals(FEE, hold.get("lockedAfter").asLong());
        JsonNode charge = ledgerRow(orderId, "PLATFORM_FEE");
        assertEquals(0L, charge.get("amount").asLong(), "khoản phí lấy từ phần đã giữ nên khả dụng không đổi thêm");
        assertEquals(START_BALANCE - FEE, charge.get("balanceAfter").asLong());
        assertEquals(FEE, charge.get("lockedBefore").asLong());
        assertEquals(0L, charge.get("lockedAfter").asLong());
        assertEquals(0L, ledgerCount(seller, orderId, "FEE_RELEASE"), "không trả lại phí khi đã hoàn tất");
        assertLedgerConsistent(seller);

        // Đơn, tin, số giao dịch của người bán, bản ghi doanh thu
        assertEquals("COMPLETED", orderStatus(orderId));
        assertEquals("COMPLETED", paymentStatus(orderId));
        assertEquals("SOLD", productStatus(product.getId()));
        assertEquals(1L, jdbc.queryForObject("SELECT completed_deals FROM users WHERE id = ?", Long.class, seller.getId()));
        Map<String, Object> record = jdbc.queryForMap("SELECT transaction_amount, platform_fee_amount, seller_receive_amount "
                + "FROM transactions WHERE order_id = ?", orderId);
        assertMoney(PRICE, (BigDecimal) record.get("transaction_amount"), "bản ghi doanh thu: giá đơn");
        assertMoney(FEE, (BigDecimal) record.get("platform_fee_amount"), "bản ghi doanh thu: phí sàn");
        assertMoney(PRICE - FEE, (BigDecimal) record.get("seller_receive_amount"), "bản ghi doanh thu: người bán thực nhận");

        // Ví doanh thu sàn được cộng đúng phí của đơn (đúng 1 lần)
        assertEquals(1L, platformTxCount(orderId, "FEE_INCOME"));
        assertMoney(FEE, platformNet(orderId), "doanh thu sàn của đơn");
        assertMoney(platformBefore.longValueExact() + FEE, platformBalance(), "ví doanh thu sàn");

        // Người mua không bị động tới ví
        assertFalse(hasWallet(buyer), "người mua không có ví");
        assertEquals(0L, ledgerCount(buyer));

        // Bảng điều khiển admin tự cập nhật (không gọi làm mới bộ nhớ đệm ở đây)
        JsonNode statsAfter = call(admin, get("/api/admin/stats"));
        assertEquals(statsBefore.get("completedOrders").asLong() + 1, statsAfter.get("completedOrders").asLong(), "đơn hoàn tất");
        assertEquals(statsBefore.get("soldProducts").asLong() + 1, statsAfter.get("soldProducts").asLong(), "tin đã bán");
        assertEquals(statsBefore.get("inTransactionProducts").asLong() - 1, statsAfter.get("inTransactionProducts").asLong(),
                "tin đang giao dịch");
        assertEquals(statsBefore.get("totalOrders").asLong(), statsAfter.get("totalOrders").asLong(), "tổng số đơn");
        assertEquals(statsBefore.get("totalPlatformFees").asLong() + FEE, statsAfter.get("totalPlatformFees").asLong(),
                "tổng phí sàn đã thu");

        // Thông báo cho hai bên
        String orderCode = completed.get("orderCode").asText();
        if (actor.getRole() == Role.ADMIN) {
            for (User party : new User[]{seller, buyer}) {
                JsonNode note = notification(party, orderId, "ORDER_ADMIN_UPDATED");
                assertTrue(note.get("message").asText().contains(orderCode), note.toString());
            }
        } else {
            JsonNode sellerNote = notification(seller, orderId, "ORDER_COMPLETED");
            String charged = "phí sàn " + DisplayFormat.money(BigDecimal.valueOf(FEE)) + " đã trừ từ ví của bạn";
            assertTrue(sellerNote.get("message").asText().contains(orderCode), sellerNote.toString());
            assertTrue(sellerNote.get("message").asText().contains(charged), sellerNote.toString());
            JsonNode buyerNote = notification(buyer, orderId, "ORDER_COMPLETED");
            assertTrue(buyerNote.get("message").asText().contains("Bạn đã mua thành công"), buyerNote.toString());
        }
    }

    /** Người dùng xác nhận qua API người dùng; admin hoàn tất qua trang quản trị. */
    private JsonNode complete(User actor, long orderId) throws Exception {
        if (actor.getRole() == Role.ADMIN) {
            return call(actor, put("/api/admin/orders/{id}/status", orderId)
                    .content("{\"status\":\"COMPLETED\",\"note\":\"Hai bên đã giao nhận xong\"}"));
        }
        return call(actor, put("/api/orders/{id}/complete", orderId));
    }

    // ---------------------------------------------------------------- đọc qua API

    private JsonNode call(User user, MockHttpServletRequestBuilder request) throws Exception {
        MvcResult res = mvc.perform(as(user, request)).andExpect(status().isOk()).andReturn();
        JsonNode data = data(res);
        assertNotNull(data, text(res));
        return data;
    }

    /** Ví người bán theo API (đúng như màn hình ví của app) và theo DB: số dư khả dụng, phí đang giữ, tổng. */
    private void assertWallet(long available, long held) throws Exception {
        JsonNode wallet = call(seller, get("/api/wallet"));
        assertEquals(available, wallet.get("balance").asLong(), "API: số dư khả dụng " + wallet);
        assertEquals(held, wallet.get("lockedBalance").asLong(), "API: phí sàn đang giữ " + wallet);
        assertEquals(available + held, wallet.get("totalBalance").asLong(), "API: tổng ví " + wallet);
        assertMoney(available, balance(seller), "DB: số dư khả dụng");
        assertMoney(held, locked(seller), "DB: phí sàn đang giữ");
    }

    /** Đúng 1 dòng lịch sử ví của người bán thuộc đơn này, theo loại. */
    private JsonNode ledgerRow(long orderId, String type) throws Exception {
        JsonNode rows = call(seller, get("/api/wallet/transactions"));
        JsonNode found = null;
        for (JsonNode row : rows) {
            if (type.equals(row.get("type").asText()) && row.get("referenceId").asLong() == orderId) {
                assertNull(found, "mỗi đơn chỉ có 1 dòng " + type + ": " + rows);
                found = row;
            }
        }
        assertNotNull(found, "thiếu dòng " + type + " của đơn " + orderId + ": " + rows);
        return found;
    }

    private JsonNode notification(User user, long orderId, String type) throws Exception {
        for (JsonNode note : call(user, get("/api/notifications"))) {
            if (type.equals(note.get("type").asText()) && note.get("referenceId").asLong() == orderId) {
                return note;
            }
        }
        return fail("Thiếu thông báo " + type + " của đơn " + orderId + " cho " + user.getEmail());
    }
}
