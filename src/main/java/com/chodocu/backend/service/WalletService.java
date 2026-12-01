package com.chodocu.backend.service;

import com.chodocu.backend.dto.PageResponse;
import com.chodocu.backend.dto.wallet.*;
import com.chodocu.backend.entity.OrderRequest;
import com.chodocu.backend.entity.User;
import com.chodocu.backend.entity.Wallet;
import com.chodocu.backend.entity.WalletDepositRequest;
import com.chodocu.backend.entity.WalletTransaction;
import com.chodocu.backend.enums.DepositStatus;
import com.chodocu.backend.enums.WalletTxType;
import com.chodocu.backend.exception.BadRequestException;
import com.chodocu.backend.exception.ResourceNotFoundException;
import com.chodocu.backend.repository.UserRepository;
import com.chodocu.backend.repository.WalletDepositRequestRepository;
import com.chodocu.backend.repository.WalletRepository;
import com.chodocu.backend.repository.WalletTransactionRepository;
import com.chodocu.backend.util.DisplayFormat;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
@Slf4j
@Transactional(readOnly = true)
public class WalletService {

    private static final Pattern DEPOSIT_CODE_PATTERN = Pattern.compile("CDC\\d{6}", Pattern.CASE_INSENSITIVE);
    private static final int DEPOSIT_EXPIRE_MINUTES = 30;
    private static final int MAX_PAGE_SIZE = 50;

    private final WalletRepository walletRepository;
    private final WalletDepositRequestRepository depositRepository;
    private final WalletTransactionRepository walletTxRepository;
    private final UserRepository userRepository;
    private final NotificationService notificationService;

    @Value("${app.vietqr.bank-code:MB}")
    private String bankCode;

    @Value("${app.vietqr.bank-name:MB Bank}")
    private String bankName;

    @Value("${app.vietqr.account-no:8603042005}")
    private String accountNo;

    @Value("${app.vietqr.account-name:HOANG LONG NGU}")
    private String accountName;

    // ----------------------------------------------------------------
    // Xem ví & lịch sử
    // ----------------------------------------------------------------

    @Transactional
    public WalletSummaryResponse getMyWallet(String userEmail) {
        User user = findUserByEmail(userEmail);
        Wallet wallet = getOrCreateWallet(user);

        List<DepositResponse> deposits = depositRepository.findByUserIdOrderByCreatedAtDesc(user.getId())
                .stream()
                .limit(10)
                .map(this::toDepositDto)
                .toList();

        List<WalletTransactionResponse> txs = walletTxRepository.findTop50ByUserIdOrderByCreatedAtDesc(user.getId())
                .stream()
                .map(this::toTxDto)
                .toList();

        return WalletSummaryResponse.builder()
                .balance(wallet.getBalance())
                .lockedBalance(wallet.getLockedBalance())
                .bankCode(bankCode)
                .bankName(bankName)
                .accountNo(accountNo)
                .accountName(accountName)
                .pendingDeposits(deposits)
                .recentTransactions(txs)
                .build();
    }

    public List<DepositResponse> getMyDeposits(String userEmail) {
        User user = findUserByEmail(userEmail);
        return depositRepository.findByUserIdOrderByCreatedAtDesc(user.getId())
                .stream()
                .map(this::toDepositDto)
                .toList();
    }

    public List<WalletTransactionResponse> getMyTransactions(String userEmail) {
        User user = findUserByEmail(userEmail);
        return walletTxRepository.findTop50ByUserIdOrderByCreatedAtDesc(user.getId())
                .stream()
                .map(this::toTxDto)
                .toList();
    }

    // ----------------------------------------------------------------
    // Nạp tiền VietQR (người dùng)
    // ----------------------------------------------------------------

    @Transactional
    public DepositResponse createDeposit(DepositCreateRequest request, String userEmail) {
        User user = findUserByEmail(userEmail);
        getOrCreateWallet(user);

        BigDecimal amount = request.getAmount().setScale(0, java.math.RoundingMode.HALF_UP);
        LocalDateTime now = DisplayFormat.nowUtc();

        // Lưu lần 1 để lấy id sinh mã CDC000001 duy nhất
        String tempCode = "TMP" + System.nanoTime();
        WalletDepositRequest entity = WalletDepositRequest.builder()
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
                .build();

        WalletDepositRequest saved = depositRepository.save(entity);
        String code = String.format("CDC%06d", saved.getId());
        String content = code;
        String qrUrl = buildVietQrUrl(amount, content);

        saved.setDepositCode(code);
        saved.setTransferContent(content);
        saved.setQrUrl(qrUrl);
        return toDepositDto(depositRepository.save(saved));
    }

    @Transactional
    public DepositResponse confirmTransferred(Long depositId, String proofImageUrl, String userEmail) {
        User user = findUserByEmail(userEmail);
        WalletDepositRequest req = depositRepository.findById(depositId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy yêu cầu nạp tiền"));

        if (!req.getUser().getId().equals(user.getId())) {
            throw new BadRequestException("Bạn không có quyền thao tác yêu cầu nạp này");
        }
        if (req.getStatus() != DepositStatus.PENDING) {
            throw new BadRequestException("Yêu cầu nạp đã được xử lý trước đó");
        }

        req.setUserConfirmedAt(DisplayFormat.nowUtc());
        if (StringUtils.hasText(proofImageUrl)) {
            req.setProofImageUrl(proofImageUrl.trim());
        }
        return toDepositDto(depositRepository.save(req));
    }

    // ----------------------------------------------------------------
    // Duyệt nạp tiền: Admin thủ công & Webhook dự phòng (SePay/Casso)
    // ----------------------------------------------------------------

    public PageResponse<DepositResponse> getAdminDeposits(DepositStatus status, int page, int size) {
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        PageRequest pageable = PageRequest.of(Math.max(page, 0), safeSize);
        Page<WalletDepositRequest> result = (status != null)
                ? depositRepository.findByStatusOrderByCreatedAtDesc(status, pageable)
                : depositRepository.findAllByOrderByCreatedAtDesc(pageable);
        return PageResponse.of(result, this::toDepositDto);
    }

    public long countPendingDeposits() {
        return depositRepository.countByStatus(DepositStatus.PENDING);
    }

    @Transactional
    public DepositResponse approveDeposit(Long depositId, String adminNote, String adminEmail) {
        User admin = findUserByEmail(adminEmail);
        WalletDepositRequest req = depositRepository.findById(depositId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy yêu cầu nạp tiền"));

        return completeDepositInternal(req, admin, cleanNote(adminNote), null);
    }

    @Transactional
    public DepositResponse rejectDeposit(Long depositId, String adminNote, String adminEmail) {
        User admin = findUserByEmail(adminEmail);
        WalletDepositRequest req = depositRepository.findById(depositId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy yêu cầu nạp tiền"));

        if (req.getStatus() != DepositStatus.PENDING) {
            throw new BadRequestException("Yêu cầu nạp đã ở trạng thái " + req.getStatus());
        }

        String note = StringUtils.hasText(adminNote) ? adminNote.trim() : "Chưa nhận được tiền chuyển khoản khớp nội dung";
        req.setStatus(DepositStatus.REJECTED);
        req.setAdminNote(note);
        req.setApprovedBy(admin);
        req.setApprovedAt(DisplayFormat.nowUtc());

        WalletDepositRequest saved = depositRepository.save(req);
        notificationService.createNotification(
                req.getUser(),
                "WALLET_DEPOSIT_REJECTED",
                "Yêu cầu nạp tiền bị từ chối",
                "Lệnh nạp " + req.getDepositCode() + " (" + DisplayFormat.money(req.getAmount()) + ") không được duyệt. Lý do: " + note,
                req.getId()
        );
        return toDepositDto(saved);
    }

    /**
     * Endpoint dự phòng cho webhook tự động (SePay / Casso).
     * Bóc mã CDCxxxxxx từ nội dung chuyển khoản, đối chiếu số tiền và tự cộng ví idempotent.
     */
    @Transactional
    public DepositResponse processWebhookDeposit(VietQrWebhookPayload payload) {
        if (payload == null) {
            throw new BadRequestException("Payload webhook rỗng");
        }
        if (StringUtils.hasText(payload.getTransferType())
                && !"in".equalsIgnoreCase(payload.getTransferType().trim())) {
            throw new BadRequestException("Bỏ qua giao dịch tiền ra");
        }

        String ref = payload.resolveReference();
        if (StringUtils.hasText(ref) && depositRepository.existsByProviderRef(ref.trim())) {
            log.info("Webhook VietQR bỏ qua giao dịch đã xử lý: ref={}", ref);
            throw new BadRequestException("Giao dịch ngân hàng đã được xử lý trước đó");
        }

        String rawContent = payload.resolveContent();
        String code = extractDepositCode(rawContent);
        if (code == null) {
            throw new BadRequestException("Không tìm thấy mã nạp CDCxxxxxx trong nội dung chuyển khoản");
        }

        WalletDepositRequest req = depositRepository.findByDepositCodeIgnoreCase(code)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy lệnh nạp " + code));

        BigDecimal receivedAmount = payload.resolveAmount();
        if (receivedAmount == null || receivedAmount.compareTo(req.getAmount()) < 0) {
            throw new BadRequestException("Số tiền chuyển khoản (" + receivedAmount + ") nhỏ hơn số tiền yêu cầu (" + req.getAmount() + ")");
        }

        return completeDepositInternal(req, null, "Tự động duyệt qua webhook VietQR", StringUtils.hasText(ref) ? ref.trim() : null);
    }

    private DepositResponse completeDepositInternal(
            WalletDepositRequest req,
            User admin,
            String note,
            String providerRef
    ) {
        if (req.getStatus() == DepositStatus.APPROVED) {
            return toDepositDto(req);
        }
        if (req.getStatus() != DepositStatus.PENDING) {
            throw new BadRequestException("Chỉ duyệt được yêu cầu đang Chờ duyệt");
        }

        Wallet wallet = getOrCreateWalletForUpdate(req.getUser());
        BigDecimal before = wallet.getBalance();
        BigDecimal after = before.add(req.getAmount());
        wallet.setBalance(after);
        walletRepository.save(wallet);

        walletTxRepository.save(WalletTransaction.builder()
                .user(req.getUser())
                .type(WalletTxType.TOPUP)
                .amount(req.getAmount())
                .balanceBefore(before)
                .balanceAfter(after)
                .referenceType("DEPOSIT")
                .referenceId(req.getId())
                .description("Nạp tiền VietQR (" + req.getDepositCode() + ")")
                .build());

        req.setStatus(DepositStatus.APPROVED);
        req.setAdminNote(note);
        req.setApprovedBy(admin);
        req.setApprovedAt(DisplayFormat.nowUtc());
        if (providerRef != null) {
            req.setProviderRef(providerRef);
        }
        WalletDepositRequest saved = depositRepository.save(req);

        notificationService.createNotification(
                req.getUser(),
                "WALLET_DEPOSIT_APPROVED",
                "Nạp tiền vào ví thành công!",
                "Ví của bạn vừa được cộng " + DisplayFormat.money(req.getAmount())
                        + " (mã " + req.getDepositCode() + "). Số dư hiện tại: " + DisplayFormat.money(after),
                req.getId()
        );
        return toDepositDto(saved);
    }

    // ----------------------------------------------------------------
    // Nghiệp vụ Ví cho Đơn hàng (Phương án A: CASH / WALLET Escrow)
    // ----------------------------------------------------------------

    /** Tạm giữ tiền trong ví người mua khi đặt mua bằng ví (Escrow). */
    @Transactional
    public void lockForOrder(User buyer, OrderRequest order, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) return;

        Wallet wallet = getOrCreateWalletForUpdate(buyer);
        if (wallet.getBalance().compareTo(amount) < 0) {
            throw new BadRequestException(
                    "Số dư ví không đủ (" + DisplayFormat.money(wallet.getBalance())
                            + "). Cần " + DisplayFormat.money(amount) + " để đặt mua bằng ví, vui lòng nạp thêm.");
        }

        BigDecimal before = wallet.getBalance();
        BigDecimal after = before.subtract(amount);
        wallet.setBalance(after);
        wallet.setLockedBalance(wallet.getLockedBalance().add(amount));
        walletRepository.save(wallet);

        walletTxRepository.save(WalletTransaction.builder()
                .user(buyer)
                .type(WalletTxType.ORDER_LOCK)
                .amount(amount.negate())
                .balanceBefore(before)
                .balanceAfter(after)
                .referenceType("ORDER")
                .referenceId(order.getId())
                .description("Tạm giữ tiền thanh toán đơn " + order.getOrderCode() + " (Escrow)")
                .build());
    }

    /** Hoàn tiền tạm giữ về số dư khả dụng của người mua khi đơn WALLET bị hủy / từ chối. */
    @Transactional
    public void unlockForOrder(User buyer, OrderRequest order, BigDecimal amount, String reason) {
        if (amount == null || amount.signum() <= 0) return;

        Wallet wallet = getOrCreateWalletForUpdate(buyer);
        BigDecimal toRelease = wallet.getLockedBalance().min(amount);
        if (toRelease.signum() <= 0) return;

        BigDecimal before = wallet.getBalance();
        BigDecimal after = before.add(toRelease);
        wallet.setLockedBalance(wallet.getLockedBalance().subtract(toRelease));
        wallet.setBalance(after);
        walletRepository.save(wallet);

        walletTxRepository.save(WalletTransaction.builder()
                .user(buyer)
                .type(WalletTxType.ORDER_UNLOCK)
                .amount(toRelease)
                .balanceBefore(before)
                .balanceAfter(after)
                .referenceType("ORDER")
                .referenceId(order.getId())
                .description("Hoàn tiền tạm giữ đơn " + order.getOrderCode()
                        + (StringUtils.hasText(reason) ? " (" + reason + ")" : ""))
                .build());
    }

    /** Giải ngân đơn WALLET khi hoàn tất: trừ tiền tạm giữ của người mua, cộng tiền (sau phí) cho người bán. */
    @Transactional
    public void settleWalletOrder(OrderRequest order) {
        BigDecimal buyerPaid = order.getFinalBuyerAmount() != null ? order.getFinalBuyerAmount() : order.getOfferedPrice();
        BigDecimal sellerReceive = order.getFinalSellerAmount() != null ? order.getFinalSellerAmount() : order.getOfferedPrice();
        BigDecimal fee = order.getPlatformFeeAmount() != null ? order.getPlatformFeeAmount() : BigDecimal.ZERO;

        // 1. Chốt trừ khỏi lockedBalance của người mua
        if (buyerPaid.signum() > 0) {
            Wallet buyerWallet = getOrCreateWalletForUpdate(order.getBuyer());
            BigDecimal deductLocked = buyerWallet.getLockedBalance().min(buyerPaid);
            buyerWallet.setLockedBalance(buyerWallet.getLockedBalance().subtract(deductLocked));
            walletRepository.save(buyerWallet);

            walletTxRepository.save(WalletTransaction.builder()
                    .user(order.getBuyer())
                    .type(WalletTxType.ORDER_PAY)
                    .amount(BigDecimal.ZERO) // đã trừ balance lúc ORDER_LOCK
                    .balanceBefore(buyerWallet.getBalance())
                    .balanceAfter(buyerWallet.getBalance())
                    .referenceType("ORDER")
                    .referenceId(order.getId())
                    .description("Thanh toán hoàn tất đơn " + order.getOrderCode() + " (" + DisplayFormat.money(buyerPaid) + ")")
                    .build());
        }

        // 2. Cộng tiền thực nhận vào ví người bán
        if (sellerReceive.signum() > 0) {
            Wallet sellerWallet = getOrCreateWalletForUpdate(order.getSeller());
            BigDecimal before = sellerWallet.getBalance();
            BigDecimal after = before.add(sellerReceive);
            sellerWallet.setBalance(after);
            walletRepository.save(sellerWallet);

            String feeInfo = fee.signum() > 0 ? " (đã trừ phí sàn " + DisplayFormat.money(fee) + ")" : "";
            walletTxRepository.save(WalletTransaction.builder()
                    .user(order.getSeller())
                    .type(WalletTxType.ORDER_RECEIVE)
                    .amount(sellerReceive)
                    .balanceBefore(before)
                    .balanceAfter(after)
                    .referenceType("ORDER")
                    .referenceId(order.getId())
                    .description("Nhận tiền bán hàng đơn " + order.getOrderCode() + feeInfo)
                    .build());
        }
    }

    /** Kiểm tra ví người bán có đủ phí sàn cho đơn CASH không (dùng lúc chấp nhận / hoàn tất). */
    public void ensureSufficientFeeForCashOrder(OrderRequest order) {
        BigDecimal sellerFee = resolveCashSellerFee(order);
        if (sellerFee.signum() <= 0) return;

        Wallet sellerWallet = walletRepository.findByUserId(order.getSeller().getId()).orElse(null);
        BigDecimal balance = sellerWallet != null ? sellerWallet.getBalance() : BigDecimal.ZERO;
        if (balance.compareTo(sellerFee) < 0) {
            throw new BadRequestException(
                    "Ví người bán không đủ phí nền tảng (" + DisplayFormat.money(sellerFee)
                            + "). Số dư hiện tại: " + DisplayFormat.money(balance) + ". Vui lòng nạp thêm vào ví.");
        }
    }

    /** Trừ phí nền tảng vào ví người bán khi đơn thanh toán TIỀN MẶT (CASH) hoàn tất. */
    @Transactional
    public void deductCashOrderFee(OrderRequest order) {
        BigDecimal sellerFee = resolveCashSellerFee(order);
        if (sellerFee.signum() <= 0) return;

        Wallet sellerWallet = getOrCreateWalletForUpdate(order.getSeller());
        if (sellerWallet.getBalance().compareTo(sellerFee) < 0) {
            throw new BadRequestException(
                    "Ví người bán không đủ phí nền tảng (" + DisplayFormat.money(sellerFee)
                            + "). Vui lòng nạp tiền vào ví trước khi hoàn tất đơn.");
        }

        BigDecimal before = sellerWallet.getBalance();
        BigDecimal after = before.subtract(sellerFee);
        sellerWallet.setBalance(after);
        walletRepository.save(sellerWallet);

        walletTxRepository.save(WalletTransaction.builder()
                .user(order.getSeller())
                .type(WalletTxType.PLATFORM_FEE)
                .amount(sellerFee.negate())
                .balanceBefore(before)
                .balanceAfter(after)
                .referenceType("ORDER")
                .referenceId(order.getId())
                .description("Thu phí nền tảng đơn tiền mặt " + order.getOrderCode())
                .build());
    }

    private BigDecimal resolveCashSellerFee(OrderRequest order) {
        BigDecimal fee = order.getPlatformFeeAmount();
        if (fee == null || fee.signum() <= 0) return BigDecimal.ZERO;
        String payer = order.getFeePayer() != null ? order.getFeePayer().toUpperCase(Locale.ROOT) : "SELLER";
        return switch (payer) {
            case "BUYER" -> BigDecimal.ZERO;
            case "SPLIT" -> fee.divide(BigDecimal.valueOf(2), 0, java.math.RoundingMode.HALF_UP);
            default -> fee;
        };
    }

    // ----------------------------------------------------------------
    // Helper
    // ----------------------------------------------------------------

    private Wallet getOrCreateWallet(User user) {
        return walletRepository.findByUserId(user.getId())
                .orElseGet(() -> walletRepository.save(Wallet.builder()
                        .user(user)
                        .balance(BigDecimal.ZERO)
                        .lockedBalance(BigDecimal.ZERO)
                        .build()));
    }

    private Wallet getOrCreateWalletForUpdate(User user) {
        return walletRepository.findByUserIdForUpdate(user.getId())
                .orElseGet(() -> {
                    walletRepository.saveAndFlush(Wallet.builder()
                            .user(user)
                            .balance(BigDecimal.ZERO)
                            .lockedBalance(BigDecimal.ZERO)
                            .build());
                    return walletRepository.findByUserIdForUpdate(user.getId())
                            .orElseThrow(() -> new ResourceNotFoundException("Không khởi tạo được ví"));
                });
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

    private String cleanNote(String note) {
        if (!StringUtils.hasText(note)) return null;
        String trimmed = note.trim();
        return trimmed.length() > 500 ? trimmed.substring(0, 500) : trimmed;
    }

    private User findUserByEmail(String email) {
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy người dùng"));
    }

    private DepositResponse toDepositDto(WalletDepositRequest d) {
        return DepositResponse.builder()
                .id(d.getId())
                .userId(d.getUser().getId())
                .userName(d.getUser().getFullName())
                .userEmail(d.getUser().getEmail())
                .depositCode(d.getDepositCode())
                .amount(d.getAmount())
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
                .userConfirmedAt(DisplayFormat.dateTime(d.getUserConfirmedAt()))
                .approvedAt(DisplayFormat.dateTime(d.getApprovedAt()))
                .expiresAt(DisplayFormat.dateTime(d.getExpiresAt()))
                .createdAt(DisplayFormat.dateTime(d.getCreatedAt()))
                .createdAtIso(DisplayFormat.iso(d.getCreatedAt()))
                .expiresAtIso(DisplayFormat.iso(d.getExpiresAt()))
                .build();
    }

    private WalletTransactionResponse toTxDto(WalletTransaction tx) {
        return WalletTransactionResponse.builder()
                .id(tx.getId())
                .type(tx.getType().name())
                .typeLabel(txTypeLabel(tx.getType()))
                .amount(tx.getAmount())
                .balanceBefore(tx.getBalanceBefore())
                .balanceAfter(tx.getBalanceAfter())
                .referenceType(tx.getReferenceType())
                .referenceId(tx.getReferenceId())
                .description(tx.getDescription())
                .createdAt(DisplayFormat.dateTime(tx.getCreatedAt()))
                .createdAtIso(DisplayFormat.iso(tx.getCreatedAt()))
                .build();
    }

    private String depositStatusLabel(DepositStatus status) {
        return switch (status) {
            case PENDING -> "Chờ xác nhận";
            case APPROVED -> "Đã cộng ví";
            case REJECTED -> "Từ chối";
            case EXPIRED -> "Hết hạn";
        };
    }

    private String txTypeLabel(WalletTxType type) {
        return switch (type) {
            case TOPUP -> "Nạp tiền VietQR";
            case ORDER_LOCK -> "Tạm giữ đơn hàng";
            case ORDER_UNLOCK -> "Hoàn tiền tạm giữ";
            case ORDER_PAY -> "Thanh toán đơn hàng";
            case ORDER_RECEIVE -> "Nhận tiền bán hàng";
            case PLATFORM_FEE -> "Phí nền tảng";
            case REFUND -> "Hoàn tiền";
        };
    }
}
