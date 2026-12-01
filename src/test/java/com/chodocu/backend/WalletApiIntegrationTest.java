package com.chodocu.backend;

import com.chodocu.backend.dto.order.OrderResponse;
import com.chodocu.backend.dto.wallet.DepositCreateRequest;
import com.chodocu.backend.dto.wallet.DepositResponse;
import com.chodocu.backend.entity.Product;
import com.chodocu.backend.entity.User;
import com.chodocu.backend.enums.Role;
import com.chodocu.backend.security.JwtTokenProvider;
import com.chodocu.backend.service.OrderService;
import com.chodocu.backend.support.IntegrationTestBase;
import com.chodocu.backend.util.DisplayFormat;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Test tầng API thật (bộ lọc JWT + phân quyền + binding JSON + GlobalExceptionHandler) cho ví và đơn hàng theo mô hình
 * thanh toán trực tiếp: không còn thanh toán bằng ví (app cũ gửi WALLET nhận 400), không còn rút tiền / hoàn tiền,
 * phí sàn luôn do người bán chịu.
 */
class WalletApiIntegrationTest extends IntegrationTestBase {

    @Autowired MockMvc mvc;
    @Autowired JwtTokenProvider jwt;

    User admin;
    User moderator;
    User student;

    @BeforeEach
    void setUp() {
        admin = newUser(Role.ADMIN);
        moderator = newUser(Role.MODERATOR);
        student = newUser(Role.STUDENT);
    }

    @Test
    void adminCreditsWalletThroughApiAndOthersCannot() throws Exception {
        String body = """
                {"direction":"CREDIT","amount":50000,"reason":"Nạp hộ sinh viên chuyển khoản nhầm","requestId":"%s"}
                """.formatted(UUID.randomUUID());

        mvc.perform(as(admin, post("/api/admin/wallets/{id}/adjust", student.getId()).content(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.type").value("ADMIN_CREDIT"))
                .andExpect(jsonPath("$.data.amount").value(50000))
                .andExpect(jsonPath("$.data.actorName").value(admin.getFullName()));
        assertMoney(50_000, balance(student), "số dư sau khi admin nạp");

        mvc.perform(as(moderator, post("/api/admin/wallets/{id}/adjust", student.getId()).content(body)))
                .andExpect(status().isForbidden());
        mvc.perform(as(student, post("/api/admin/wallets/{id}/adjust", student.getId()).content(body)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/wallets/{id}/adjust", student.getId())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());

        mvc.perform(as(admin, post("/api/admin/wallets/{id}/adjust", student.getId())
                        .content("{\"direction\":\"CREDIT\",\"amount\":500,\"reason\":\"Nạp thử nghiệm\"}")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));
        mvc.perform(as(admin, post("/api/admin/wallets/{id}/adjust", student.getId())
                        .content("{\"direction\":\"STEAL\",\"amount\":5000,\"reason\":\"Nạp thử nghiệm\"}")))
                .andExpect(status().isBadRequest());
        assertMoney(50_000, balance(student), "request lỗi không làm đổi số dư");
    }

    @Test
    void adminWalletListingDetailAndHistory() throws Exception {
        credit(admin, student, 75_000);

        mvc.perform(as(admin, get("/api/admin/wallets").param("keyword", student.getEmail())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].userId").value(student.getId()))
                .andExpect(jsonPath("$.data.content[0].balance").value(75000))
                .andExpect(jsonPath("$.data.content[0].escrowLocked").doesNotExist())
                .andExpect(jsonPath("$.data.content[0].withdrawalPending").doesNotExist())
                .andExpect(jsonPath("$.data.meta.minBalanceToPost").value(50000))
                .andExpect(jsonPath("$.data.meta.reconciled").value(true));
        mvc.perform(as(admin, get("/api/admin/wallets/{id}", student.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.feeHeld").value(0))
                .andExpect(jsonPath("$.data.lockedConsistent").value(true))
                .andExpect(jsonPath("$.data.canPostListing").value(true))
                .andExpect(jsonPath("$.data.escrowLocked").doesNotExist())
                .andExpect(jsonPath("$.data.withdrawalPending").doesNotExist());
        mvc.perform(as(admin, get("/api/admin/wallets/{id}/transactions", student.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].typeLabel").value("Admin nạp tiền"));
        mvc.perform(as(admin, get("/api/admin/wallets/overview")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.walletCount").exists())
                .andExpect(jsonPath("$.data.moneyIn").exists())
                .andExpect(jsonPath("$.data.moneyOut").exists());
        mvc.perform(as(moderator, get("/api/admin/wallets"))).andExpect(status().isForbidden());
    }

    @Test
    void depositApproveAcceptsActualAmountFormats() throws Exception {
        DepositCreateRequest r = new DepositCreateRequest();
        r.setAmount(BigDecimal.valueOf(100_000));
        DepositResponse dep = walletService.createDeposit(r, student.getEmail());

        mvc.perform(as(admin, get("/api/admin/deposits").param("status", "PENDING").param("keyword", dep.getDepositCode())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].depositCode").value(dep.getDepositCode()));

        mvc.perform(as(admin, put("/api/admin/deposits/{id}/approve", dep.getId())
                        .content("{\"amount\":\"abc\",\"note\":\"x\"}")))
                .andExpect(status().isBadRequest());
        mvc.perform(as(admin, put("/api/admin/deposits/{id}/approve", dep.getId())
                        .content("{\"amount\":\"95.000\",\"note\":\"Sao kê nhận 95k\"}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"))
                .andExpect(jsonPath("$.data.creditedAmount").value(95000));
        assertMoney(95_000, balance(student), "cộng đúng số thực nhận");
    }

    @Test
    void userWalletSummaryHasNoWithdrawalFieldsAndWithdrawalRoutesAreGone() throws Exception {
        credit(admin, student, 120_000);

        mvc.perform(as(student, get("/api/wallet")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.balance").value(120000))
                .andExpect(jsonPath("$.data.lockedBalance").value(0))
                .andExpect(jsonPath("$.data.totalBalance").value(120000))
                .andExpect(jsonPath("$.data.bankCode").exists())
                .andExpect(jsonPath("$.data.bankName").exists())
                .andExpect(jsonPath("$.data.accountNo").exists())
                .andExpect(jsonPath("$.data.accountName").exists())
                .andExpect(jsonPath("$.data.recentDeposits").isArray())
                .andExpect(jsonPath("$.data.pendingDeposits").isArray())
                .andExpect(jsonPath("$.data.recentTransactions").isArray())
                .andExpect(jsonPath("$.data.recentTransactions[0].typeLabel").value("Admin nạp tiền"))
                .andExpect(jsonPath("$.data.minBalanceToPost").value(50000))
                .andExpect(jsonPath("$.data.canPostListing").value(true))
                .andExpect(jsonPath("$.data.depositExpireMinutes").isNumber())
                .andExpect(jsonPath("$.data.recentWithdrawals").doesNotExist())
                .andExpect(jsonPath("$.data.pendingWithdrawalAmount").doesNotExist())
                .andExpect(jsonPath("$.data.minWithdrawAmount").doesNotExist());

        String withdrawal = """
                {"amount":60000,"bankCode":"VCB","bankName":"Vietcombank","accountNo":"0123456789","accountName":"Nguyen Van A"}""";
        mvc.perform(as(student, post("/api/wallet/withdrawals").content(withdrawal))).andExpect(removedRoute());
        mvc.perform(as(student, get("/api/wallet/withdrawals"))).andExpect(removedRoute());
        mvc.perform(as(student, put("/api/wallet/withdrawals/{id}/cancel", 1))).andExpect(removedRoute());
        mvc.perform(as(admin, get("/api/admin/withdrawals").param("status", "PENDING"))).andExpect(removedRoute());
        mvc.perform(as(admin, put("/api/admin/withdrawals/{id}/approve", 1).content("{\"providerRef\":\"FT99887766\"}")))
                .andExpect(removedRoute());
        mvc.perform(as(admin, put("/api/admin/withdrawals/{id}/reject", 1).content("{\"reason\":\"Sai tên\"}")))
                .andExpect(removedRoute());

        assertMoney(120_000, balance(student), "số dư không đổi");
        assertMoney(0, locked(student), "không có tiền bị giữ");
        assertEquals(1, ledgerCount(student), "chỉ có bút toán admin nạp");
        assertLedgerConsistent(student);
    }

    @Test
    void orderApiRejectsWalletPaymentAndRunsTheDirectPaymentFlow() throws Exception {
        User buyer = newUser(Role.STUDENT);
        User seller = newUser(Role.STUDENT);
        Product product = newProduct(seller, 200_000);
        long fee = platformSettingService.calculate(BigDecimal.valueOf(200_000)).getPlatformFeeAmount().longValue();

        // App cũ còn gửi WALLET: 400 kèm hướng dẫn, không tạo đơn
        for (String legacy : List.of("WALLET", "wallet")) {
            mvc.perform(as(buyer, post("/api/orders").content(orderBody(product, legacy))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.success").value(false))
                    .andExpect(jsonPath("$.message").value(OrderService.WALLET_PAYMENT_REMOVED_MESSAGE));
        }
        mvc.perform(as(buyer, post("/api/orders").content(orderBody(product, "BANK_TRANSFER"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(OrderService.INVALID_PAYMENT_METHOD_MESSAGE));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM order_requests WHERE product_id = ?", Long.class,
                product.getId()), "yêu cầu lỗi không tạo đơn");

        // Không gửi paymentMethod = thanh toán trực tiếp; người mua không cần ví
        String created = mvc.perform(as(buyer, post("/api/orders").content(orderBody(product, null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.paymentMethod").value("CASH"))
                .andExpect(jsonPath("$.data.feePayer").value("SELLER"))
                .andExpect(jsonPath("$.data.paymentStatus").value("PENDING_PAYMENT"))
                .andExpect(jsonPath("$.data.paymentStatusLabel").value("Chờ thanh toán"))
                .andExpect(jsonPath("$.data.platformFeeAmount").value(fee))
                .andExpect(jsonPath("$.data.finalBuyerAmount").value(200000))
                .andExpect(jsonPath("$.data.finalSellerAmount").value(200000 - fee))
                .andReturn().getResponse().getContentAsString();
        long orderId = ((Number) JsonPath.read(created, "$.data.id")).longValue();

        // Người bán chưa đủ tiền giữ phí: 400 hướng dẫn nạp thêm
        mvc.perform(as(seller, put("/api/orders/{id}/accept", orderId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("nạp thêm tiền vào ví")));
        credit(admin, seller, 60_000);
        mvc.perform(as(seller, put("/api/orders/{id}/accept", orderId).content("{\"sellerNote\":\"Hẹn 5h\"}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.data.paymentStatus").value("FEE_HELD"))
                .andExpect(jsonPath("$.data.paymentStatusLabel").value("Đã giữ phí sàn"));
        assertMoney(fee, locked(seller), "giữ toàn bộ phí");

        mvc.perform(as(buyer, put("/api/orders/{id}/complete", orderId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.paymentStatus").value("COMPLETED"))
                .andExpect(jsonPath("$.data.finalBuyerAmount").value(200000))
                .andExpect(jsonPath("$.data.finalSellerAmount").value(200000 - fee));
        assertMoney(60_000 - fee, balance(seller), "người bán trả đúng phí");
        assertMoney(0, locked(seller), "hết giữ");
        assertEquals(0, ledgerCount(buyer), "ví người mua không bị động tới");
        assertMoney(0, balance(buyer), "người mua không cần ví");
        assertLedgerConsistent(seller);

        mvc.perform(as(buyer, get("/api/orders/fee-preview").param("amount", "200000")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.feePayer").value("SELLER"))
                .andExpect(jsonPath("$.data.buyerPayAmount").value(200000))
                .andExpect(jsonPath("$.data.sellerReceiveAmount").value(200000 - fee));
    }

    @Test
    void removedSettingsCannotBeChangedOrListed() throws Exception {
        mvc.perform(as(admin, put("/api/admin/settings/{key}", "fee_payer").content("{\"value\":\"BUYER\"}")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("người bán chịu")));
        mvc.perform(as(admin, put("/api/admin/settings/{key}", "min_withdraw_amount").content("{\"value\":\"50000\"}")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("không hỗ trợ rút tiền")));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM platform_settings "
                + "WHERE setting_key IN ('fee_payer', 'min_withdraw_amount')", Long.class), "không tạo lại cài đặt đã bỏ");

        mvc.perform(as(admin, get("/api/admin/settings")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].key", hasItem("min_wallet_balance_to_post")))
                .andExpect(jsonPath("$.data[*].key", not(hasItem("fee_payer"))))
                .andExpect(jsonPath("$.data[*].key", not(hasItem("min_withdraw_amount"))));
        mvc.perform(as(admin, get("/api/admin/financial")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.feePayer").value("SELLER"));
    }

    @Test
    void adminOrderStatusWaivesFeeAndRefundEndpointIsGone() throws Exception {
        User buyer = newUser(Role.STUDENT);
        User seller = newUser(Role.STUDENT);
        credit(admin, seller, 100_000);
        OrderResponse order = placeOrder(buyer, newProduct(seller, 200_000), "CASH");
        orderService.acceptOrder(order.getId(), seller.getEmail(), null);

        mvc.perform(as(admin, put("/api/admin/orders/{id}/status", order.getId())
                        .content("{\"status\":\"COMPLETED\",\"note\":\"Xử lý tranh chấp\",\"waiveFee\":true}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.paymentStatus").value("WAIVED"))
                .andExpect(jsonPath("$.data.paymentStatusLabel").value("Miễn phí sàn"));
        assertMoney(100_000, balance(seller), "miễn phí -> trả lại phí giữ");

        mvc.perform(as(admin, post("/api/admin/orders/{id}/refund", order.getId()).content("{\"reason\":\"Hoàn thử nghiệm\"}")))
                .andExpect(removedRoute());
        assertEquals("WAIVED", paymentStatus(order.getId()), "đơn giữ nguyên");
        assertMoney(100_000, balance(seller), "không có hoàn tiền");
    }

    @Test
    void adminSeesPlatformRevenueWalletAndLedger() throws Exception {
        User buyer = newUser(Role.STUDENT);
        User seller = newUser(Role.STUDENT);
        credit(admin, seller, 100_000);
        OrderResponse order = placeOrder(buyer, newProduct(seller, 200_000), "CASH");
        long fee = order.getPlatformFeeAmount().longValue();
        orderService.acceptOrder(order.getId(), seller.getEmail(), null);
        orderService.completeOrder(order.getId(), buyer.getEmail());

        mvc.perform(as(admin, get("/api/admin/platform-wallet")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.balance").value(platformBalance().longValue()))
                .andExpect(jsonPath("$.data.totalIncome").exists())
                .andExpect(jsonPath("$.data.incomeCount").exists())
                .andExpect(jsonPath("$.data.totalRefunded").doesNotExist())
                .andExpect(jsonPath("$.data.refundCount").doesNotExist());
        mvc.perform(as(admin, get("/api/admin/platform-wallet/transactions").param("page", "0").param("size", "5")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].orderCode").value(order.getOrderCode()))
                .andExpect(jsonPath("$.data.content[0].type").value("FEE_INCOME"))
                .andExpect(jsonPath("$.data.content[0].typeLabel").value("Thu phí sàn"))
                .andExpect(jsonPath("$.data.content[0].amount").value(fee))
                .andExpect(jsonPath("$.data.content[0].userId").value(seller.getId()));
        mvc.perform(as(admin, get("/api/admin/wallets/overview")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reconciled").value(true))
                .andExpect(jsonPath("$.data.platformBalance").value(platformBalance().longValue()));

        mvc.perform(as(moderator, get("/api/admin/platform-wallet"))).andExpect(status().isForbidden());
        mvc.perform(as(student, get("/api/admin/platform-wallet/transactions"))).andExpect(status().isForbidden());
    }

    @Test
    void webhookRequiresSecretAndIsIdempotent() throws Exception {
        DepositCreateRequest r = new DepositCreateRequest();
        r.setAmount(BigDecimal.valueOf(50_000));
        DepositResponse dep = walletService.createDeposit(r, student.getEmail());
        String payload = """
                {"content":"%s chuyen tien","transferAmount":50000,"referenceCode":"FT%s","transferType":"in"}
                """.formatted(dep.getDepositCode(), UUID.randomUUID().toString().substring(0, 8));

        mvc.perform(post("/api/webhooks/vietqr").contentType(MediaType.APPLICATION_JSON)
                        .header("X-Webhook-Secret", "wrong").content(payload))
                .andExpect(status().isUnauthorized());
        assertMoney(0, balance(student), "sai secret không cộng tiền");

        mvc.perform(post("/api/webhooks/vietqr").contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Apikey test-webhook-secret").content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"));
        mvc.perform(post("/api/webhooks/vietqr").contentType(MediaType.APPLICATION_JSON)
                        .header("X-Webhook-Secret", "test-webhook-secret").content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value(containsString("đã được xử lý")));
        assertMoney(50_000, balance(student), "cộng đúng 1 lần");
    }

    // ---------------------------------------------------------------- hỗ trợ

    /** Endpoint đã bỏ: 404 (không có đường dẫn) hoặc 405 (đường dẫn còn nhưng không nhận phương thức này). */
    private static ResultMatcher removedRoute() {
        return result -> {
            int code = result.getResponse().getStatus();
            assertTrue(code == 404 || code == 405, "endpoint đã bỏ phải trả 404/405 nhưng là " + code + ": "
                    + result.getResponse().getContentAsString());
        };
    }

    private String orderBody(Product product, String paymentMethod) {
        String meetupTime = DisplayFormat.nowInVietnam().plusDays(1).withSecond(0).withNano(0)
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"));
        return """
                {"productId":%d,"offeredPrice":%s,"meetupLocation":"%s","meetupTime":"%s"%s}"""
                .formatted(product.getId(), product.getPrice().toPlainString(), university().getMeetupSpots().get(0),
                        meetupTime, paymentMethod == null ? "" : ",\"paymentMethod\":\"" + paymentMethod + "\"");
    }

    private MockHttpServletRequestBuilder as(User user, MockHttpServletRequestBuilder builder) {
        String token = jwt.generateTokenFromEmail(user.getEmail(), user.getId(), user.getRole().name());
        return builder.header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON);
    }
}
