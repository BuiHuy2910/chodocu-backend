package com.chodocu.backend.service;

import com.chodocu.backend.dto.PageResponse;
import com.chodocu.backend.dto.wallet.*;
import com.chodocu.backend.entity.OrderRequest;
import com.chodocu.backend.entity.PlatformWallet;
import com.chodocu.backend.entity.PlatformWalletTransaction;
import com.chodocu.backend.entity.User;
import com.chodocu.backend.entity.Wallet;
import com.chodocu.backend.entity.WalletDepositRequest;
import com.chodocu.backend.entity.WalletTransaction;
import com.chodocu.backend.enums.DepositStatus;
import com.chodocu.backend.enums.PlatformTxType;
import com.chodocu.backend.enums.Role;
import com.chodocu.backend.enums.WalletTxType;
import com.chodocu.backend.exception.BadRequestException;
import com.chodocu.backend.exception.ResourceNotFoundException;
import com.chodocu.backend.repository.OrderRequestRepository;
import com.chodocu.backend.repository.PlatformWalletRepository;
import com.chodocu.backend.repository.PlatformWalletTransactionRepository;
import com.chodocu.backend.repository.UserRepository;
import com.chodocu.backend.repository.WalletDepositRequestRepository;
import com.chodocu.backend.repository.WalletRepository;
import com.chodocu.backend.repository.WalletTransactionRepository;
import com.chodocu.backend.util.DisplayFormat;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Ví người dùng. Sàn chỉ là trung gian thu phí: người mua và người bán thanh toán TRỰC TIẾP cho nhau
 * (tiền mặt / chuyển khoản), sàn không giữ tiền hộ. Ví chỉ dùng để:
 * - nạp tiền VietQR (admin duyệt hoặc webhook ngân hàng) và nhận tiền admin cộng thủ công;
 * - đủ số dư tối thiểu (min_wallet_balance_to_post) để đăng tin bán;
 * - trả phí sàn của người bán: giữ phí khi chấp nhận đơn (FEE_HOLD), trừ hẳn khi đơn hoàn tất (PLATFORM_FEE,
 *   cộng vào ví doanh thu sàn), trả lại khi đơn bị hủy / từ chối (FEE_RELEASE).
 * Không có rút tiền; tiền chỉ ra khỏi ví qua phí sàn và admin trừ tiền (ADMIN_DEBIT).
 *
 * Nguyên tắc sổ cái:
 * - Mọi thay đổi tiền đi qua {@link #post}: ví đã bị khóa FOR UPDATE, ghi 1 dòng wallet_transactions với số dư
 *   khả dụng và phí đang giữ trước / sau. amount = thay đổi số dư KHẢ DỤNG.
 * - Số dư khả dụng và phí đang giữ không bao giờ âm: thiếu tiền thì báo lỗi 400 rõ ràng trước khi ghi.
 * - Lệnh nạp bị khóa dòng trước khi đổi trạng thái (chống duyệt 2 lần).
 * - Phí sàn: đơn hoàn tất -> trừ PLATFORM_FEE ở ví người bán và cộng FEE_INCOME vào ví doanh thu sàn
 *   (thu nhập admin) trong CÙNG transaction. Ví sàn luôn được khóa SAU ví người dùng nên không deadlock.
 * - Bảo toàn tiền: tổng nạp + admin cộng - admin trừ = tổng ví người dùng (khả dụng + phí đang giữ) + ví doanh thu sàn
 *   (cờ reconciled trong {@link #getWalletOverview()}).
 */
@Service
@RequiredArgsConstructor
@Slf4j
@Transactional(readOnly = true)
public class WalletService {

    /** Mã nạp CDC + ít nhất 6 chữ số (CDC1000000 vẫn khớp đủ khi id vượt 999999). */
    private static final Pattern DEPOSIT_CODE_PATTERN = Pattern.compile("CDC\\d{6,}", Pattern.CASE_INSENSITIVE);
    public static final int DEPOSIT_EXPIRE_MINUTES = 30;
    private static final int MAX_OPEN_DEPOSITS = 3;
    private static final int MAX_PAGE_SIZE = 50;
    private static final int MAX_NOTE_LENGTH = 500;
    private static final int MAX_NOTIFICATION_LENGTH = 1000;
    private static final BigDecimal MAX_SINGLE_AMOUNT = new BigDecimal("50000000");

    static final String REF_DEPOSIT = "DEPOSIT";
    static final String REF_ORDER = "ORDER";
    static final String REF_ADMIN = "ADMIN";

    private final WalletRepository walletRepository;
    private final WalletDepositRequestRepository depositRepository;
    private final WalletTransactionRepository walletTxRepository;
    private final PlatformWalletRepository platformWalletRepository;
    private final PlatformWalletTransactionRepository platformTxRepository;
    private final OrderRequestRepository orderRepository;
    private final UserRepository userRepository;
    private final NotificationService notificationService;
    private final PlatformSettingService platformSettingService;

    @PersistenceContext
    private EntityManager entityManager;

    @Value("${app.vietqr.bank-code:MB}")
    private String bankCode;

    @Value("${app.vietqr.bank-name:MB Bank}")
    private String bankName;

    @Value("${app.vietqr.account-no:8603042005}")
    private String accountNo;

    @Value("${app.vietqr.account-name:HOANG LONG NGU}")
    private String accountName;

    // ================================================================
    // Người dùng xem ví
    // ================================================================

    public WalletSummaryResponse getMyWallet(String userEmail) {
        User user = findUserByEmail(userEmail);
        Optional<Wallet> wallet = walletRepository.findByUserId(user.getId());
        BigDecimal balance = wallet.map(Wallet::getBalance).orElse(BigDecimal.ZERO);
        BigDecimal locked = wallet.map(Wallet::getLockedBalance).orElse(BigDecimal.ZERO);

        List<DepositResponse> deposits = depositRepository.findTop10ByUserIdOrderByCreatedAtDesc(user.getId())
                .stream().map(d -> toDepositDto(d, false)).toList();
        List<WalletTransactionResponse> txs = walletTxRepository.findTop50ByUserIdOrderByCreatedAtDescIdDesc(user.getId())
                .stream().map(tx -> toTxDto(tx, false)).toList();
        BigDecimal minToPost = platformSettingService.getMinWalletBalanceToPost();

        return WalletSummaryResponse.builder()
                .balance(balance)
                .lockedBalance(locked)
                .totalBalance(balance.add(locked))
                .bankCode(bankCode)
                .bankName(bankName)
                .accountNo(accountNo)
                .accountName(accountName)
                .recentDeposits(deposits)
                .pendingDeposits(deposits)
                .recentTransactions(txs)
                .minBalanceToPost(minToPost)
                .canPostListing(isStaff(user) || minToPost.signum() <= 0 || balance.compareTo(minToPost) >= 0)
                .depositExpireMinutes(DEPOSIT_EXPIRE_MINUTES)
                .build();
    }

    public List<DepositResponse> getMyDeposits(String userEmail) {
        User user = findUserByEmail(userEmail);
        return depositRepository.findTop50ByUserIdOrderByCreatedAtDesc(user.getId())
                .stream().map(d -> toDepositDto(d, false)).toList();
    }

    public List<WalletTransactionResponse> getMyTransactions(String userEmail) {
        User user = findUserByEmail(userEmail);
        return walletTxRepository.findTop50ByUserIdOrderByCreatedAtDescIdDesc(user.getId())
                .stream().map(tx -> toTxDto(tx, false)).toList();
    }

    // ================================================================
    // Điều kiện đăng bài bán: số dư khả dụng >= min_wallet_balance_to_post
    // ================================================================

    public BigDecimal getAvailableBalance(Long userId) {
        return walletRepository.findByUserId(userId).map(Wallet::getBalance).orElse(BigDecimal.ZERO);
    }

    /** Chặn đăng bài bán khi số dư khả dụng thấp hơn mức tối thiểu (admin / kiểm duyệt viên được miễn). */
    public void requireBalanceToPost(User user) {
        if (isStaff(user)) return;
        BigDecimal min = platformSettingService.getMinWalletBalanceToPost();
        if (min.signum() <= 0) return;
        BigDecimal balance = getAvailableBalance(user.getId());
        if (balance.compareTo(min) < 0) {
            throw new BadRequestException("Để đăng bài bán, ví của bạn cần có tối thiểu " + DisplayFormat.money(min)
                    + " (số dư khả dụng hiện tại: " + DisplayFormat.money(balance)
                    + "). Vui lòng nạp thêm tiền vào ví rồi đăng lại.");
        }
    }

    // ================================================================
    // Nạp tiền VietQR
    // ================================================================

    @Transactional
    public DepositResponse createDeposit(DepositCreateRequest request, String userEmail) {
        User user = findUserByEmail(userEmail);
        LocalDateTime now = DisplayFormat.nowUtc();
        long open = depositRepository.countByUserIdAndStatusAndUserConfirmedAtIsNullAndExpiresAtAfter(
                user.getId(), DepositStatus.PENDING, now);
        if (open >= MAX_OPEN_DEPOSITS) {
            throw new BadRequestException("Bạn đang có " + open + " mã nạp chưa thanh toán. Hãy dùng mã đã tạo hoặc chờ mã hết hạn ("
                    + DEPOSIT_EXPIRE_MINUTES + " phút) rồi tạo mã mới.");
        }

        BigDecimal amount = request.getAmount().setScale(0, RoundingMode.HALF_UP);
        // Lưu lần 1 để lấy id sinh mã CDC000001 duy nhất
        String tempCode = "TMP" + UUID.randomUUID().toString().replace("-", "").substring(0, 24);
        WalletDepositRequest saved = depositRepository.save(WalletDepositRequest.builder()
                .user(user)
                .depositCode(tempCode)
                .amount(amount)
                .bankCode(bankCode)
                .accountNo(accountNo)
                .accountName(accountName)
                .transferContent(tempCode)
                .qrUrl("")
                .status(DepositStatus.PENDING)
                .expiresAt(now.plusMinutes(DEPOSIT_EXPIRE_MINUTES))
                .build());

        String code = String.format("CDC%06d", saved.getId());
        saved.setDepositCode(code);
        saved.setTransferContent(code);
        saved.setQrUrl(buildVietQrUrl(amount, code));
        return toDepositDto(depositRepository.save(saved), false);
    }

    /** Người dùng bấm "Tôi đã chuyển khoản". Mã đã hết hạn vẫn được báo (chuyển sát giờ) và quay lại hàng chờ duyệt. */
    @Transactional
    public DepositResponse confirmTransferred(Long depositId, String proofImageUrl, String userEmail) {
        User user = findUserByEmail(userEmail);
        WalletDepositRequest req = lockDeposit(depositId);
        if (!req.getUser().getId().equals(user.getId())) {
            throw new BadRequestException("Bạn không có quyền thao tác yêu cầu nạp này");
        }
        if (req.getStatus() == DepositStatus.EXPIRED) {
            req.setStatus(DepositStatus.PENDING);
        } else if (req.getStatus() != DepositStatus.PENDING) {
            throw new BadRequestException("Yêu cầu nạp đã được xử lý trước đó (" + depositStatusLabel(req.getStatus()) + ")");
        }
        if (StringUtils.hasText(proofImageUrl)) {
            req.setProofImageUrl(requireWebUrl(proofImageUrl));
        }
        req.setUserConfirmedAt(DisplayFormat.nowUtc());
        return toDepositDto(depositRepository.save(req), false);
    }

    /** Job định kỳ: mã nạp quá hạn mà người dùng chưa báo đã chuyển -> EXPIRED. */
    @Transactional
    public int expireStaleDeposits() {
        return depositRepository.expireStale(DepositStatus.PENDING, DepositStatus.EXPIRED, DisplayFormat.nowUtc());
    }

    public PageResponse<DepositResponse> getAdminDeposits(DepositStatus status, String keyword, int page, int size) {
        Page<WalletDepositRequest> result = depositRepository.searchAdmin(
                status, normalizeKeyword(keyword), PageRequest.of(Math.max(page, 0), clampSize(size)));
        return PageResponse.of(result, d -> toDepositDto(d, true));
    }

    public long countPendingDeposits() {
        return depositRepository.countByStatus(DepositStatus.PENDING);
    }

    /**
     * Admin duyệt nạp tiền sau khi đối soát sao kê.
     * creditedAmount: số tiền thực nhận (bỏ trống = đúng số yêu cầu). Duyệt được cả lệnh đã hết hạn / đã từ chối
     * khi tiền thực sự về tài khoản.
     */
    @Transactional
    public DepositResponse approveDeposit(Long depositId, BigDecimal creditedAmount, String adminNote, String adminEmail) {
        User admin = findUserByEmail(adminEmail);
        WalletDepositRequest req = lockDeposit(depositId);
        if (req.getStatus() == DepositStatus.APPROVED) {
            throw new BadRequestException("Lệnh nạp " + req.getDepositCode() + " đã được duyệt trước đó, không cộng tiền lần 2");
        }
        BigDecimal credit = creditedAmount != null ? requireAmount(creditedAmount, "Số tiền thực nhận") : req.getAmount();
        return toDepositDto(creditDeposit(req, credit, admin, limit(cleanText(adminNote), MAX_NOTE_LENGTH), null), true);
    }

    @Transactional
    public DepositResponse rejectDeposit(Long depositId, String adminNote, String adminEmail) {
        User admin = findUserByEmail(adminEmail);
        WalletDepositRequest req = lockDeposit(depositId);
        if (req.getStatus() != DepositStatus.PENDING && req.getStatus() != DepositStatus.EXPIRED) {
            throw new BadRequestException("Chỉ từ chối được lệnh nạp đang chờ hoặc đã hết hạn (hiện tại: "
                    + depositStatusLabel(req.getStatus()) + ")");
        }
        String note = StringUtils.hasText(adminNote)
                ? limit(adminNote.trim(), MAX_NOTE_LENGTH)
                : "Chưa nhận được tiền chuyển khoản khớp nội dung";
        req.setStatus(DepositStatus.REJECTED);
        req.setAdminNote(note);
        req.setApprovedBy(admin);
        req.setApprovedAt(DisplayFormat.nowUtc());
        WalletDepositRequest saved = depositRepository.save(req);

        notify(req.getUser(), "WALLET_DEPOSIT_REJECTED", "Yêu cầu nạp tiền bị từ chối",
                "Lệnh nạp " + req.getDepositCode() + " (" + DisplayFormat.money(req.getAmount())
                        + ") không được duyệt. Lý do: " + note, req.getId());
        return toDepositDto(saved, true);
    }

    /**
     * Webhook ngân hàng (SePay / Casso): bóc mã CDCxxxxxx, cộng ĐÚNG số tiền thực nhận, idempotent theo mã giao dịch.
     * Giao dịch đã xử lý trả về duplicate=true (controller trả 200 để cổng không gửi lại).
     */
    @Transactional
    public WebhookResult processWebhookDeposit(VietQrWebhookPayload payload) {
        if (payload == null) {
            throw new BadRequestException("Payload webhook rỗng");
        }
        if (StringUtils.hasText(payload.getTransferType())
                && !"in".equalsIgnoreCase(payload.getTransferType().trim())) {
            // Tiền ra khỏi tài khoản: không liên quan nạp ví, trả 200 để cổng không gửi lại.
            return new WebhookResult(null, true, "Bỏ qua giao dịch tiền ra");
        }

        String ref = limit(cleanText(payload.resolveReference()), 120);
        if (ref != null) {
            Optional<WalletDepositRequest> processed = depositRepository.findFirstByProviderRef(ref);
            if (processed.isPresent()) {
                log.info("Webhook VietQR bỏ qua giao dịch đã xử lý: ref={}", ref);
                return new WebhookResult(toDepositDto(processed.get(), true), true,
                        "Giao dịch ngân hàng đã được xử lý trước đó");
            }
        }

        String code = extractDepositCode(payload.resolveContent());
        if (code == null) {
            throw new BadRequestException("Không tìm thấy mã nạp CDCxxxxxx trong nội dung chuyển khoản");
        }
        Long depositId = depositRepository.findByDepositCodeIgnoreCase(code)
                .map(WalletDepositRequest::getId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy lệnh nạp " + code));
        WalletDepositRequest req = lockDeposit(depositId);

        if (req.getStatus() == DepositStatus.APPROVED) {
            if (ref != null && ref.equals(req.getProviderRef())) {
                return new WebhookResult(toDepositDto(req, true), true, "Giao dịch ngân hàng đã được xử lý trước đó");
            }
            throw new BadRequestException("Lệnh nạp " + code
                    + " đã được cộng tiền trước đó; khoản chuyển thêm cần admin đối soát thủ công");
        }

        BigDecimal received = payload.resolveAmount();
        if (received == null || received.signum() <= 0) {
            throw new BadRequestException("Số tiền chuyển khoản không hợp lệ");
        }
        received = received.setScale(0, RoundingMode.DOWN);
        if (received.signum() <= 0) {
            throw new BadRequestException("Số tiền chuyển khoản không hợp lệ");
        }

        String note = "Tự động duyệt qua webhook ngân hàng" + (ref != null ? " (mã GD " + ref + ")" : "");
        WalletDepositRequest saved = creditDeposit(req, received, null, note, ref);
        return new WebhookResult(toDepositDto(saved, true), false, "Đã tự động cộng ví thành công");
    }

    private WalletDepositRequest creditDeposit(WalletDepositRequest req, BigDecimal credit, User admin,
                                               String note, String providerRef) {
        Wallet wallet = lockWallet(req.getUser());
        String description = "Nạp tiền VietQR " + req.getDepositCode()
                + (credit.compareTo(req.getAmount()) != 0
                ? " (thực nhận " + DisplayFormat.money(credit) + ", yêu cầu " + DisplayFormat.money(req.getAmount()) + ")"
                : "");
        post(wallet, WalletTxType.TOPUP, credit, BigDecimal.ZERO, REF_DEPOSIT, req.getId(), description, admin, null);

        req.setStatus(DepositStatus.APPROVED);
        req.setCreditedAmount(credit);
        req.setAdminNote(note);
        req.setApprovedBy(admin);
        req.setApprovedAt(DisplayFormat.nowUtc());
        if (providerRef != null) {
            req.setProviderRef(providerRef);
        }
        WalletDepositRequest saved = depositRepository.save(req);

        notify(req.getUser(), "WALLET_DEPOSIT_APPROVED", "Nạp tiền vào ví thành công!",
                "Ví của bạn vừa được cộng " + DisplayFormat.money(credit) + " (mã " + req.getDepositCode()
                        + "). Số dư khả dụng: " + DisplayFormat.money(wallet.getBalance()), req.getId());
        return saved;
    }

    // ================================================================
    // Quản trị ví: danh sách, chi tiết, lịch sử, nạp / trừ thủ công
    // ================================================================

    public PageResponse<AdminWalletResponse> searchWallets(String keyword, int page, int size) {
        Page<Object[]> rows = walletRepository.searchUserWallets(
                normalizeKeyword(keyword), parseId(keyword), PageRequest.of(Math.max(page, 0), clampSize(size)));
        PageResponse<AdminWalletResponse> response = PageResponse.of(rows, this::toAdminWalletRow);
        response.setMeta(getWalletOverview());
        return response;
    }

    /**
     * Tổng quan toàn hệ thống cho dashboard / thanh điều hướng admin, kèm đối soát bảo toàn tiền:
     * moneyIn (nạp VietQR + admin cộng) - moneyOut (admin trừ) phải bằng
     * totalBalance + totalLocked + platformBalance (reconciled = true).
     */
    public Map<String, Object> getWalletOverview() {
        Object[] totals = firstRow(walletRepository.totals());
        Object[] inOut = firstRow(walletTxRepository.moneyInOut());
        BigDecimal totalBalance = asMoney(totals[1]);
        BigDecimal totalLocked = asMoney(totals[2]);
        BigDecimal platformBalance = platformBalance();
        BigDecimal moneyIn = asMoney(inOut[0]);
        BigDecimal moneyOut = asMoney(inOut[1]);

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("walletCount", asLong(totals[0]));
        meta.put("totalBalance", totalBalance);
        meta.put("totalLocked", totalLocked);
        meta.put("platformBalance", platformBalance);
        meta.put("moneyIn", moneyIn);
        meta.put("moneyOut", moneyOut);
        meta.put("reconciled", moneyIn.subtract(moneyOut)
                .compareTo(totalBalance.add(totalLocked).add(platformBalance)) == 0);
        meta.put("pendingDeposits", depositRepository.countByStatus(DepositStatus.PENDING));
        meta.put("minBalanceToPost", platformSettingService.getMinWalletBalanceToPost());
        return meta;
    }

    /** Ví doanh thu sàn (thu nhập admin): số dư + tổng phí đã thu. */
    public PlatformWalletResponse getPlatformWallet() {
        Optional<PlatformWallet> platform = platformWalletRepository.findById(PlatformWallet.SINGLETON_ID);
        long incomeCount = 0;
        BigDecimal totalIncome = BigDecimal.ZERO;
        for (Object[] row : platformTxRepository.totalsByType()) {
            if (row[0] == PlatformTxType.FEE_INCOME) {
                incomeCount = asLong(row[1]);
                totalIncome = asMoney(row[2]);
            }
        }
        return PlatformWalletResponse.builder()
                .balance(platform.map(PlatformWallet::getBalance).orElse(BigDecimal.ZERO))
                .totalIncome(totalIncome)
                .incomeCount(incomeCount)
                .updatedAt(platform.map(p -> DisplayFormat.dateTime(p.getUpdatedAt())).orElse(""))
                .build();
    }

    public PageResponse<PlatformTransactionResponse> getPlatformTransactions(int page, int size) {
        Page<PlatformWalletTransaction> result = platformTxRepository.findAllByOrderByCreatedAtDescIdDesc(
                PageRequest.of(Math.max(page, 0), clampSize(size)));
        return PageResponse.of(result, this::toPlatformTxDto);
    }

    private BigDecimal platformBalance() {
        return platformWalletRepository.findById(PlatformWallet.SINGLETON_ID)
                .map(PlatformWallet::getBalance).orElse(BigDecimal.ZERO);
    }

    /** Chi tiết 1 ví kèm đối chiếu phí sàn đang giữ ở các đơn đã chấp nhận với locked_balance. */
    public AdminWalletResponse getWalletDetail(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy tài khoản #" + userId));
        Optional<Wallet> wallet = walletRepository.findByUserId(userId);
        BigDecimal balance = wallet.map(Wallet::getBalance).orElse(BigDecimal.ZERO);
        BigDecimal locked = wallet.map(Wallet::getLockedBalance).orElse(BigDecimal.ZERO);
        BigDecimal feeHeld = nz(orderRepository.sumFeeHeldBySeller(userId));
        BigDecimal minToPost = platformSettingService.getMinWalletBalanceToPost();

        return AdminWalletResponse.builder()
                .userId(user.getId())
                .fullName(user.getFullName())
                .email(user.getEmail())
                .phone(user.getPhone())
                .role(user.getRole() != null ? user.getRole().name() : null)
                .active(user.getActive())
                .provinceName(user.getProvince() != null ? user.getProvince().getName() : null)
                .wardName(user.getWard() != null ? user.getWard().getName() : null)
                .balance(balance)
                .lockedBalance(locked)
                .totalBalance(balance.add(locked))
                .updatedAt(wallet.map(w -> DisplayFormat.dateTime(w.getUpdatedAt())).orElse(""))
                .feeHeld(feeHeld)
                .lockedConsistent(locked.compareTo(feeHeld) == 0)
                .canPostListing(isStaff(user) || minToPost.signum() <= 0 || balance.compareTo(minToPost) >= 0)
                .build();
    }

    public PageResponse<WalletTransactionResponse> getUserTransactions(Long userId, int page, int size) {
        if (!userRepository.existsById(userId)) {
            throw new ResourceNotFoundException("Không tìm thấy tài khoản #" + userId);
        }
        Page<WalletTransaction> result = walletTxRepository.findByUserIdOrderByCreatedAtDescIdDesc(
                userId, PageRequest.of(Math.max(page, 0), clampSize(size)));
        return PageResponse.of(result, tx -> toTxDto(tx, true));
    }

    /**
     * Admin nạp (CREDIT) / trừ (DEBIT) tiền ví một tài khoản. Bắt buộc lý do, ghi người thực hiện vào sổ cái,
     * gửi thông báo cho chủ ví. requestId giúp bấm 2 lần / gửi lại không bị cộng trùng.
     */
    @Transactional
    public WalletTransactionResponse adjustBalance(Long userId, WalletAdjustRequest request, String adminEmail) {
        User admin = findUserByEmail(adminEmail);
        User target = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy tài khoản #" + userId));
        boolean credit = "CREDIT".equalsIgnoreCase(String.valueOf(request.getDirection()).trim());
        BigDecimal amount = requireAmount(request.getAmount(), "Số tiền");
        String reason = cleanText(request.getReason());
        if (reason == null || reason.length() < 5) {
            throw new BadRequestException("Vui lòng nhập lý do (ít nhất 5 ký tự) để đối soát");
        }
        String key = limit(cleanText(request.getRequestId()), 64);
        WalletTxType type = credit ? WalletTxType.ADMIN_CREDIT : WalletTxType.ADMIN_DEBIT;

        Wallet wallet = lockWallet(target);
        // Kiểm tra trùng SAU khi khóa ví: request gửi lại sẽ thấy bút toán của request trước đã commit
        if (key != null) {
            Optional<WalletTransaction> existing = walletTxRepository.findByIdempotencyKey(key);
            if (existing.isPresent()) {
                WalletTransaction tx = existing.get();
                if (!tx.getUser().getId().equals(target.getId()) || tx.getType() != type) {
                    throw new BadRequestException("Mã yêu cầu đã được dùng cho một thao tác khác, vui lòng tải lại trang");
                }
                return toTxDto(tx, true);
            }
        }
        if (!credit && wallet.getBalance().compareTo(amount) < 0) {
            throw new BadRequestException("Số dư khả dụng của tài khoản chỉ còn " + DisplayFormat.money(wallet.getBalance())
                    + ", không thể trừ " + DisplayFormat.money(amount));
        }

        WalletTransaction tx = post(wallet, type, credit ? amount : amount.negate(), BigDecimal.ZERO, REF_ADMIN, null,
                (credit ? "Admin nạp tiền: " : "Admin trừ tiền: ") + reason, admin, key);

        notify(target, credit ? "WALLET_ADMIN_CREDIT" : "WALLET_ADMIN_DEBIT",
                credit ? "Ví được cộng tiền 💰" : "Ví bị trừ tiền",
                (credit ? "Quản trị viên đã nạp " : "Quản trị viên đã trừ ") + DisplayFormat.money(amount)
                        + (credit ? " vào ví của bạn. " : " khỏi ví của bạn. ") + "Lý do: " + reason
                        + ". Số dư khả dụng: " + DisplayFormat.money(wallet.getBalance()), tx.getId());
        return toTxDto(tx, true);
    }

    // ================================================================
    // Phí sàn của đơn hàng (OrderService gọi trong transaction của nó).
    // Người mua trả tiền trực tiếp cho người bán: ví người mua không bao giờ bị động tới.
    // ================================================================

    /** Người bán chấp nhận đơn: giữ trước toàn bộ phí sàn trong ví người bán. false = đơn không có phí. */
    @Transactional
    public boolean holdCashFee(OrderRequest order, User actor) {
        BigDecimal fee = feeAmount(order);
        if (fee.signum() <= 0) return false;
        Wallet wallet = lockWallet(order.getSeller());
        if (wallet.getBalance().compareTo(fee) < 0) {
            throw new BadRequestException("Ví người bán cần có ít nhất " + DisplayFormat.money(fee)
                    + " để giữ phí sàn đơn " + order.getOrderCode() + " (số dư khả dụng: "
                    + DisplayFormat.money(wallet.getBalance()) + "). Vui lòng nạp thêm tiền vào ví rồi chấp nhận lại.");
        }
        post(wallet, WalletTxType.FEE_HOLD, fee.negate(), fee, REF_ORDER, order.getId(),
                "Giữ phí sàn đơn " + order.getOrderCode(), actor, null);
        return true;
    }

    /** Đơn bị hủy / từ chối sau khi đã giữ phí: trả lại phí cho người bán. */
    @Transactional
    public void releaseCashFee(OrderRequest order, String reason, User actor) {
        BigDecimal fee = feeAmount(order);
        if (fee.signum() <= 0) return;
        Wallet wallet = lockWallet(order.getSeller());
        requireLocked(wallet, fee, "trả phí sàn đã giữ đơn " + order.getOrderCode());
        post(wallet, WalletTxType.FEE_RELEASE, fee, fee.negate(), REF_ORDER, order.getId(),
                "Trả lại phí sàn đã giữ đơn " + order.getOrderCode() + reasonSuffix(reason), actor, null);
    }

    /**
     * Thu phí sàn khi đơn hoàn tất: trừ ví người bán (PLATFORM_FEE) và cộng ví doanh thu sàn (FEE_INCOME).
     * fromHold = trừ từ khoản đã giữ lúc chấp nhận; ngược lại (đơn cũ chưa giữ phí) trừ thẳng số dư khả dụng.
     */
    @Transactional
    public void chargeCashFee(OrderRequest order, boolean fromHold, User actor) {
        BigDecimal fee = feeAmount(order);
        if (fee.signum() <= 0) return;
        Wallet wallet = lockWallet(order.getSeller());
        if (fromHold) {
            requireLocked(wallet, fee, "thu phí sàn đơn " + order.getOrderCode());
            post(wallet, WalletTxType.PLATFORM_FEE, BigDecimal.ZERO, fee.negate(), REF_ORDER, order.getId(),
                    "Phí sàn đơn " + order.getOrderCode() + " (từ khoản đã giữ)", actor, null);
        } else {
            if (wallet.getBalance().compareTo(fee) < 0) {
                throw new BadRequestException("Ví người bán không đủ phí sàn " + DisplayFormat.money(fee)
                        + " (số dư khả dụng: " + DisplayFormat.money(wallet.getBalance())
                        + "). Người bán cần nạp thêm, hoặc admin hoàn tất với tùy chọn miễn phí sàn.");
            }
            post(wallet, WalletTxType.PLATFORM_FEE, fee.negate(), BigDecimal.ZERO, REF_ORDER, order.getId(),
                    "Phí sàn đơn " + order.getOrderCode(), actor, null);
        }
        postPlatform(PlatformTxType.FEE_INCOME, fee, order, order.getSeller(), actor,
                "Thu phí sàn đơn " + order.getOrderCode());
    }

    // ================================================================
    // Sổ cái & khóa ví
    // ================================================================

    /**
     * Ghi 1 bút toán lên ví ĐÃ KHÓA: đổi số dư khả dụng / phí đang giữ và lưu dòng sổ cái tương ứng.
     * Lưu ví ngay (saveAndFlush) để các lần khóa / đọc lại sau đó trong cùng transaction thấy số mới.
     */
    private WalletTransaction post(Wallet wallet, WalletTxType type, BigDecimal availableDelta, BigDecimal lockedDelta,
                                   String referenceType, Long referenceId, String description,
                                   User actor, String idempotencyKey) {
        BigDecimal before = wallet.getBalance();
        BigDecimal lockedBefore = wallet.getLockedBalance();
        BigDecimal after = before.add(availableDelta);
        BigDecimal lockedAfter = lockedBefore.add(lockedDelta);
        if (after.signum() < 0 || lockedAfter.signum() < 0) {
            throw new IllegalStateException(String.format(
                    "Bút toán %s làm ví #%d bị âm (khả dụng %s -> %s, đang giữ %s -> %s)",
                    type, wallet.getId(), before, after, lockedBefore, lockedAfter));
        }
        wallet.setBalance(after);
        wallet.setLockedBalance(lockedAfter);
        walletRepository.saveAndFlush(wallet);

        return walletTxRepository.save(WalletTransaction.builder()
                .user(wallet.getUser())
                .type(type)
                .amount(availableDelta)
                .balanceBefore(before)
                .balanceAfter(after)
                .lockedBefore(lockedBefore)
                .lockedAfter(lockedAfter)
                .referenceType(referenceType)
                .referenceId(referenceId)
                .description(limit(description, MAX_NOTE_LENGTH))
                .actor(actor)
                .idempotencyKey(idempotencyKey)
                .build());
    }

    /**
     * Ghi 1 bút toán lên ví doanh thu sàn (thu nhập admin). Luôn gọi SAU khi đã khóa / ghi ví người dùng của cùng
     * thao tác (thứ tự khóa cố định: ví người dùng -> ví sàn), trong cùng transaction với bút toán đối ứng.
     */
    private PlatformWalletTransaction postPlatform(PlatformTxType type, BigDecimal amount, OrderRequest order,
                                                   User user, User actor, String description) {
        PlatformWallet platform = lockPlatformWallet();
        BigDecimal before = platform.getBalance();
        BigDecimal after = before.add(amount);
        if (after.signum() < 0) {
            throw new IllegalStateException(String.format(
                    "Bút toán %s làm ví doanh thu sàn bị âm (%s -> %s)", type, before, after));
        }
        platform.setBalance(after);
        platformWalletRepository.saveAndFlush(platform);

        return platformTxRepository.save(PlatformWalletTransaction.builder()
                .type(type)
                .amount(amount)
                .balanceBefore(before)
                .balanceAfter(after)
                .orderId(order != null ? order.getId() : null)
                .orderCode(order != null ? order.getOrderCode() : null)
                .user(user)
                .actor(actor)
                .description(limit(description, MAX_NOTE_LENGTH))
                .build());
    }

    private PlatformWallet lockPlatformWallet() {
        Optional<PlatformWallet> locked = platformWalletRepository.findByIdForUpdate(PlatformWallet.SINGLETON_ID);
        if (locked.isEmpty()) {
            platformWalletRepository.insertIfMissing(PlatformWallet.SINGLETON_ID, DisplayFormat.nowUtc());
            locked = platformWalletRepository.findByIdForUpdate(PlatformWallet.SINGLETON_ID);
        }
        PlatformWallet platform = locked.orElseThrow(
                () -> new IllegalStateException("Không khởi tạo được ví doanh thu sàn"));
        entityManager.refresh(platform);
        return platform;
    }

    /** Khóa ví (SELECT ... FOR UPDATE), tự tạo ví 0đ nếu chưa có, và luôn đọc lại số dư mới nhất sau khi khóa. */
    private Wallet lockWallet(User user) {
        Optional<Wallet> locked = walletRepository.findByUserIdForUpdate(user.getId());
        if (locked.isEmpty()) {
            walletRepository.insertIfMissing(user.getId(), DisplayFormat.nowUtc());
            locked = walletRepository.findByUserIdForUpdate(user.getId());
        }
        Wallet wallet = locked.orElseThrow(
                () -> new IllegalStateException("Không khởi tạo được ví cho tài khoản #" + user.getId()));
        entityManager.refresh(wallet);
        return wallet;
    }

    private WalletDepositRequest lockDeposit(Long depositId) {
        WalletDepositRequest req = depositRepository.findByIdForUpdate(depositId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy yêu cầu nạp tiền"));
        entityManager.refresh(req);
        return req;
    }

    /** Phí đang giữ phải đủ: thiếu nghĩa là dữ liệu sai lệch, dừng lại thay vì âm thầm làm tròn. */
    private void requireLocked(Wallet wallet, BigDecimal amount, String action) {
        if (wallet.getLockedBalance().compareTo(amount) < 0) {
            log.error("Phí đang giữ không khớp: ví #{} chỉ giữ {} nhưng cần {} để {}",
                    wallet.getId(), wallet.getLockedBalance(), amount, action);
            throw new IllegalStateException("Phí đang giữ của ví #" + wallet.getId() + " không đủ để " + action);
        }
    }

    // ================================================================
    // Hàm hỗ trợ
    // ================================================================

    /** Phí sàn đầy đủ của đơn (snapshot lúc tạo đơn), luôn do người bán chịu. */
    private static BigDecimal feeAmount(OrderRequest order) {
        BigDecimal fee = order.getPlatformFeeAmount();
        return fee != null && fee.signum() > 0 ? fee : BigDecimal.ZERO;
    }

    private BigDecimal requireAmount(BigDecimal raw, String label) {
        if (raw == null || raw.signum() <= 0) {
            throw new BadRequestException(label + " phải lớn hơn 0");
        }
        if (raw.stripTrailingZeros().scale() > 0) {
            throw new BadRequestException(label + " phải là số nguyên (VNĐ)");
        }
        BigDecimal amount = raw.setScale(0, RoundingMode.UNNECESSARY);
        if (amount.compareTo(MAX_SINGLE_AMOUNT) > 0) {
            throw new BadRequestException(label + " tối đa " + DisplayFormat.money(MAX_SINGLE_AMOUNT) + " mỗi lần");
        }
        return amount;
    }

    private String requireWebUrl(String url) {
        String trimmed = url.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (trimmed.length() > 1000 || !(lower.startsWith("https://") || lower.startsWith("http://"))) {
            throw new BadRequestException("Đường dẫn ảnh biên lai không hợp lệ");
        }
        return trimmed;
    }

    private void notify(User user, String type, String title, String message, Long referenceId) {
        notificationService.createNotification(user, type, title, limit(message, MAX_NOTIFICATION_LENGTH), referenceId);
    }

    private static boolean isStaff(User user) {
        return user != null && (user.getRole() == Role.ADMIN || user.getRole() == Role.MODERATOR);
    }

    private static String reasonSuffix(String reason) {
        return StringUtils.hasText(reason) ? " (" + reason.trim() + ")" : "";
    }

    private static String cleanText(String text) {
        return StringUtils.hasText(text) ? text.trim() : null;
    }

    private static String limit(String text, int max) {
        if (text == null) return null;
        return text.length() > max ? text.substring(0, max) : text;
    }

    private static String normalizeKeyword(String keyword) {
        return StringUtils.hasText(keyword) ? keyword.trim().toLowerCase(Locale.ROOT) : "";
    }

    /** Tìm theo id tài khoản: chấp nhận "123" hoặc "#123". */
    private static Long parseId(String raw) {
        if (!StringUtils.hasText(raw)) return null;
        String t = raw.trim().replaceFirst("^#", "");
        if (t.isEmpty() || t.length() > 18 || !t.chars().allMatch(Character::isDigit)) return null;
        return Long.parseLong(t);
    }

    private static int clampSize(int size) {
        return Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
    }

    private static BigDecimal nz(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }

    private static Object[] firstRow(List<Object[]> rows) {
        return rows.isEmpty() ? new Object[]{0L, BigDecimal.ZERO, BigDecimal.ZERO} : rows.get(0);
    }

    private static long asLong(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }

    private static BigDecimal asMoney(Object value) {
        if (value instanceof BigDecimal b) return b;
        if (value instanceof Number n) return BigDecimal.valueOf(n.longValue());
        return BigDecimal.ZERO;
    }

    private String buildVietQrUrl(BigDecimal amount, String content) {
        String encodedInfo = URLEncoder.encode(content, StandardCharsets.UTF_8);
        String encodedName = URLEncoder.encode(accountName, StandardCharsets.UTF_8);
        return String.format(
                "https://img.vietqr.io/image/%s-%s-compact2.png?amount=%s&addInfo=%s&accountName=%s",
                bankCode, accountNo, amount.toPlainString(), encodedInfo, encodedName
        );
    }

    private String extractDepositCode(String text) {
        if (!StringUtils.hasText(text)) return null;
        Matcher m = DEPOSIT_CODE_PATTERN.matcher(text);
        return m.find() ? m.group().toUpperCase(Locale.ROOT) : null;
    }

    private User findUserByEmail(String email) {
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy người dùng"));
    }

    // ================================================================
    // DTO
    // ================================================================

    private DepositResponse toDepositDto(WalletDepositRequest d, boolean forAdmin) {
        return DepositResponse.builder()
                .id(d.getId())
                .userId(d.getUser().getId())
                .userName(d.getUser().getFullName())
                .userEmail(d.getUser().getEmail())
                .depositCode(d.getDepositCode())
                .amount(d.getAmount())
                .creditedAmount(d.getCreditedAmount())
                .bankCode(d.getBankCode())
                .bankName(bankName)
                .accountNo(d.getAccountNo())
                .accountName(d.getAccountName())
                .transferContent(d.getTransferContent())
                .qrUrl(d.getQrUrl())
                .proofImageUrl(d.getProofImageUrl())
                .status(d.getStatus().name())
                .statusLabel(depositStatusLabel(d.getStatus()))
                .adminNote(d.getAdminNote())
                .providerRef(d.getProviderRef())
                .approvedByName(forAdmin && d.getApprovedBy() != null ? d.getApprovedBy().getFullName() : null)
                .userConfirmedAt(DisplayFormat.dateTime(d.getUserConfirmedAt()))
                .approvedAt(DisplayFormat.dateTime(d.getApprovedAt()))
                .expiresAt(DisplayFormat.dateTime(d.getExpiresAt()))
                .createdAt(DisplayFormat.dateTime(d.getCreatedAt()))
                .createdAtIso(DisplayFormat.iso(d.getCreatedAt()))
                .expiresAtIso(DisplayFormat.iso(d.getExpiresAt()))
                .userConfirmedAtIso(DisplayFormat.iso(d.getUserConfirmedAt()))
                .approvedAtIso(DisplayFormat.iso(d.getApprovedAt()))
                .build();
    }

    private WalletTransactionResponse toTxDto(WalletTransaction tx, boolean forAdmin) {
        return WalletTransactionResponse.builder()
                .id(tx.getId())
                .type(tx.getType().name())
                .typeLabel(txTypeLabel(tx.getType()))
                .amount(tx.getAmount())
                .balanceBefore(tx.getBalanceBefore())
                .balanceAfter(tx.getBalanceAfter())
                .lockedBefore(tx.getLockedBefore())
                .lockedAfter(tx.getLockedAfter())
                .referenceType(tx.getReferenceType())
                .referenceId(tx.getReferenceId())
                .description(tx.getDescription())
                .actorName(forAdmin && tx.getActor() != null ? tx.getActor().getFullName() : null)
                .createdAt(DisplayFormat.dateTime(tx.getCreatedAt()))
                .createdAtIso(DisplayFormat.iso(tx.getCreatedAt()))
                .build();
    }

    private PlatformTransactionResponse toPlatformTxDto(PlatformWalletTransaction tx) {
        return PlatformTransactionResponse.builder()
                .id(tx.getId())
                .type(tx.getType().name())
                .typeLabel(platformTxTypeLabel(tx.getType()))
                .amount(tx.getAmount())
                .balanceBefore(tx.getBalanceBefore())
                .balanceAfter(tx.getBalanceAfter())
                .orderId(tx.getOrderId())
                .orderCode(tx.getOrderCode())
                .userId(tx.getUser() != null ? tx.getUser().getId() : null)
                .userName(tx.getUser() != null ? tx.getUser().getFullName() : null)
                .userEmail(tx.getUser() != null ? tx.getUser().getEmail() : null)
                .actorName(tx.getActor() != null ? tx.getActor().getFullName() : null)
                .description(tx.getDescription())
                .createdAt(DisplayFormat.dateTime(tx.getCreatedAt()))
                .createdAtIso(DisplayFormat.iso(tx.getCreatedAt()))
                .build();
    }

    /** Đọc 1 dòng của WalletRepository.searchUserWallets (thứ tự cột ghi ở đó): 6 = tên tỉnh, 7 = tên phường / xã. */
    private AdminWalletResponse toAdminWalletRow(Object[] r) {
        BigDecimal balance = r[8] != null ? (BigDecimal) r[8] : BigDecimal.ZERO;
        BigDecimal locked = r[9] != null ? (BigDecimal) r[9] : BigDecimal.ZERO;
        return AdminWalletResponse.builder()
                .userId((Long) r[0])
                .fullName((String) r[1])
                .email((String) r[2])
                .phone((String) r[3])
                .role(r[4] != null ? r[4].toString() : null)
                .active((Boolean) r[5])
                .provinceName((String) r[6])
                .wardName((String) r[7])
                .balance(balance)
                .lockedBalance(locked)
                .totalBalance(balance.add(locked))
                .updatedAt(DisplayFormat.dateTime((LocalDateTime) r[10]))
                .build();
    }

    public static String depositStatusLabel(DepositStatus status) {
        return switch (status) {
            case PENDING -> "Chờ xác nhận";
            case APPROVED -> "Đã cộng ví";
            case REJECTED -> "Từ chối";
            case EXPIRED -> "Hết hạn";
        };
    }

    public static String txTypeLabel(WalletTxType type) {
        return switch (type) {
            case TOPUP -> "Nạp tiền VietQR";
            case FEE_HOLD -> "Giữ phí sàn";
            case FEE_RELEASE -> "Trả lại phí sàn";
            case PLATFORM_FEE -> "Phí sàn";
            case ADMIN_CREDIT -> "Admin nạp tiền";
            case ADMIN_DEBIT -> "Admin trừ tiền";
        };
    }

    public static String platformTxTypeLabel(PlatformTxType type) {
        return switch (type) {
            case FEE_INCOME -> "Thu phí sàn";
        };
    }
}
