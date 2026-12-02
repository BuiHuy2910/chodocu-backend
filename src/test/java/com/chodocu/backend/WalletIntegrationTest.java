package com.chodocu.backend;

import com.chodocu.backend.dto.admin.FeeCalculationResponse;
import com.chodocu.backend.dto.admin.PlatformSettingDto;
import com.chodocu.backend.dto.order.OrderResponse;
import com.chodocu.backend.dto.product.ProductRequest;
import com.chodocu.backend.dto.wallet.DepositCreateRequest;
import com.chodocu.backend.dto.wallet.DepositResponse;
import com.chodocu.backend.dto.wallet.PlatformTransactionResponse;
import com.chodocu.backend.dto.wallet.PlatformWalletResponse;
import com.chodocu.backend.dto.wallet.VietQrWebhookPayload;
import com.chodocu.backend.dto.wallet.WalletAdjustRequest;
import com.chodocu.backend.dto.wallet.WalletSummaryResponse;
import com.chodocu.backend.dto.wallet.WalletTransactionResponse;
import com.chodocu.backend.dto.wallet.WebhookResult;
import com.chodocu.backend.entity.Product;
import com.chodocu.backend.entity.Province;
import com.chodocu.backend.entity.User;
import com.chodocu.backend.enums.OrderStatus;
import com.chodocu.backend.enums.ProductCondition;
import com.chodocu.backend.enums.ProductStatus;
import com.chodocu.backend.enums.Role;
import com.chodocu.backend.exception.BadRequestException;
import com.chodocu.backend.service.AdminService;
import com.chodocu.backend.service.MaintenanceJobs;
import com.chodocu.backend.service.OrderService;
import com.chodocu.backend.service.ProductService;
import com.chodocu.backend.support.IntegrationTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Test tích hợp luồng tiền theo mô hình THANH TOÁN TRỰC TIẾP: sàn chỉ là trung gian thu phí của người bán,
 * không giữ tiền hộ, không có thanh toán bằng ví (WALLET / Escrow) và không có rút tiền.
 * - Người mua không cần ví, không trả gì cho sàn; ví người mua không bao giờ bị động tới.
 * - Người bán: chấp nhận -> giữ toàn bộ phí (FEE_HOLD); hoàn tất -> trừ phí (PLATFORM_FEE), ví sàn thu (FEE_INCOME);
 *   hủy / từ chối sau khi chấp nhận (hai bên, admin) -> trả lại phí đúng 1 lần (FEE_RELEASE); phí 0đ -> WAIVED.
 * - Ví chỉ để nạp tiền VietQR / admin cộng, đủ 50k để đăng bài bán và trả phí sàn.
 * Sau mỗi kịch bản đều kiểm tra bất biến sổ cái của các ví liên quan (và bảo toàn tiền toàn hệ thống ở @AfterEach).
 */
class WalletIntegrationTest extends IntegrationTestBase {

    @Autowired ProductService productService;
    @Autowired AdminService adminService;
    @Autowired MaintenanceJobs maintenanceJobs;

    User admin;

    @BeforeEach
    void setUp() {
        admin = newUser(Role.ADMIN);
    }

    // =====================================================================
    // Nạp tiền VietQR
    // =====================================================================

    @Test
    void depositApprovedConcurrentlyIsCreditedOnlyOnce() throws Exception {
        User user = newUser(Role.STUDENT);
        DepositResponse dep = createDeposit(user, 100_000);
        walletService.confirmTransferred(dep.getId(), "https://example.com/bill.jpg", user.getEmail());

        List<Object> results = runConcurrently(List.<Callable<Object>>of(
                () -> walletService.approveDeposit(dep.getId(), null, "ok", admin.getEmail()),
                () -> walletService.approveDeposit(dep.getId(), null, "ok", admin.getEmail()),
                () -> walletService.approveDeposit(dep.getId(), null, "ok", admin.getEmail())));

        assertEquals(1, results.stream().filter(r -> r instanceof DepositResponse).count(), "chỉ 1 lần duyệt thành công: " + results);
        assertTrue(results.stream().filter(r -> !(r instanceof DepositResponse)).allMatch(r -> r instanceof BadRequestException),
                "các lần còn lại bị từ chối nghiệp vụ: " + results);
        assertMoney(100_000, balance(user), "số dư sau duyệt");
        assertEquals(1, ledgerCount(user, "TOPUP"));
        assertLedgerConsistent(user);
    }

    @Test
    void depositApprovedWithActualReceivedAmount() {
        User user = newUser(Role.STUDENT);
        DepositResponse dep = createDeposit(user, 100_000);
        DepositResponse approved = walletService.approveDeposit(dep.getId(), BigDecimal.valueOf(95_000), null, admin.getEmail());

        assertEquals("APPROVED", approved.getStatus());
        assertMoney(95_000, approved.getCreditedAmount(), "creditedAmount");
        assertMoney(95_000, balance(user), "số dư");
        assertThrows(BadRequestException.class,
                () -> walletService.approveDeposit(dep.getId(), null, null, admin.getEmail()), "không duyệt lần 2");
        assertThrows(BadRequestException.class,
                () -> walletService.rejectDeposit(dep.getId(), "x", admin.getEmail()), "không từ chối lệnh đã duyệt");
        assertThrows(BadRequestException.class,
                () -> walletService.approveDeposit(createDeposit(user, 50_000).getId(), new BigDecimal("1000.5"), null,
                        admin.getEmail()), "số tiền lẻ bị từ chối");
        assertLedgerConsistent(user);
    }

    @Test
    void webhookCreditsReceivedAmountAndIsIdempotent() {
        User user = newUser(Role.STUDENT);
        DepositResponse dep = createDeposit(user, 200_000);
        String ref = "FT" + UUID.randomUUID().toString().substring(0, 10);

        WebhookResult first = walletService.processWebhookDeposit(webhook("CK " + dep.getDepositCode() + " nap vi", 150_000, ref, "in"));
        assertFalse(first.duplicate());
        assertMoney(150_000, balance(user), "cộng đúng số tiền thực nhận");
        assertMoney(150_000, first.deposit().getCreditedAmount(), "creditedAmount");

        WebhookResult again = walletService.processWebhookDeposit(webhook("CK " + dep.getDepositCode(), 150_000, ref, "in"));
        assertTrue(again.duplicate(), "gửi lại cùng giao dịch là duplicate");
        assertMoney(150_000, balance(user), "không cộng lần 2");

        WebhookResult out = walletService.processWebhookDeposit(webhook("CK " + dep.getDepositCode(), 150_000, "OUT1", "out"));
        assertTrue(out.duplicate(), "tiền ra bị bỏ qua");

        assertThrows(BadRequestException.class, () -> walletService.processWebhookDeposit(
                webhook("CK " + dep.getDepositCode(), 10_000, ref + "X", "in")), "giao dịch khác cho lệnh đã cộng phải đối soát tay");
        assertThrows(BadRequestException.class, () -> walletService.processWebhookDeposit(
                webhook("chuyen tien an trua", 10_000, ref + "Y", "in")), "không có mã nạp");
        assertEquals(1, ledgerCount(user, "TOPUP"));
        assertLedgerConsistent(user);
    }

    @Test
    void expiredDepositCanBeReconfirmedAndApproved() {
        User user = newUser(Role.STUDENT);
        DepositResponse dep = createDeposit(user, 80_000);
        jdbc.update("UPDATE wallet_deposit_requests SET expires_at = expires_at - INTERVAL '2 hours' WHERE id = ?", dep.getId());

        assertTrue(walletService.expireStaleDeposits() >= 1);
        assertEquals("EXPIRED", depositStatus(dep.getId()));

        DepositResponse reconfirmed = walletService.confirmTransferred(dep.getId(), null, user.getEmail());
        assertEquals("PENDING", reconfirmed.getStatus(), "báo đã chuyển sau hạn -> quay lại hàng chờ duyệt");
        walletService.expireStaleDeposits();
        assertEquals("PENDING", depositStatus(dep.getId()), "lệnh đã báo chuyển không bị hết hạn lại");

        walletService.approveDeposit(dep.getId(), null, null, admin.getEmail());
        assertMoney(80_000, balance(user), "số dư");

        WalletSummaryResponse summary = walletService.getMyWallet(user.getEmail());
        assertEquals(summary.getRecentDeposits(), summary.getPendingDeposits(), "pendingDeposits giữ tương thích app cũ");
        assertMoney(80_000, summary.getBalance(), "summary balance");
        assertLedgerConsistent(user);
    }

    // =====================================================================
    // Điều kiện đăng bài bán: số dư khả dụng >= 50.000đ
    // =====================================================================

    @Test
    void postingPaidListingRequiresMinimumAvailableBalance() {
        User seller = newUser(Role.STUDENT);

        BadRequestException ex = assertThrows(BadRequestException.class, () -> createListing(seller, 120_000, false));
        assertTrue(ex.getMessage().contains("50.000"), ex.getMessage());
        assertFalse(walletService.getMyWallet(seller.getEmail()).getCanPostListing());

        assertNotNull(createListing(seller, 0, true), "tặng miễn phí không cần số dư");

        credit(admin, seller, 49_999);
        assertThrows(BadRequestException.class, () -> createListing(seller, 120_000, false), "49.999đ chưa đủ");

        credit(admin, seller, 1);
        assertNotNull(createListing(seller, 120_000, false), "đủ 50.000đ thì đăng được");
        assertTrue(walletService.getMyWallet(seller.getEmail()).getCanPostListing());

        User mod = newUser(Role.MODERATOR);
        assertNotNull(createListing(mod, 120_000, false), "nhân viên được miễn");

        setSetting(admin, "min_wallet_balance_to_post", "0");
        try {
            assertNotNull(createListing(newUser(Role.STUDENT), 120_000, false), "0 = tắt quy định");
        } finally {
            setSetting(admin, "min_wallet_balance_to_post", "50000");
        }
        assertThrows(BadRequestException.class, () -> createListing(newUser(Role.STUDENT), 120_000, false));
    }

    @Test
    void heldPlatformFeeDoesNotCountTowardPostingBalance() {
        User seller = newUser(Role.STUDENT);
        User buyer = newUser(Role.STUDENT);
        credit(admin, seller, 55_000);
        assertNotNull(createListing(seller, 90_000, false), "55.000đ khả dụng thì đăng được");

        OrderResponse order = placeOrder(buyer, newProduct(seller, 200_000), "CASH");
        long fee = order.getPlatformFeeAmount().longValue();
        orderService.acceptOrder(order.getId(), seller.getEmail(), null);

        assertMoney(55_000 - fee, balance(seller), "khả dụng còn lại sau khi giữ phí");
        assertMoney(fee, locked(seller), "phí đang giữ");
        assertThrows(BadRequestException.class, () -> createListing(seller, 90_000, false),
                "phí sàn đang giữ không được tính vào số dư đăng bài");
        assertFalse(walletService.getMyWallet(seller.getEmail()).getCanPostListing());
        assertLedgerConsistent(seller);
    }

    // =====================================================================
    // Phương thức thanh toán: chỉ thanh toán trực tiếp, WALLET bị từ chối
    // =====================================================================

    @Test
    void walletPaymentMethodIsRejectedWithFriendlyMessage() {
        User buyer = newUser(Role.STUDENT);
        User seller = newUser(Role.STUDENT);
        credit(admin, buyer, 500_000);
        Product product = newProduct(seller, 200_000);

        for (String legacy : List.of("WALLET", "wallet", " Wallet ")) {
            BadRequestException ex = assertThrows(BadRequestException.class, () -> placeOrder(buyer, product, legacy), legacy);
            assertEquals(OrderService.WALLET_PAYMENT_REMOVED_MESSAGE, ex.getMessage(), legacy);
        }
        for (String invalid : List.of("BANK_TRANSFER", "ESCROW", "VNPAY")) {
            BadRequestException ex = assertThrows(BadRequestException.class, () -> placeOrder(buyer, product, invalid), invalid);
            assertEquals(OrderService.INVALID_PAYMENT_METHOD_MESSAGE, ex.getMessage(), invalid);
        }
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM order_requests WHERE product_id = ?", Long.class,
                product.getId()), "yêu cầu lỗi không tạo đơn");
        assertMoney(500_000, balance(buyer), "ví người mua không bị động tới");
        assertMoney(0, locked(buyer), "không tạm giữ gì của người mua");
        assertEquals(1, ledgerCount(buyer), "chỉ có bút toán admin nạp");

        // Bỏ trống / "CASH" (mọi kiểu chữ) = thanh toán trực tiếp
        for (String method : Arrays.asList(null, "", "  ", "CASH", "cash")) {
            OrderResponse order = placeOrder(newUser(Role.STUDENT), newProduct(seller, 200_000), method);
            assertEquals("CASH", order.getPaymentMethod(), "paymentMethod " + method);
            assertEquals("SELLER", order.getFeePayer());
            assertEquals("PENDING_PAYMENT", order.getPaymentStatus());
            assertEquals("Chờ thanh toán", order.getPaymentStatusLabel());
            assertEquals("CASH", jdbc.queryForObject("SELECT payment_method FROM order_requests WHERE id = ?",
                    String.class, order.getId()));
        }
    }

    // =====================================================================
    // Đơn thanh toán trực tiếp: người mua không cần ví, chỉ người bán trả phí sàn
    // =====================================================================

    @Test
    void buyerWithoutWalletOrdersAndCompletesWhileOnlySellerPaysTheFee() {
        User buyerNoWallet = newUser(Role.STUDENT);
        User buyerWithWallet = newUser(Role.STUDENT);
        User seller = newUser(Role.STUDENT);
        credit(admin, seller, 100_000);
        credit(admin, buyerWithWallet, 20_000);
        assertFalse(hasWallet(buyerNoWallet), "người mua chưa từng có ví");

        Product p1 = newProduct(seller, 200_000);
        OrderResponse o1 = placeOrder(buyerNoWallet, p1, null);
        long fee1 = o1.getPlatformFeeAmount().longValue();
        assertEquals(platformSettingService.calculate(BigDecimal.valueOf(200_000)).getPlatformFeeAmount().longValue(), fee1);
        assertTrue(fee1 > 0);
        assertMoney(200_000, o1.getFinalBuyerAmount(), "người mua trả đúng giá, không cộng phí");
        assertMoney(200_000 - fee1, o1.getFinalSellerAmount(), "người bán thực nhận = giá - phí");
        assertEquals("SELLER", o1.getFeePayer());

        orderService.acceptOrder(o1.getId(), seller.getEmail(), "Hẹn 5h chiều");
        BigDecimal platformBefore = platformBalance();
        OrderResponse done = orderService.completeOrder(o1.getId(), buyerNoWallet.getEmail());
        assertEquals("COMPLETED", done.getStatus());
        assertEquals("COMPLETED", done.getPaymentStatus());
        assertEquals("Đã thanh toán", done.getPaymentStatusLabel());
        assertMoney(100_000 - fee1, balance(seller), "người bán chỉ bị trừ phí sàn");
        assertMoney(0, locked(seller), "hết giữ phí");
        assertMoney(platformBefore.longValue() + fee1, platformBalance(), "ví sàn thu đúng phí");
        assertEquals("SOLD", productStatus(p1.getId()));
        Map<String, Object> tx = jdbc.queryForMap("SELECT transaction_amount, platform_fee_amount, seller_receive_amount "
                + "FROM transactions WHERE order_id = ?", o1.getId());
        assertMoney(200_000, (BigDecimal) tx.get("transaction_amount"), "giá trị giao dịch");
        assertMoney(fee1, (BigDecimal) tx.get("platform_fee_amount"), "doanh thu phí sàn");
        assertMoney(200_000 - fee1, (BigDecimal) tx.get("seller_receive_amount"), "người bán thực nhận");
        assertFalse(hasWallet(buyerNoWallet), "đặt mua / hoàn tất không tạo ví cho người mua");
        assertEquals(0, ledgerCount(buyerNoWallet), "không có bút toán nào của người mua");

        // Người mua có ví (số dư ít hơn giá đơn): ví vẫn nguyên vẹn
        Product p2 = newProduct(seller, 150_000);
        OrderResponse o2 = placeOrder(buyerWithWallet, p2, "CASH");
        long fee2 = o2.getPlatformFeeAmount().longValue();
        orderService.acceptOrder(o2.getId(), seller.getEmail(), null);
        orderService.completeOrder(o2.getId(), seller.getEmail());
        assertMoney(20_000, balance(buyerWithWallet), "ví người mua không đổi");
        assertMoney(0, locked(buyerWithWallet), "không tạm giữ gì của người mua");
        assertEquals(1, ledgerCount(buyerWithWallet), "chỉ có bút toán admin nạp");
        assertMoney(100_000 - fee1 - fee2, balance(seller), "người bán trả phí 2 đơn");
        assertLedgerConsistent(seller);
        assertLedgerConsistent(buyerWithWallet);
    }

    @Test
    void cashOrderHoldsFullFeeOnAcceptAndChargesExactFeeOnComplete() {
        User buyer = newUser(Role.STUDENT);
        User seller = newUser(Role.STUDENT);
        credit(admin, seller, 100_000);
        OrderResponse order = placeOrder(buyer, newProduct(seller, 200_000), "CASH");
        long fee = order.getPlatformFeeAmount().longValue();
        assertTrue(fee > 0);

        OrderResponse accepted = orderService.acceptOrder(order.getId(), seller.getEmail(), null);
        assertEquals("FEE_HELD", accepted.getPaymentStatus());
        assertEquals("Đã giữ phí sàn", accepted.getPaymentStatusLabel());
        assertMoney(100_000 - fee, balance(seller), "khả dụng sau giữ phí");
        assertMoney(fee, locked(seller), "phí đang giữ");
        assertMoney(-fee, ledgerSum(seller, order.getId(), "FEE_HOLD"), "bút toán giữ phí");
        assertMoney(0, platformNet(order.getId()), "mới giữ phí, sàn chưa thu");

        BigDecimal platformBefore = platformBalance();
        orderService.completeOrder(order.getId(), buyer.getEmail());
        assertEquals("COMPLETED", paymentStatus(order.getId()));
        assertMoney(100_000 - fee, balance(seller), "khả dụng không đổi khi thu từ khoản đã giữ");
        assertMoney(0, locked(seller), "hết giữ phí");
        assertEquals(1, ledgerCount(seller, order.getId(), "FEE_HOLD"));
        assertEquals(1, ledgerCount(seller, order.getId(), "PLATFORM_FEE"));
        assertEquals(0, ledgerCount(seller, order.getId(), "FEE_RELEASE"));
        assertMoney(fee, jdbc.queryForObject("SELECT platform_fee_amount FROM transactions WHERE order_id = ?",
                BigDecimal.class, order.getId()), "doanh thu");
        assertMoney(platformBefore.longValue() + fee, platformBalance(), "hoàn tất -> ví sàn cộng đúng phí");
        assertEquals(1, platformTxCount(order.getId(), "FEE_INCOME"));
        assertMoney(fee, platformNet(order.getId()), "ví sàn thu đúng phí của đơn");
        assertEquals(seller.getId(), jdbc.queryForObject(
                "SELECT user_id FROM platform_wallet_transactions WHERE order_id = ?", Long.class, order.getId()),
                "ghi nhận người bán bị thu phí");
        assertLedgerConsistent(seller);
    }

    @Test
    void acceptRequiresSellerToCoverTheFullFee() {
        User buyer = newUser(Role.STUDENT);
        User seller = newUser(Role.STUDENT);
        OrderResponse order = placeOrder(buyer, newProduct(seller, 200_000), "CASH");
        long fee = order.getPlatformFeeAmount().longValue();

        BadRequestException ex = assertThrows(BadRequestException.class,
                () -> orderService.acceptOrder(order.getId(), seller.getEmail(), null));
        assertTrue(ex.getMessage().contains("phí sàn"), ex.getMessage());
        assertTrue(ex.getMessage().contains("nạp thêm tiền vào ví"), ex.getMessage());
        assertEquals("PENDING", orderStatus(order.getId()));
        assertEquals("PENDING_PAYMENT", paymentStatus(order.getId()));
        assertThrows(BadRequestException.class,
                () -> orderService.adminUpdateStatus(order.getId(), OrderStatus.ACCEPTED, null, false, admin.getEmail()),
                "admin chấp nhận thay cũng phải giữ được phí");
        assertEquals("PENDING", orderStatus(order.getId()));
        assertFalse(hasWallet(seller), "lỗi thì không để lại ví / bút toán nào");

        credit(admin, seller, fee - 1);
        assertThrows(BadRequestException.class, () -> orderService.acceptOrder(order.getId(), seller.getEmail(), null),
                "thiếu 1đ vẫn không đủ");
        credit(admin, seller, 1);
        orderService.acceptOrder(order.getId(), seller.getEmail(), null);
        assertEquals("FEE_HELD", paymentStatus(order.getId()));
        assertMoney(0, balance(seller), "giữ đúng toàn bộ phí");
        assertMoney(fee, locked(seller), "phí đang giữ");
        assertLedgerConsistent(seller);
    }

    @Test
    void zeroFeeOrdersAreWaivedWithoutTouchingAnyWallet() {
        User buyer = newUser(Role.STUDENT);
        User seller = newUser(Role.STUDENT);

        // Tặng miễn phí: phí 0đ
        OrderResponse gift = placeOrder(buyer, newProduct(seller, 0), null);
        assertMoney(0, gift.getPlatformFeeAmount(), "đồ tặng không có phí");
        assertEquals("WAIVED", gift.getPaymentStatus());
        assertEquals("Miễn phí sàn", gift.getPaymentStatusLabel());
        orderService.acceptOrder(gift.getId(), seller.getEmail(), null);
        assertEquals("WAIVED", paymentStatus(gift.getId()), "không giữ gì");
        orderService.completeOrder(gift.getId(), buyer.getEmail());
        assertEquals("WAIVED", paymentStatus(gift.getId()));

        // Admin tắt thu phí: đơn có giá vẫn 0đ phí
        setSetting(admin, "fee_enabled", "false");
        try {
            FeeCalculationResponse preview = platformSettingService.calculate(BigDecimal.valueOf(300_000));
            assertMoney(0, preview.getPlatformFeeAmount(), "fee_enabled=false -> phí 0");
            assertMoney(300_000, preview.getSellerReceiveAmount(), "người bán nhận đủ");
            OrderResponse paid = placeOrder(buyer, newProduct(seller, 300_000), "CASH");
            assertMoney(0, paid.getPlatformFeeAmount(), "phí chốt lúc tạo đơn");
            assertEquals("WAIVED", paid.getPaymentStatus());
            orderService.acceptOrder(paid.getId(), seller.getEmail(), null);
            assertEquals("WAIVED", paymentStatus(paid.getId()));
            orderService.completeOrder(paid.getId(), seller.getEmail());
            assertEquals("WAIVED", paymentStatus(paid.getId()));
            assertMoney(300_000, jdbc.queryForObject("SELECT seller_receive_amount FROM transactions WHERE order_id = ?",
                    BigDecimal.class, paid.getId()), "người bán nhận đủ");
            assertEquals(0, platformTxCount(paid.getId(), "FEE_INCOME"));
        } finally {
            setSetting(admin, "fee_enabled", "true");
        }
        assertFalse(hasWallet(seller), "đơn 0đ phí không cần ví người bán");
        assertFalse(hasWallet(buyer), "người mua không cần ví");
    }

    @Test
    void legacyAcceptedOrderWithoutHeldFeeIsChargedDirectlyOrWaivedByAdmin() {
        User buyer = newUser(Role.STUDENT);
        User seller = newUser(Role.STUDENT);
        credit(admin, seller, 30_000);

        // Đơn được chấp nhận trước khi có cơ chế giữ phí (dữ liệu cũ): payment_status PENDING, không giữ gì
        Product p1 = newProduct(seller, 200_000);
        OrderResponse o1 = placeOrder(buyer, p1, "CASH");
        long fee = o1.getPlatformFeeAmount().longValue();
        markLegacyAccepted(o1.getId(), p1.getId());
        orderService.completeOrder(o1.getId(), buyer.getEmail());
        assertEquals("COMPLETED", paymentStatus(o1.getId()));
        assertMoney(30_000 - fee, balance(seller), "trừ thẳng phí từ số dư khả dụng");
        assertMoney(-fee, ledgerSum(seller, o1.getId(), "PLATFORM_FEE"), "bút toán phí sàn");
        assertMoney(fee, platformNet(o1.getId()), "ví sàn thu đúng phí");

        // Không đủ số dư: người dùng không hoàn tất được, admin hoàn tất kèm miễn phí sàn
        Product p2 = newProduct(seller, 900_000);
        OrderResponse o2 = placeOrder(newUser(Role.STUDENT), p2, "CASH");
        markLegacyAccepted(o2.getId(), p2.getId());
        BadRequestException ex = assertThrows(BadRequestException.class,
                () -> orderService.completeOrder(o2.getId(), seller.getEmail()));
        assertTrue(ex.getMessage().contains("miễn phí sàn"), ex.getMessage());
        assertEquals("ACCEPTED", orderStatus(o2.getId()));
        orderService.adminUpdateStatus(o2.getId(), OrderStatus.COMPLETED, "Đơn cũ chưa giữ phí", true, admin.getEmail());
        assertEquals("WAIVED", paymentStatus(o2.getId()));
        assertMoney(30_000 - fee, balance(seller), "miễn phí -> không trừ thêm");
        assertEquals(0, platformTxCount(o2.getId(), "FEE_INCOME"));
        assertLedgerConsistent(seller);
    }

    // =====================================================================
    // Hủy / từ chối sau khi chấp nhận: trả lại phí đã giữ đúng 1 lần
    // =====================================================================

    @Test
    void buyerCancelAfterAcceptReleasesHeldFeeExactlyOnce() {
        User buyer = newUser(Role.STUDENT);
        User seller = newUser(Role.STUDENT);
        credit(admin, seller, 60_000);
        Product product = newProduct(seller, 200_000);
        OrderResponse order = placeOrder(buyer, product, "CASH");
        long fee = order.getPlatformFeeAmount().longValue();
        orderService.acceptOrder(order.getId(), seller.getEmail(), null);

        OrderResponse cancelled = orderService.rejectOrCancelOrder(order.getId(), buyer.getEmail(), "Bận đột xuất");
        assertEquals("CANCELLED", cancelled.getStatus());
        assertEquals("FEE_RELEASED", cancelled.getPaymentStatus());
        assertEquals("Đã trả lại phí sàn", cancelled.getPaymentStatusLabel());
        assertMoney(60_000, balance(seller), "trả lại đủ phí");
        assertMoney(0, locked(seller), "hết giữ phí");
        assertThrows(BadRequestException.class,
                () -> orderService.rejectOrCancelOrder(order.getId(), buyer.getEmail(), "Hủy lần nữa"));
        assertThrows(BadRequestException.class,
                () -> orderService.rejectOrCancelOrder(order.getId(), seller.getEmail(), "Hủy lần nữa"));
        assertEquals(1, ledgerCount(seller, order.getId(), "FEE_RELEASE"), "trả phí đúng 1 lần");
        assertMoney(fee, ledgerSum(seller, order.getId(), "FEE_RELEASE"), "trả đúng số phí đã giữ");
        assertEquals(0, platformTxCount(order.getId(), "FEE_INCOME"), "đơn hủy: sàn không thu");
        assertEquals("APPROVED", productStatus(product.getId()), "mở bán lại");
        assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE user_id = ? AND reference_id = ? "
                + "AND message LIKE '%đã được trả lại vào ví người bán%'", Long.class, seller.getId(), order.getId()) >= 1,
                "người bán được báo phí đã trả lại");
        assertLedgerConsistent(seller);
    }

    @Test
    void sellerDeclineBeforeAndAfterAcceptReleasesOnlyWhatWasHeld() {
        User buyer1 = newUser(Role.STUDENT);
        User buyer2 = newUser(Role.STUDENT);
        User seller = newUser(Role.STUDENT);
        credit(admin, seller, 80_000);

        // Từ chối đơn đang chờ: chưa giữ gì nên không có bút toán
        OrderResponse pending = placeOrder(buyer1, newProduct(seller, 120_000), "CASH");
        OrderResponse declined = orderService.rejectOrCancelOrder(pending.getId(), seller.getEmail(), "Đã bán cho bạn khác");
        assertEquals("REJECTED", declined.getStatus());
        assertEquals("CANCELLED", declined.getPaymentStatus());
        assertEquals(0, ledgerCount(seller, pending.getId(), "FEE_RELEASE"));
        assertMoney(80_000, balance(seller), "không đổi");

        // Từ chối sau khi đã chấp nhận: trả lại phí đúng 1 lần
        Product product = newProduct(seller, 200_000);
        OrderResponse order = placeOrder(buyer2, product, "CASH");
        long fee = order.getPlatformFeeAmount().longValue();
        orderService.acceptOrder(order.getId(), seller.getEmail(), null);
        assertMoney(80_000 - fee, balance(seller), "đang giữ phí");
        OrderResponse rejected = orderService.rejectOrCancelOrder(order.getId(), seller.getEmail(), "Hàng bị hỏng");
        assertEquals("REJECTED", rejected.getStatus());
        assertEquals("FEE_RELEASED", rejected.getPaymentStatus());
        assertMoney(80_000, balance(seller), "trả lại phí");
        assertMoney(0, locked(seller), "hết giữ");
        assertThrows(BadRequestException.class,
                () -> orderService.rejectOrCancelOrder(order.getId(), seller.getEmail(), "Từ chối lần nữa"));
        assertEquals(1, ledgerCount(seller, order.getId(), "FEE_RELEASE"), "trả phí đúng 1 lần");
        assertEquals("APPROVED", productStatus(product.getId()));
        assertLedgerConsistent(seller);
    }

    @Test
    void adminCancelOrRejectAfterAcceptReleasesHeldFeeExactlyOnce() {
        User buyer = newUser(Role.STUDENT);
        User seller = newUser(Role.STUDENT);
        credit(admin, seller, 100_000);

        OrderResponse o1 = placeOrder(buyer, newProduct(seller, 200_000), "CASH");
        long fee1 = o1.getPlatformFeeAmount().longValue();
        orderService.acceptOrder(o1.getId(), seller.getEmail(), null);
        OrderResponse cancelled = orderService.adminUpdateStatus(o1.getId(), OrderStatus.CANCELLED, "Nghi gian lận", false,
                admin.getEmail());
        assertEquals("CANCELLED", cancelled.getStatus());
        assertEquals("FEE_RELEASED", cancelled.getPaymentStatus());
        assertThrows(BadRequestException.class,
                () -> orderService.adminUpdateStatus(o1.getId(), OrderStatus.CANCELLED, null, false, admin.getEmail()));
        assertThrows(BadRequestException.class,
                () -> orderService.adminUpdateStatus(o1.getId(), OrderStatus.REJECTED, null, false, admin.getEmail()));
        assertEquals(1, ledgerCount(seller, o1.getId(), "FEE_RELEASE"));
        assertMoney(fee1, ledgerSum(seller, o1.getId(), "FEE_RELEASE"), "trả đúng phí");
        assertEquals(admin.getId(), jdbc.queryForObject("SELECT actor_id FROM wallet_transactions WHERE user_id = ? "
                + "AND reference_id = ? AND type = 'FEE_RELEASE'", Long.class, seller.getId(), o1.getId()),
                "ghi nhận admin thao tác");

        // Đơn đang tranh chấp: admin từ chối -> cũng trả lại phí đúng 1 lần
        OrderResponse o2 = placeOrder(buyer, newProduct(seller, 150_000), "CASH");
        orderService.acceptOrder(o2.getId(), seller.getEmail(), null);
        orderService.disputeOrder(o2.getId(), buyer.getEmail(), "Người bán không đến");
        OrderResponse rejected = orderService.adminUpdateStatus(o2.getId(), OrderStatus.REJECTED, "Xử lý tranh chấp",
                false, admin.getEmail());
        assertEquals("FEE_RELEASED", rejected.getPaymentStatus());
        assertEquals(1, ledgerCount(seller, o2.getId(), "FEE_RELEASE"));

        assertMoney(100_000, balance(seller), "trả lại phí cả 2 đơn");
        assertMoney(0, locked(seller), "hết giữ");
        assertLedgerConsistent(seller);
    }

    @Test
    void concurrentCancellationsReleaseHeldFeeOnlyOnce() throws Exception {
        User buyer = newUser(Role.STUDENT);
        User seller = newUser(Role.STUDENT);
        credit(admin, seller, 50_000);
        OrderResponse order = placeOrder(buyer, newProduct(seller, 300_000), "CASH");
        orderService.acceptOrder(order.getId(), seller.getEmail(), null);

        List<Object> results = runConcurrently(List.<Callable<Object>>of(
                () -> orderService.rejectOrCancelOrder(order.getId(), buyer.getEmail(), "Người mua hủy"),
                () -> orderService.rejectOrCancelOrder(order.getId(), seller.getEmail(), "Người bán từ chối"),
                () -> orderService.adminUpdateStatus(order.getId(), OrderStatus.CANCELLED, "Admin hủy", false,
                        admin.getEmail()),
                () -> orderService.rejectOrCancelOrder(order.getId(), buyer.getEmail(), "Bấm 2 lần")));

        assertEquals(1, results.stream().filter(r -> r instanceof OrderResponse).count(), "chỉ 1 lần hủy: " + results);
        assertTrue(results.stream().filter(r -> !(r instanceof OrderResponse)).allMatch(r -> r instanceof BadRequestException),
                "các lần còn lại bị từ chối nghiệp vụ: " + results);
        assertEquals("FEE_RELEASED", paymentStatus(order.getId()));
        assertEquals(1, ledgerCount(seller, order.getId(), "FEE_RELEASE"), "trả phí đúng 1 lần");
        assertMoney(50_000, balance(seller), "số dư về như cũ");
        assertMoney(0, locked(seller), "hết giữ");
        assertLedgerConsistent(seller);
    }

    @Test
    void autoCancelJobOnlyCancelsStalePendingOrdersAndNeverTouchesHeldFees() {
        User buyer = newUser(Role.STUDENT);
        User seller = newUser(Role.STUDENT);
        credit(admin, seller, 100_000);
        OrderResponse stalePending = placeOrder(buyer, newProduct(seller, 100_000), "CASH");
        OrderResponse freshPending = placeOrder(buyer, newProduct(seller, 20_000), "CASH");
        Product dealProduct = newProduct(seller, 200_000);
        OrderResponse staleAccepted = placeOrder(buyer, dealProduct, "CASH");
        long fee = staleAccepted.getPlatformFeeAmount().longValue();
        orderService.acceptOrder(staleAccepted.getId(), seller.getEmail(), null);
        jdbc.update("UPDATE order_requests SET created_at = created_at - INTERVAL '100 hours' WHERE id IN (?, ?)",
                stalePending.getId(), staleAccepted.getId());

        assertTrue(maintenanceJobs.runAutoCancel() >= 1);
        assertEquals("CANCELLED", orderStatus(stalePending.getId()));
        assertEquals("CANCELLED", paymentStatus(stalePending.getId()), "chưa giữ gì nên không có tiền trả lại");
        assertEquals(0, ledgerCount(seller, stalePending.getId(), "FEE_RELEASE"));
        assertEquals("PENDING", orderStatus(freshPending.getId()), "đơn mới không bị hủy");
        assertEquals("ACCEPTED", orderStatus(staleAccepted.getId()), "job không đụng đơn đã chấp nhận");
        assertEquals("FEE_HELD", paymentStatus(staleAccepted.getId()));
        assertMoney(fee, locked(seller), "phí vẫn đang giữ");
        assertEquals(0, ledgerCount(seller, staleAccepted.getId(), "FEE_RELEASE"));

        maintenanceJobs.runAutoCancel();
        assertEquals(0, ledgerCount(seller, staleAccepted.getId(), "FEE_RELEASE"), "chạy lại job vẫn không đụng phí");

        orderService.rejectOrCancelOrder(staleAccepted.getId(), buyer.getEmail(), "Không đi được");
        assertEquals(1, ledgerCount(seller, staleAccepted.getId(), "FEE_RELEASE"), "hủy -> trả phí đúng 1 lần");
        assertMoney(100_000, balance(seller), "trả lại đủ");
        assertMoney(0, locked(seller), "hết giữ");
        assertLedgerConsistent(seller);
    }

    // =====================================================================
    // Cài đặt phí: luôn do người bán chịu
    // =====================================================================

    @Test
    void feeCalculationIgnoresLeftoverFeePayerSetting() {
        // DB chưa chạy v3 còn sót dòng fee_payer = BUYER: phải bị bỏ qua hoàn toàn
        jdbc.update("INSERT INTO platform_settings (setting_key, value, description) VALUES ('fee_payer', 'BUYER', 'cũ') "
                + "ON CONFLICT (setting_key) DO UPDATE SET value = 'BUYER'");
        platformSettingService.invalidateCache();
        try {
            User buyer = newUser(Role.STUDENT);
            User seller = newUser(Role.STUDENT);
            credit(admin, seller, 100_000);

            FeeCalculationResponse fee = platformSettingService.calculate(BigDecimal.valueOf(200_000));
            assertEquals("SELLER", fee.getFeePayer());
            assertMoney(200_000, fee.getBuyerPayAmount(), "người mua trả đúng giá");
            assertMoney(200_000 - fee.getPlatformFeeAmount().longValue(), fee.getSellerReceiveAmount(), "người bán nhận");
            assertTrue(platformSettingService.getAllSettings().stream().map(PlatformSettingDto::getKey)
                    .noneMatch(k -> k.equals("fee_payer") || k.equals("min_withdraw_amount")), "ẩn cài đặt đã bỏ");

            OrderResponse order = placeOrder(buyer, newProduct(seller, 200_000), "CASH");
            assertEquals("SELLER", order.getFeePayer());
            assertEquals("SELLER", jdbc.queryForObject("SELECT fee_payer FROM order_requests WHERE id = ?", String.class,
                    order.getId()));
            assertMoney(200_000, order.getFinalBuyerAmount(), "người mua trả đúng giá");
            orderService.acceptOrder(order.getId(), seller.getEmail(), null);
            assertMoney(fee.getPlatformFeeAmount().longValue(), locked(seller), "giữ toàn bộ phí của người bán");
            orderService.completeOrder(order.getId(), buyer.getEmail());
            assertMoney(100_000 - fee.getPlatformFeeAmount().longValue(), balance(seller), "người bán trả đủ phí");

            BadRequestException ex = assertThrows(BadRequestException.class,
                    () -> setSetting(admin, "fee_payer", "SELLER"));
            assertTrue(ex.getMessage().contains("người bán chịu"), ex.getMessage());
            BadRequestException ex2 = assertThrows(BadRequestException.class,
                    () -> setSetting(admin, " MIN_WITHDRAW_AMOUNT ", "50000"));
            assertTrue(ex2.getMessage().contains("không hỗ trợ rút tiền"), ex2.getMessage());
            assertLedgerConsistent(seller);
        } finally {
            jdbc.update("DELETE FROM platform_settings WHERE setting_key = 'fee_payer'");
            platformSettingService.invalidateCache();
        }
    }

    // =====================================================================
    // Tranh chấp & admin
    // =====================================================================

    @Test
    void disputedOrderCanOnlyBeResolvedByAdmin() {
        User buyer = newUser(Role.STUDENT);
        User seller = newUser(Role.STUDENT);
        credit(admin, seller, 100_000);
        OrderResponse order = placeOrder(buyer, newProduct(seller, 200_000), "CASH");
        orderService.acceptOrder(order.getId(), seller.getEmail(), null);
        orderService.disputeOrder(order.getId(), buyer.getEmail(), "Hàng không đúng mô tả");

        assertThrows(BadRequestException.class, () -> orderService.rejectOrCancelOrder(order.getId(), buyer.getEmail(), "x"));
        assertThrows(BadRequestException.class, () -> orderService.rejectOrCancelOrder(order.getId(), seller.getEmail(), "x"));
        assertThrows(BadRequestException.class, () -> orderService.completeOrder(order.getId(), buyer.getEmail()));

        OrderResponse resolved = orderService.adminUpdateStatus(order.getId(), OrderStatus.COMPLETED,
                "Hai bên đã thống nhất", true, admin.getEmail());
        assertEquals("COMPLETED", resolved.getStatus());
        assertEquals("WAIVED", resolved.getPaymentStatus());
        assertMoney(100_000, balance(seller), "miễn phí sàn -> trả lại phí đã giữ");
        assertMoney(0, locked(seller), "hết giữ");
        assertMoney(0, jdbc.queryForObject("SELECT platform_fee_amount FROM transactions WHERE order_id = ?",
                BigDecimal.class, order.getId()), "không ghi doanh thu");
        assertEquals(0, platformTxCount(order.getId(), "FEE_INCOME"), "miễn phí -> ví sàn không thu");
        assertEquals(0, ledgerCount(seller, "PLATFORM_FEE"));
        assertEquals(1, ledgerCount(seller, order.getId(), "FEE_RELEASE"));
        assertLedgerConsistent(seller);
    }

    @Test
    void adminTransitionsFollowTheStateMachine() {
        User buyer = newUser(Role.STUDENT);
        User seller = newUser(Role.STUDENT);
        credit(admin, seller, 100_000);

        OrderResponse o1 = placeOrder(buyer, newProduct(seller, 100_000), "CASH");
        assertThrows(BadRequestException.class,
                () -> orderService.adminUpdateStatus(o1.getId(), OrderStatus.COMPLETED, null, false, admin.getEmail()),
                "PENDING không nhảy thẳng sang COMPLETED");
        orderService.adminUpdateStatus(o1.getId(), OrderStatus.CANCELLED, "Nghi gian lận", false, admin.getEmail());
        assertEquals("CANCELLED", paymentStatus(o1.getId()), "đơn chờ duyệt chưa giữ gì");
        assertThrows(BadRequestException.class,
                () -> orderService.adminUpdateStatus(o1.getId(), OrderStatus.ACCEPTED, null, false, admin.getEmail()),
                "đơn đã hủy không mở lại được");
        assertEquals(0, ledgerCount(seller, o1.getId(), "FEE_HOLD"));

        // Admin chấp nhận thay -> giữ phí; tranh chấp -> mở lại -> hoàn tất: thu phí đúng 1 lần
        OrderResponse o2 = placeOrder(buyer, newProduct(seller, 200_000), "CASH");
        long fee = o2.getPlatformFeeAmount().longValue();
        orderService.adminUpdateStatus(o2.getId(), OrderStatus.ACCEPTED, null, false, admin.getEmail());
        assertEquals("FEE_HELD", paymentStatus(o2.getId()));
        orderService.adminUpdateStatus(o2.getId(), OrderStatus.DISPUTED, "Cần xác minh", false, admin.getEmail());
        orderService.adminUpdateStatus(o2.getId(), OrderStatus.ACCEPTED, "Đã xác minh", false, admin.getEmail());
        assertEquals("FEE_HELD", paymentStatus(o2.getId()), "phí vẫn đang giữ");
        assertEquals(1, ledgerCount(seller, o2.getId(), "FEE_HOLD"), "không giữ phí 2 lần");
        orderService.adminUpdateStatus(o2.getId(), OrderStatus.COMPLETED, null, false, admin.getEmail());
        assertEquals("COMPLETED", paymentStatus(o2.getId()));
        assertMoney(100_000 - fee, balance(seller), "thu đúng phí");
        assertMoney(fee, platformNet(o2.getId()), "ví sàn thu đúng phí");
        assertLedgerConsistent(seller);
    }

    @Test
    void concurrentCompletionSettlesOnlyOnce() throws Exception {
        User buyer = newUser(Role.STUDENT);
        User seller = newUser(Role.STUDENT);
        credit(admin, seller, 100_000);
        OrderResponse order = placeOrder(buyer, newProduct(seller, 300_000), "CASH");
        long fee = order.getPlatformFeeAmount().longValue();
        orderService.acceptOrder(order.getId(), seller.getEmail(), null);

        List<Object> results = runConcurrently(List.<Callable<Object>>of(
                () -> orderService.completeOrder(order.getId(), buyer.getEmail()),
                () -> orderService.completeOrder(order.getId(), seller.getEmail()),
                () -> orderService.completeOrder(order.getId(), buyer.getEmail())));

        assertEquals(1, results.stream().filter(r -> r instanceof OrderResponse).count(), "chỉ 1 lần hoàn tất: " + results);
        assertMoney(100_000 - fee, balance(seller), "người bán bị thu phí đúng 1 lần");
        assertMoney(0, locked(seller), "hết giữ");
        assertEquals(1, ledgerCount(seller, order.getId(), "PLATFORM_FEE"));
        assertEquals(1, platformTxCount(order.getId(), "FEE_INCOME"), "ví sàn chỉ thu phí 1 lần");
        assertMoney(fee, platformNet(order.getId()), "doanh thu sàn của đơn");
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE order_id = ?", Long.class, order.getId()));
        assertLedgerConsistent(seller);
    }

    // =====================================================================
    // Admin nạp / trừ tiền ví
    // =====================================================================

    @Test
    void adminAdjustIsAuditedAndIdempotent() throws Exception {
        User user = newUser(Role.STUDENT);
        String requestId = UUID.randomUUID().toString();

        List<Object> results = runConcurrently(List.<Callable<Object>>of(
                () -> walletService.adjustBalance(user.getId(), adjust("CREDIT", 70_000, "Hoàn tiền sự cố", requestId), admin.getEmail()),
                () -> walletService.adjustBalance(user.getId(), adjust("CREDIT", 70_000, "Hoàn tiền sự cố", requestId), admin.getEmail()),
                () -> walletService.adjustBalance(user.getId(), adjust("CREDIT", 70_000, "Hoàn tiền sự cố", requestId), admin.getEmail())));
        assertTrue(results.stream().allMatch(r -> r instanceof WalletTransactionResponse), "gửi lại trả cùng kết quả: " + results);
        assertEquals(1, results.stream().map(r -> ((WalletTransactionResponse) r).getId()).distinct().count());
        assertMoney(70_000, balance(user), "chỉ cộng 1 lần");

        WalletTransactionResponse tx = (WalletTransactionResponse) results.get(0);
        assertEquals("ADMIN_CREDIT", tx.getType());
        assertEquals("Admin nạp tiền", tx.getTypeLabel());
        assertEquals(admin.getFullName(), tx.getActorName(), "ghi người thực hiện");
        assertTrue(tx.getDescription().contains("Hoàn tiền sự cố"));
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM notifications WHERE user_id = ? AND type = 'WALLET_ADMIN_CREDIT'", Long.class, user.getId()),
                "chủ ví nhận thông báo");

        assertThrows(BadRequestException.class, () -> walletService.adjustBalance(user.getId(),
                adjust("DEBIT", 80_000, "Thu hồi khoản nạp nhầm", null), admin.getEmail()), "không trừ quá số dư");
        assertThrows(BadRequestException.class, () -> walletService.adjustBalance(user.getId(),
                adjust("DEBIT", 10_000, "abc", null), admin.getEmail()), "lý do quá ngắn");
        assertThrows(BadRequestException.class, () -> walletService.adjustBalance(user.getId(),
                adjust("DEBIT", 10_000, "Thu hồi khoản nạp nhầm", requestId), admin.getEmail()), "requestId đã dùng cho thao tác khác");

        WalletTransactionResponse debit = walletService.adjustBalance(user.getId(),
                adjust("DEBIT", 20_000, "Thu hồi khoản nạp nhầm", null), admin.getEmail());
        assertEquals("Admin trừ tiền", debit.getTypeLabel());
        assertMoney(50_000, balance(user), "sau khi trừ");
        assertLedgerConsistent(user);

        assertEquals(0, walletService.getWalletDetail(user.getId()).getLockedBalance().signum());
        assertTrue(walletService.getWalletDetail(user.getId()).getLockedConsistent());
    }

    // =====================================================================
    // Trạng thái tin đăng & job định kỳ
    // =====================================================================

    @Test
    void listingWithActiveDealCannotChangeStatus() {
        User buyer = newUser(Role.STUDENT);
        User seller = newUser(Role.STUDENT);
        credit(admin, seller, 100_000);
        Product product = newProduct(seller, 120_000);
        OrderResponse order = placeOrder(buyer, product, "CASH");
        long fee = order.getPlatformFeeAmount().longValue();
        orderService.acceptOrder(order.getId(), seller.getEmail(), null);

        assertThrows(BadRequestException.class,
                () -> productService.updateProductStatus(product.getId(), ProductStatus.SOLD, seller.getEmail()),
                "không tự đánh dấu đã bán để né phí sàn");
        assertThrows(BadRequestException.class,
                () -> adminService.rejectProduct(product.getId(), "Vi phạm quy định đăng tin", admin.getEmail()),
                "admin gỡ tin cũng phải xử lý đơn trước");
        assertMoney(fee, locked(seller), "phí vẫn đang giữ");
        assertTrue(walletService.getWalletDetail(seller.getId()).getLockedConsistent(), "khớp phí đang giữ của đơn");
        assertMoney(fee, walletService.getWalletDetail(seller.getId()).getFeeHeld(), "feeHeld");
    }

    @Test
    void markingSoldOrRemovingListingClosesPendingOrdersWithoutMovingMoney() {
        User buyer = newUser(Role.STUDENT);
        User seller = newUser(Role.STUDENT);
        credit(admin, seller, 100_000);

        Product p1 = newProduct(seller, 100_000);
        OrderResponse o1 = placeOrder(buyer, p1, "CASH");
        productService.updateProductStatus(p1.getId(), ProductStatus.SOLD, seller.getEmail());
        assertEquals("REJECTED", orderStatus(o1.getId()));
        assertEquals("CANCELLED", paymentStatus(o1.getId()));

        Product p2 = newProduct(seller, 100_000);
        OrderResponse o2 = placeOrder(buyer, p2, "CASH");
        adminService.rejectProduct(p2.getId(), "Tin đăng vi phạm quy định", admin.getEmail());
        assertEquals("REJECTED", orderStatus(o2.getId()));
        assertEquals("CANCELLED", paymentStatus(o2.getId()));

        assertMoney(100_000, balance(seller), "không đụng tiền người bán");
        assertEquals(1, ledgerCount(seller), "chỉ có bút toán admin nạp");
        assertFalse(hasWallet(buyer), "người mua không cần ví");
        assertLedgerConsistent(seller);
    }

    @Test
    void walletOverviewAndSearchWork() {
        User user = newUser(Role.STUDENT);
        credit(admin, user, 12_345);
        var page = walletService.searchWallets(user.getEmail(), 0, 10);
        assertEquals(1, page.getContent().size());
        assertMoney(12_345, page.getContent().get(0).getBalance(), "số dư trong danh sách");
        assertNotNull(page.getMeta());
        assertTrue(((Number) page.getMeta().get("walletCount")).longValue() >= 1);
        assertEquals(Boolean.TRUE, page.getMeta().get("reconciled"));
        assertFalse(page.getMeta().containsKey("pendingWithdrawals"), "không còn rút tiền");
        assertEquals(1, walletService.getUserTransactions(user.getId(), 0, 20).getContent().size());
    }

    @Test
    void reconciliationDetectsMoneyChangedOutsideTheLedger() {
        assertEquals(Boolean.TRUE, walletService.getWalletOverview().get("reconciled"));

        jdbc.update("UPDATE platform_wallet SET balance = balance + 1000 WHERE id = 1");
        try {
            assertEquals(Boolean.FALSE, walletService.getWalletOverview().get("reconciled"),
                    "sửa tay số dư ví sàn phải bị phát hiện");
        } finally {
            jdbc.update("UPDATE platform_wallet SET balance = balance - 1000 WHERE id = 1");
        }

        User user = newUser(Role.STUDENT);
        credit(admin, user, 5_000);
        jdbc.update("UPDATE wallets SET balance = balance + 7 WHERE user_id = ?", user.getId());
        try {
            assertEquals(Boolean.FALSE, walletService.getWalletOverview().get("reconciled"),
                    "sửa tay ví người dùng phải bị phát hiện");
        } finally {
            jdbc.update("UPDATE wallets SET balance = balance - 7 WHERE user_id = ?", user.getId());
        }
        assertEquals(Boolean.TRUE, walletService.getWalletOverview().get("reconciled"));
    }

    @Test
    void platformWalletCollectsSellerFeesOnly() {
        User buyer = newUser(Role.STUDENT);
        User seller1 = newUser(Role.STUDENT);
        User seller2 = newUser(Role.STUDENT);
        credit(admin, seller1, 100_000);
        credit(admin, seller2, 100_000);
        PlatformWalletResponse before = walletService.getPlatformWallet();

        OrderResponse first = placeOrder(buyer, newProduct(seller1, 300_000), "CASH");
        orderService.acceptOrder(first.getId(), seller1.getEmail(), null);
        orderService.completeOrder(first.getId(), buyer.getEmail());

        OrderResponse second = placeOrder(buyer, newProduct(seller2, 150_000), null);
        orderService.acceptOrder(second.getId(), seller2.getEmail(), null);
        orderService.completeOrder(second.getId(), seller2.getEmail());

        long fee1 = first.getPlatformFeeAmount().longValue();
        long fee2 = second.getPlatformFeeAmount().longValue();
        PlatformWalletResponse after = walletService.getPlatformWallet();
        assertMoney(before.getBalance().longValue() + fee1 + fee2, after.getBalance(), "số dư ví sàn");
        assertMoney(before.getTotalIncome().longValue() + fee1 + fee2, after.getTotalIncome(), "tổng thu");
        assertEquals(before.getIncomeCount() + 2, after.getIncomeCount());

        List<PlatformTransactionResponse> history = walletService.getPlatformTransactions(0, 2).getContent();
        assertEquals(2, history.size());
        PlatformTransactionResponse latest = history.get(0);
        assertEquals("FEE_INCOME", latest.getType());
        assertEquals("Thu phí sàn", latest.getTypeLabel());
        assertEquals(second.getOrderCode(), latest.getOrderCode());
        assertEquals(seller2.getId(), latest.getUserId());
        assertMoney(fee2, latest.getAmount(), "dòng mới nhất");
        assertEquals(0, latest.getBalanceAfter().compareTo(latest.getBalanceBefore().add(latest.getAmount())));
        assertEquals(first.getOrderCode(), history.get(1).getOrderCode());
        assertEquals(seller1.getId(), history.get(1).getUserId());
        assertFalse(hasWallet(buyer), "người mua không cần ví");

        Map<String, Object> overview = walletService.getWalletOverview();
        assertEquals(Boolean.TRUE, overview.get("reconciled"), "bảo toàn tiền: " + overview);
        assertMoney(after.getBalance().longValue(), (BigDecimal) overview.get("platformBalance"), "overview");
    }

    // =====================================================================
    // Hỗ trợ
    // =====================================================================

    private DepositResponse createDeposit(User user, long amount) {
        DepositCreateRequest r = new DepositCreateRequest();
        r.setAmount(BigDecimal.valueOf(amount));
        return walletService.createDeposit(r, user.getEmail());
    }

    private String depositStatus(Long id) {
        return jdbc.queryForObject("SELECT status FROM wallet_deposit_requests WHERE id = ?", String.class, id);
    }

    /** Giả lập đơn đã chấp nhận từ trước khi có cơ chế giữ phí sàn (không có bút toán FEE_HOLD). */
    private void markLegacyAccepted(Long orderId, Long productId) {
        jdbc.update("UPDATE order_requests SET status = 'ACCEPTED', payment_status = 'PENDING' WHERE id = ?", orderId);
        jdbc.update("UPDATE products SET status = 'IN_TRANSACTION' WHERE id = ?", productId);
    }

    private static VietQrWebhookPayload webhook(String content, long amount, String ref, String type) {
        VietQrWebhookPayload p = new VietQrWebhookPayload();
        p.setContent(content);
        p.setTransferAmount(BigDecimal.valueOf(amount));
        p.setReferenceCode(ref);
        p.setTransferType(type);
        return p;
    }

    private static WalletAdjustRequest adjust(String direction, long amount, String reason, String requestId) {
        WalletAdjustRequest r = new WalletAdjustRequest();
        r.setDirection(direction);
        r.setAmount(BigDecimal.valueOf(amount));
        r.setReason(reason);
        r.setRequestId(requestId);
        return r;
    }

    private Object createListing(User seller, long price, boolean free) {
        ProductRequest r = new ProductRequest();
        r.setTitle("Tin đăng kiểm tra " + UUID.randomUUID().toString().substring(0, 6));
        r.setDescription("Mô tả");
        r.setPrice(BigDecimal.valueOf(price));
        r.setIsFree(free);
        r.setCondition(ProductCondition.GOOD_85);
        r.setPickupSpot("Sảnh tòa nhà, gần thang máy"); // địa điểm giao dịch cụ thể: văn bản tự do, không bắt buộc
        r.setCategoryId(category().getId());
        Province province = province();
        r.setProvinceId(province.getId());
        r.setWardId(ward(province).getId());
        r.setImageUrls(List.of("https://example.com/p.jpg"));
        return productService.createProduct(r, seller.getEmail());
    }
}
