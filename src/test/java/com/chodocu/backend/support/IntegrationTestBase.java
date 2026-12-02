package com.chodocu.backend.support;

import com.chodocu.backend.dto.order.OrderCreateRequest;
import com.chodocu.backend.dto.order.OrderResponse;
import com.chodocu.backend.dto.wallet.WalletAdjustRequest;
import com.chodocu.backend.entity.Category;
import com.chodocu.backend.entity.Product;
import com.chodocu.backend.entity.Province;
import com.chodocu.backend.entity.User;
import com.chodocu.backend.entity.Ward;
import com.chodocu.backend.enums.ProductCondition;
import com.chodocu.backend.enums.ProductStatus;
import com.chodocu.backend.enums.Role;
import com.chodocu.backend.repository.CategoryRepository;
import com.chodocu.backend.repository.ProductRepository;
import com.chodocu.backend.repository.ProvinceRepository;
import com.chodocu.backend.repository.UserRepository;
import com.chodocu.backend.repository.WalletRepository;
import com.chodocu.backend.repository.WardRepository;
import com.chodocu.backend.service.OrderService;
import com.chodocu.backend.service.PlatformSettingService;
import com.chodocu.backend.service.WalletService;
import com.chodocu.backend.util.DisplayFormat;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Nền chung cho test tích hợp: Spring context đầy đủ + Postgres nhúng (không bao giờ chạm DB thật).
 * Mỗi test tự tạo người dùng / tin đăng riêng nên các test độc lập dù dùng chung 1 database.
 * Người dùng / tin đăng có khu vực (Tỉnh / Thành phố -> Phường / Xã) lấy từ danh mục đã nạp bởi location_migration.sql.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(EmbeddedPostgresConfig.class)
public abstract class IntegrationTestBase {

    static {
        // Giống ChodocuBackendApplication.main: mọi LocalDateTime.now() là giờ UTC
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
    }

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired protected WalletService walletService;
    @Autowired protected OrderService orderService;
    @Autowired protected PlatformSettingService platformSettingService;
    @Autowired protected UserRepository userRepository;
    @Autowired protected ProvinceRepository provinceRepository;
    @Autowired protected WardRepository wardRepository;
    @Autowired protected CategoryRepository categoryRepository;
    @Autowired protected ProductRepository productRepository;
    @Autowired protected WalletRepository walletRepository;
    @Autowired protected JdbcTemplate jdbc;

    // ---------------------------------------------------------------- dữ liệu

    /** Tỉnh / Thành phố mặc định của dữ liệu test (tìm theo TÊN trong danh mục đã nạp, không phụ thuộc mã tỉnh). */
    protected static final String DEFAULT_PROVINCE_NAME = "Hà Nội";

    /** Địa điểm hẹn gặp mặc định khi đặt mua: văn bản tự do do người mua nhập. */
    protected static final String MEETUP_PLACE = "Quán cà phê đầu ngõ, 25 Nguyễn Trãi";

    protected User newUser(Role role) {
        Province province = province();
        return newUser(role, province, ward(province));
    }

    /** Người dùng ở khu vực chỉ định; truyền null cả hai để tạo tài khoản cũ chưa có khu vực. */
    protected User newUser(Role role, Province province, Ward ward) {
        int n = SEQ.incrementAndGet();
        return userRepository.save(User.builder()
                .email("it" + n + "-" + UUID.randomUUID().toString().substring(0, 8) + "@test.local")
                .password("$2a$10$abcdefghijklmnopqrstuuJ0Wq2CVcA0tP6R8cM2D1u8m0VxzS4ZK")
                .fullName("Người test " + n)
                .phone("09" + String.format("%08d", n))
                .role(role)
                .province(province)
                .ward(ward)
                .build());
    }

    /** Tỉnh / Thành phố theo tên trong danh mục khu vực đã nạp (vd "Hà Nội", "TP. Hồ Chí Minh"). */
    protected Province province(String name) {
        return provinceRepository.findAll().stream()
                .filter(p -> name.equals(p.getName()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Thiếu tỉnh / thành phố \"" + name + "\" trong danh mục khu vực"));
    }

    protected Province province() {
        return province(DEFAULT_PROVINCE_NAME);
    }

    /** Phường / xã thứ index (theo mã tăng dần) của tỉnh: luôn thuộc đúng tỉnh đó. */
    protected Ward ward(Province province, int index) {
        List<Ward> wards = wardRepository.findByProvinceId(province.getId()).stream()
                .sorted(Comparator.comparing(Ward::getId))
                .toList();
        if (index >= wards.size()) {
            throw new IllegalStateException("Tỉnh " + province.getName() + " chỉ có " + wards.size() + " phường / xã");
        }
        return wards.get(index);
    }

    protected Ward ward(Province province) {
        return ward(province, 0);
    }

    protected Ward ward() {
        return ward(province());
    }

    protected Category category() {
        return categoryRepository.findAll().get(0);
    }

    /** Tin đang mở bán ở khu vực mặc định, tạo thẳng qua repository (không qua điều kiện số dư đăng bài). */
    protected Product newProduct(User seller, long price) {
        Province province = province();
        return newProduct(seller, price, province, ward(province));
    }

    /** Tin đang mở bán ở khu vực chỉ định; truyền null cả hai để tạo tin cũ chưa có khu vực. */
    protected Product newProduct(User seller, long price, Province province, Ward ward) {
        return productRepository.save(Product.builder()
                .title("Sản phẩm test " + SEQ.incrementAndGet())
                .price(BigDecimal.valueOf(price))
                .isFree(price == 0)
                .itemCondition(ProductCondition.GOOD_85)
                .pickupSpot("Sảnh tòa nhà, gần thang máy")
                .status(ProductStatus.APPROVED)
                .category(category())
                .province(province)
                .ward(ward)
                .seller(seller)
                .imageUrls(new ArrayList<>(List.of("https://example.com/test.jpg")))
                .build());
    }

    /**
     * Tin đang mở bán có TIÊU ĐỀ chỉ định (thường chứa 1 mã ngẫu nhiên) để tìm lại đúng tin của test bằng từ khóa
     * trong DB dùng chung; khu vực chỉ định, truyền null cả hai để tạo tin cũ chưa có khu vực.
     */
    protected Product newListing(User seller, String title, Province province, Ward ward) {
        Product product = newProduct(seller, 120_000, province, ward);
        jdbc.update("UPDATE products SET title = ? WHERE id = ?", title, product.getId());
        product.setTitle(title);
        return product;
    }

    /** Giờ hẹn hợp lệ: ngày mai theo giờ Việt Nam, đúng định dạng app gửi ("2026-11-20T17:30"). */
    protected static String meetupTime() {
        return DisplayFormat.nowInVietnam().plusDays(1).withSecond(0).withNano(0)
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"));
    }

    protected OrderResponse placeOrder(User buyer, Product product, String paymentMethod) {
        OrderCreateRequest r = new OrderCreateRequest();
        r.setProductId(product.getId());
        r.setOfferedPrice(product.getPrice());
        r.setMeetupLocation(MEETUP_PLACE);
        r.setMeetupTime(meetupTime());
        r.setPaymentMethod(paymentMethod);
        return orderService.createOrderRequest(r, buyer.getEmail());
    }

    /** Admin nạp tiền vào ví (đi qua đúng luồng nghiệp vụ có sổ cái). */
    protected void credit(User admin, User user, long amount) {
        WalletAdjustRequest r = new WalletAdjustRequest();
        r.setDirection("CREDIT");
        r.setAmount(BigDecimal.valueOf(amount));
        r.setReason("Nạp tiền test tích hợp");
        r.setRequestId(UUID.randomUUID().toString());
        walletService.adjustBalance(user.getId(), r, admin.getEmail());
    }

    protected void setSetting(User admin, String key, String value) {
        platformSettingService.updateSetting(key, value, admin.getEmail());
    }

    // ---------------------------------------------------------------- đọc / kiểm tra

    protected BigDecimal balance(User u) {
        return walletRepository.findByUserId(u.getId()).map(w -> w.getBalance()).orElse(BigDecimal.ZERO);
    }

    protected BigDecimal locked(User u) {
        return walletRepository.findByUserId(u.getId()).map(w -> w.getLockedBalance()).orElse(BigDecimal.ZERO);
    }

    protected static void assertMoney(long expected, BigDecimal actual, String what) {
        assertEquals(0, BigDecimal.valueOf(expected).compareTo(actual == null ? BigDecimal.ZERO : actual),
                what + ": mong đợi " + expected + " nhưng là " + actual);
    }

    protected String paymentStatus(Long orderId) {
        return jdbc.queryForObject("SELECT payment_status FROM order_requests WHERE id = ?", String.class, orderId);
    }

    protected String orderStatus(Long orderId) {
        return jdbc.queryForObject("SELECT status FROM order_requests WHERE id = ?", String.class, orderId);
    }

    protected String productStatus(Long productId) {
        return jdbc.queryForObject("SELECT status FROM products WHERE id = ?", String.class, productId);
    }

    protected long ledgerCount(User u, String type) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM wallet_transactions WHERE user_id = ? AND type = ?",
                Long.class, u.getId(), type);
        return n == null ? 0 : n;
    }

    /** Tổng amount các bút toán 1 loại của 1 ví trong 1 đơn. */
    protected BigDecimal ledgerSum(User u, Long orderId, String type) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM wallet_transactions "
                + "WHERE user_id = ? AND reference_type = 'ORDER' AND reference_id = ? AND type = ?",
                BigDecimal.class, u.getId(), orderId, type);
    }

    /** Số bút toán 1 loại của 1 ví trong 1 đơn. */
    protected long ledgerCount(User u, Long orderId, String type) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM wallet_transactions "
                + "WHERE user_id = ? AND reference_type = 'ORDER' AND reference_id = ? AND type = ?",
                Long.class, u.getId(), orderId, type);
        return n == null ? 0 : n;
    }

    /** Tổng số bút toán của 1 ví (mọi loại). */
    protected long ledgerCount(User u) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM wallet_transactions WHERE user_id = ?", Long.class, u.getId());
        return n == null ? 0 : n;
    }

    /** Tài khoản đã có dòng ví chưa (người mua không cần ví). */
    protected boolean hasWallet(User u) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM wallets WHERE user_id = ?", Long.class, u.getId());
        return n != null && n > 0;
    }

    // ---------------------------------------------------------------- ví doanh thu sàn

    protected BigDecimal platformBalance() {
        return jdbc.queryForObject("SELECT balance FROM platform_wallet WHERE id = 1", BigDecimal.class);
    }

    /** Tổng phí sàn ví sàn đã thu của 1 đơn. */
    protected BigDecimal platformNet(Long orderId) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM platform_wallet_transactions WHERE order_id = ?",
                BigDecimal.class, orderId);
    }

    protected long platformTxCount(Long orderId, String type) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM platform_wallet_transactions WHERE order_id = ? AND type = ?",
                Long.class, orderId, type);
        return n == null ? 0 : n;
    }

    /**
     * Chạy sau MỌI test tích hợp:
     * - sổ cái ví sàn liền mạch, số dư ví sàn = tổng sổ cái;
     * - bảo toàn tiền toàn hệ thống: tiền vào (nạp + admin cộng) - tiền ra (admin trừ)
     *   = tổng ví người dùng (khả dụng + phí đang giữ) + ví sàn.
     */
    @AfterEach
    protected void moneyIsConservedAcrossTheWholeSystem() {
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT p.balance AS balance,
                       COALESCE((SELECT SUM(t.amount) FROM platform_wallet_transactions t), 0) AS sum_amount,
                       (SELECT COUNT(*) FROM platform_wallet_transactions t
                         WHERE t.balance_after <> t.balance_before + t.amount OR t.balance_after < 0) AS bad_rows,
                       (SELECT COUNT(*) FROM (
                            SELECT t.balance_before, LAG(t.balance_after) OVER (ORDER BY t.id) AS prev_balance
                            FROM platform_wallet_transactions t) x
                         WHERE x.prev_balance IS NOT NULL AND x.prev_balance <> x.balance_before) AS broken_chain
                FROM platform_wallet p WHERE p.id = 1
                """);
        assertEquals(0, ((BigDecimal) row.get("balance")).compareTo((BigDecimal) row.get("sum_amount")),
                "ví sàn: số dư khác tổng sổ cái " + row);
        assertEquals(0L, ((Number) row.get("bad_rows")).longValue(), "ví sàn: có dòng sổ cái sai " + row);
        assertEquals(0L, ((Number) row.get("broken_chain")).longValue(), "ví sàn: sổ cái không liền mạch " + row);

        Map<String, Object> overview = walletService.getWalletOverview();
        assertEquals(Boolean.TRUE, overview.get("reconciled"), "bảo toàn tiền toàn hệ thống: " + overview);
        assertEquals(0, platformBalance().compareTo((BigDecimal) overview.get("platformBalance")),
                "overview.platformBalance: " + overview);
    }

    /**
     * Chạy sau MỌI test tích hợp: phường / xã đã lưu của người dùng và tin đăng luôn thuộc đúng tỉnh đã lưu cùng nó
     * (dòng cũ chưa có khu vực để NULL thì không vi phạm).
     */
    @AfterEach
    protected void locationPairsStayConsistent() {
        for (String table : List.of("users", "products")) {
            Long broken = jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " t JOIN wards w ON w.id = t.ward_id "
                    + "WHERE t.province_id IS DISTINCT FROM w.province_id", Long.class);
            assertEquals(0L, broken, table + ": có dòng lưu phường / xã không thuộc tỉnh đã lưu");
        }
    }

    /**
     * Bất biến sổ cái của 1 ví (mọi thay đổi đều đi qua sổ cái):
     * - số dư khả dụng = tổng amount; số dư bị giữ = tổng (locked_after - locked_before);
     * - mỗi dòng: after = before + delta; các dòng nối tiếp nhau liền mạch theo id.
     */
    protected void assertLedgerConsistent(User u) {
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT COALESCE(w.balance, 0) AS balance,
                       COALESCE(w.locked_balance, 0) AS locked,
                       COALESCE((SELECT SUM(t.amount) FROM wallet_transactions t WHERE t.user_id = u.id), 0) AS sum_amount,
                       COALESCE((SELECT SUM(t.locked_after - t.locked_before) FROM wallet_transactions t
                                 WHERE t.user_id = u.id), 0) AS sum_locked,
                       (SELECT COUNT(*) FROM wallet_transactions t WHERE t.user_id = u.id
                          AND (t.balance_after <> t.balance_before + t.amount
                               OR t.locked_before IS NULL OR t.locked_after IS NULL
                               OR t.balance_after < 0 OR t.locked_after < 0)) AS bad_rows,
                       (SELECT COUNT(*) FROM (
                            SELECT t.balance_before, t.locked_before,
                                   LAG(t.balance_after) OVER (ORDER BY t.id) AS prev_balance,
                                   LAG(t.locked_after) OVER (ORDER BY t.id) AS prev_locked
                            FROM wallet_transactions t WHERE t.user_id = u.id) x
                         WHERE x.prev_balance IS NOT NULL
                           AND (x.prev_balance <> x.balance_before OR x.prev_locked <> x.locked_before)) AS broken_chain
                FROM users u LEFT JOIN wallets w ON w.user_id = u.id
                WHERE u.id = ?
                """, u.getId());
        String who = "ví user #" + u.getId();
        assertEquals(0, ((BigDecimal) row.get("balance")).compareTo((BigDecimal) row.get("sum_amount")),
                who + ": balance khác tổng sổ cái " + row);
        assertEquals(0, ((BigDecimal) row.get("locked")).compareTo((BigDecimal) row.get("sum_locked")),
                who + ": locked_balance khác tổng sổ cái " + row);
        assertEquals(0L, ((Number) row.get("bad_rows")).longValue(), who + ": có dòng sổ cái sai " + row);
        assertEquals(0L, ((Number) row.get("broken_chain")).longValue(), who + ": sổ cái không liền mạch " + row);
    }

    // ---------------------------------------------------------------- chạy song song

    /** Chạy các tác vụ cùng lúc (cùng xuất phát) và trả về kết quả / ngoại lệ của từng tác vụ. */
    protected static List<Object> runConcurrently(List<Callable<Object>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<Object> task : tasks) {
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        return task.call();
                    } catch (Exception e) {
                        return e;
                    }
                }));
            }
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> f : futures) {
                results.add(f.get(60, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
