package com.chodocu.backend.service;

import com.chodocu.backend.dto.PageResponse;
import com.chodocu.backend.dto.admin.FeeCalculationResponse;
import com.chodocu.backend.dto.admin.FeeTierDto;
import com.chodocu.backend.dto.admin.FinancialSummaryResponse;
import com.chodocu.backend.dto.admin.PlatformSettingDto;
import com.chodocu.backend.dto.admin.TransactionResponse;
import com.chodocu.backend.entity.PlatformFeeTier;
import com.chodocu.backend.entity.PlatformSetting;
import com.chodocu.backend.entity.User;
import com.chodocu.backend.exception.BadRequestException;
import com.chodocu.backend.exception.ResourceNotFoundException;
import com.chodocu.backend.repository.PlatformFeeTierRepository;
import com.chodocu.backend.repository.PlatformSettingRepository;
import com.chodocu.backend.repository.TransactionRepository;
import com.chodocu.backend.repository.UserRepository;
import com.chodocu.backend.util.DisplayFormat;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Cài đặt hệ thống và cách tính phí sàn.
 * Sàn chỉ là trung gian: người mua trả tiền trực tiếp cho người bán, sàn thu phí theo % của NGƯỜI BÁN khi đơn hoàn tất.
 * Phí = giá × tỷ lệ (bậc phí đang bật khớp giá, hoặc platform_fee_rate) -> làm tròn theo fee_round_step
 * -> kẹp trong min_platform_fee / max_platform_fee (không vượt giá đơn); fee_enabled = false -> phí 0.
 * Bên chịu phí luôn là người bán (cài đặt fee_payer đã bỏ); ví không rút tiền (min_withdraw_amount đã bỏ).
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PlatformSettingService {

    private static final long CACHE_TTL_MS = 5 * 60_000L; // 5 phút, tự làm mới ngay khi admin cập nhật
    private static final int MAX_PAGE_SIZE = 50;

    private final PlatformSettingRepository settingRepository;
    private final PlatformFeeTierRepository feeTierRepository;
    private final TransactionRepository transactionRepository;
    private final UserRepository userRepository;

    public static final String FEE_RATE = "platform_fee_rate";
    public static final String MIN_FEE = "min_platform_fee";
    public static final String MAX_FEE = "max_platform_fee";
    public static final String FEE_ENABLED = "fee_enabled";
    public static final String FEE_ROUND_STEP = "fee_round_step";
    /** Số dư ví khả dụng tối thiểu để được đăng bài bán (VNĐ). 0 = tắt. */
    public static final String MIN_WALLET_BALANCE_TO_POST = "min_wallet_balance_to_post";
    /** Tự hủy đơn PENDING sau N giờ người bán không phản hồi. 0 = tắt. */
    public static final String ORDER_AUTO_CANCEL_HOURS = "order_auto_cancel_hours";

    /** Bên chịu phí sàn: luôn là người bán. */
    public static final String FEE_PAYER_SELLER = "SELLER";

    /**
     * Cài đặt đã bỏ: không được tạo / sửa qua API, bị ẩn khỏi danh sách và không ảnh hưởng cách tính phí
     * (dòng còn sót trong DB cũ bị bỏ qua; wallet_v3_direct_payment_migration.sql xóa hẳn).
     */
    private static final Map<String, String> REMOVED_SETTINGS = Map.of(
            "fee_payer", "Cài đặt \"fee_payer\" đã bỏ: phí sàn luôn do người bán chịu "
                    + "(giữ khi chấp nhận đơn, trừ vào ví người bán khi đơn hoàn tất).",
            "min_withdraw_amount", "Cài đặt \"min_withdraw_amount\" đã bỏ: ví không hỗ trợ rút tiền, "
                    + "chỉ dùng để nạp tiền, đủ điều kiện đăng tin và trả phí sàn."
    );

    private static final BigDecimal DEFAULT_MIN_WALLET_BALANCE_TO_POST = new BigDecimal("50000");
    private static final int DEFAULT_ORDER_AUTO_CANCEL_HOURS = 72;
    private static final BigDecimal MAX_MONEY_SETTING = new BigDecimal("100000000");

    private volatile Map<String, String> cachedSettings;
    private volatile long settingsExpireAt;

    private volatile List<PlatformFeeTier> cachedActiveTiers;
    private volatile long tiersExpireAt;

    public void invalidateCache() {
        cachedSettings = null;
        settingsExpireAt = 0;
        cachedActiveTiers = null;
        tiersExpireAt = 0;
    }

    private Map<String, String> settingsMap() {
        long now = System.currentTimeMillis();
        Map<String, String> map = cachedSettings;
        if (map == null || now >= settingsExpireAt) {
            Map<String, String> fresh = settingRepository.findAll().stream()
                    .collect(Collectors.toUnmodifiableMap(PlatformSetting::getKey, PlatformSetting::getValue, (a, b) -> b));
            cachedSettings = fresh;
            settingsExpireAt = now + CACHE_TTL_MS;
            return fresh;
        }
        return map;
    }

    private List<PlatformFeeTier> activeTiers() {
        long now = System.currentTimeMillis();
        List<PlatformFeeTier> list = cachedActiveTiers;
        if (list == null || now >= tiersExpireAt) {
            List<PlatformFeeTier> fresh = List.copyOf(feeTierRepository.findByActiveTrueOrderByPriorityDesc());
            cachedActiveTiers = fresh;
            tiersExpireAt = now + CACHE_TTL_MS;
            return fresh;
        }
        return list;
    }

    private String getSettingValue(String key) {
        return settingsMap().get(key);
    }

    public BigDecimal getCurrentFeeRate() {
        String v = getSettingValue(FEE_RATE);
        return v != null ? new BigDecimal(v) : new BigDecimal("0.05");
    }

    public BigDecimal getMinFee() {
        String v = getSettingValue(MIN_FEE);
        return v != null ? new BigDecimal(v) : new BigDecimal("2000");
    }

    /** Trả về 0 nếu admin đặt "không giới hạn". */
    public BigDecimal getMaxFee() {
        String v = getSettingValue(MAX_FEE);
        return v != null ? new BigDecimal(v) : new BigDecimal("50000");
    }

    public boolean isFeeEnabled() {
        String v = getSettingValue(FEE_ENABLED);
        return v == null || Boolean.parseBoolean(v);
    }

    public BigDecimal getRoundStep() {
        String v = getSettingValue(FEE_ROUND_STEP);
        return v != null ? new BigDecimal(v) : new BigDecimal("1000");
    }

    public boolean isPostApprovalRequired() {
        String v = getSettingValue("post_require_approval");
        return v == null || Boolean.parseBoolean(v);
    }

    /** Số dư khả dụng tối thiểu để đăng bài bán; 0 = không yêu cầu. */
    public BigDecimal getMinWalletBalanceToPost() {
        return moneySetting(MIN_WALLET_BALANCE_TO_POST, DEFAULT_MIN_WALLET_BALANCE_TO_POST);
    }

    /** Số giờ trước khi đơn PENDING tự hủy; 0 = tắt. */
    public int getOrderAutoCancelHours() {
        String v = getSettingValue(ORDER_AUTO_CANCEL_HOURS);
        if (v == null) return DEFAULT_ORDER_AUTO_CANCEL_HOURS;
        try {
            return Math.max(0, Integer.parseInt(v.trim()));
        } catch (NumberFormatException e) {
            return DEFAULT_ORDER_AUTO_CANCEL_HOURS;
        }
    }

    /** Đọc 1 cài đặt tiền: giá trị hỏng (sửa tay trong DB) thì dùng mặc định thay vì lỗi 500. */
    private BigDecimal moneySetting(String key, BigDecimal defaultValue) {
        String v = getSettingValue(key);
        if (v == null) return defaultValue;
        try {
            BigDecimal parsed = new BigDecimal(v.trim()).setScale(0, RoundingMode.HALF_UP);
            return parsed.signum() < 0 ? BigDecimal.ZERO : parsed;
        } catch (NumberFormatException | ArithmeticException e) {
            return defaultValue;
        }
    }

    /** Bậc phí áp dụng cho giá trị đơn, null nếu dùng tỷ lệ cơ bản. */
    public PlatformFeeTier resolveTier(BigDecimal amount) {
        if (amount == null) return null;
        return activeTiers().stream()
                .filter(t -> t.matches(amount))
                .findFirst()
                .orElse(null);
    }

    /** Tỷ lệ phí hiện hành cho một đơn cụ thể (ưu tiên bậc phí). */
    public BigDecimal resolveFeeRate(BigDecimal amount) {
        PlatformFeeTier tier = resolveTier(amount);
        return tier != null ? tier.getFeeRate() : getCurrentFeeRate();
    }

    /** Tính nhanh số tiền phí sàn. */
    public BigDecimal calculatePlatformFee(BigDecimal amount) {
        return calculate(amount).getPlatformFeeAmount();
    }

    /**
     * Tính đầy đủ: tỷ lệ, phí sàn, tiền người bán nhận, tiền người mua trả.
     * Quy tắc: ưu tiên bậc phí -> % cơ bản -> làm tròn theo bước -> min/max (không vượt giá đơn).
     * Phí luôn do người bán chịu: người mua trả đúng giá đơn, người bán thực nhận = giá - phí.
     */
    public FeeCalculationResponse calculate(BigDecimal amount) {
        BigDecimal safeAmount = amount != null ? amount : BigDecimal.ZERO;
        boolean enabled = isFeeEnabled();
        PlatformFeeTier tier = resolveTier(safeAmount);
        BigDecimal rate = tier != null ? tier.getFeeRate() : getCurrentFeeRate();

        BigDecimal fee = BigDecimal.ZERO;
        if (enabled) {
            fee = safeAmount.multiply(rate);

            BigDecimal step = getRoundStep();
            if (step != null && step.compareTo(BigDecimal.ZERO) > 0) {
                fee = fee.divide(step, 0, RoundingMode.HALF_UP).multiply(step);
            } else {
                fee = fee.setScale(0, RoundingMode.HALF_UP);
            }

            BigDecimal minFee = getMinFee();
            BigDecimal maxFee = getMaxFee();
            if (fee.compareTo(minFee) < 0) fee = minFee;
            if (maxFee != null && maxFee.compareTo(BigDecimal.ZERO) > 0 && fee.compareTo(maxFee) > 0) fee = maxFee;
            if (fee.compareTo(safeAmount) > 0) fee = safeAmount; // không thu quá giá trị đơn
        }

        return FeeCalculationResponse.builder()
                .orderAmount(safeAmount)
                .feeRate(rate)
                .feeRatePercent(rate.multiply(BigDecimal.valueOf(100)).stripTrailingZeros().toPlainString())
                .platformFeeAmount(fee)
                .sellerReceiveAmount(safeAmount.subtract(fee))
                .buyerPayAmount(safeAmount)
                .feePayer(FEE_PAYER_SELLER)
                .appliedTierName(tier != null ? tier.getName() : "Tỷ lệ cơ bản")
                .feeEnabled(enabled)
                .build();
    }

    public List<PlatformSettingDto> getAllSettings() {
        return settingRepository.findAllWithUpdatedBy().stream()
                .filter(s -> !isRemovedSetting(s.getKey()))
                .map(this::toDto)
                .collect(Collectors.toList());
    }

    @Transactional
    public PlatformSettingDto updateSetting(String key, String value, String adminEmail) {
        if (isRemovedSetting(key)) {
            throw new BadRequestException(REMOVED_SETTINGS.get(key.trim().toLowerCase(Locale.ROOT)));
        }
        User admin = userRepository.findByEmail(adminEmail)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy admin"));
        validateSetting(key, value);

        PlatformSetting setting = settingRepository.findByKey(key)
                .orElse(PlatformSetting.builder().key(key).build());
        setting.setValue(value.trim());
        setting.setUpdatedBy(admin);
        PlatformSetting saved = settingRepository.save(setting);
        invalidateCache();
        invalidateCacheAfterCommit();
        return toDto(saved);
    }

    /**
     * Xóa cache thêm 1 lần sau khi commit: nếu có request đọc lại giá trị cũ trong lúc transaction
     * chưa commit thì cache không bị "kẹt" giá trị cũ suốt 5 phút.
     */
    private void invalidateCacheAfterCommit() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    invalidateCache();
                }
            });
        }
    }

    /** Cài đặt đã bỏ (fee_payer, min_withdraw_amount), so khớp không phân biệt hoa thường. */
    private static boolean isRemovedSetting(String key) {
        return key != null && REMOVED_SETTINGS.containsKey(key.trim().toLowerCase(Locale.ROOT));
    }

    private void validateSetting(String key, String value) {
        if (value == null || value.isBlank()) {
            throw new BadRequestException("Giá trị cài đặt không được để trống");
        }
        try {
            switch (key) {
                case FEE_RATE -> {
                    BigDecimal rate = new BigDecimal(value);
                    if (rate.compareTo(BigDecimal.ZERO) < 0 || rate.compareTo(BigDecimal.ONE) > 0) {
                        throw new BadRequestException("Tỷ lệ phí phải nằm trong khoảng 0 - 1 (0.05 = 5%)");
                    }
                }
                case MIN_FEE, MAX_FEE, FEE_ROUND_STEP -> {
                    if (new BigDecimal(value).compareTo(BigDecimal.ZERO) < 0) {
                        throw new BadRequestException("Giá trị tiền không được âm");
                    }
                }
                case MIN_WALLET_BALANCE_TO_POST -> {
                    BigDecimal amount = new BigDecimal(value.trim());
                    if (amount.signum() < 0 || amount.compareTo(MAX_MONEY_SETTING) > 0
                            || amount.stripTrailingZeros().scale() > 0) {
                        throw new BadRequestException("Số tiền phải là số nguyên từ 0 đến 100.000.000 (VNĐ)");
                    }
                }
                case ORDER_AUTO_CANCEL_HOURS -> {
                    int hours = Integer.parseInt(value.trim());
                    if (hours < 0 || hours > 720) {
                        throw new BadRequestException("Số giờ tự hủy đơn phải từ 0 (tắt) đến 720");
                    }
                }
                case FEE_ENABLED, "post_require_approval" -> {
                    if (!"true".equalsIgnoreCase(value) && !"false".equalsIgnoreCase(value)) {
                        throw new BadRequestException("Giá trị phải là true hoặc false");
                    }
                }
                default -> { /* setting văn bản tự do */ }
            }
        } catch (NumberFormatException e) {
            throw new BadRequestException("Giá trị không phải số hợp lệ: " + value);
        }
    }

    private PlatformSettingDto toDto(PlatformSetting s) {
        return PlatformSettingDto.builder()
                .key(s.getKey())
                .value(s.getValue())
                .description(s.getDescription())
                .updatedAt(DisplayFormat.dateTime(s.getUpdatedAt()))
                .updatedBy(s.getUpdatedBy() != null ? s.getUpdatedBy().getFullName() : null)
                .build();
    }

    // ================= FEE TIERS (admin CRUD) =================

    public List<FeeTierDto> getAllFeeTiers() {
        return feeTierRepository.findAllByOrderByPriorityDesc().stream()
                .map(this::toTierDto)
                .collect(Collectors.toList());
    }

    @Transactional
    public FeeTierDto saveFeeTier(Long id, FeeTierDto dto) {
        if (dto.getName() == null || dto.getName().isBlank()) {
            throw new BadRequestException("Tên bậc phí không được để trống");
        }
        if (dto.getFeeRate() == null || dto.getFeeRate().compareTo(BigDecimal.ZERO) < 0
                || dto.getFeeRate().compareTo(BigDecimal.ONE) > 0) {
            throw new BadRequestException("Tỷ lệ phí phải nằm trong khoảng 0 - 1");
        }
        PlatformFeeTier tier = id != null
                ? feeTierRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bậc phí"))
                : new PlatformFeeTier();

        tier.setName(dto.getName().trim());
        tier.setMinAmount(dto.getMinAmount() != null ? dto.getMinAmount() : BigDecimal.ZERO);
        tier.setMaxAmount(dto.getMaxAmount());
        tier.setFeeRate(dto.getFeeRate());
        tier.setActive(dto.getActive() == null || dto.getActive());
        tier.setPriority(dto.getPriority() != null ? dto.getPriority() : 0);

        if (tier.getMaxAmount() != null && tier.getMaxAmount().compareTo(tier.getMinAmount()) < 0) {
            throw new BadRequestException("Giá trị 'đến' phải lớn hơn hoặc bằng giá trị 'từ'");
        }
        PlatformFeeTier saved = feeTierRepository.save(tier);
        invalidateCache();
        return toTierDto(saved);
    }

    @Transactional
    public void deleteFeeTier(Long id) {
        PlatformFeeTier tier = feeTierRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bậc phí"));
        // Chỉ tắt thay vì xóa để giữ lịch sử đối chiếu
        tier.setActive(false);
        feeTierRepository.save(tier);
        invalidateCache();
    }

    private FeeTierDto toTierDto(PlatformFeeTier t) {
        return FeeTierDto.builder()
                .id(t.getId())
                .name(t.getName())
                .minAmount(t.getMinAmount())
                .maxAmount(t.getMaxAmount())
                .feeRate(t.getFeeRate())
                .active(t.getActive())
                .priority(t.getPriority())
                .build();
    }

    // ================= TÀI CHÍNH & GIAO DỊCH =================

    public PageResponse<TransactionResponse> getTransactionsPage(int page, int size) {
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        Page<Object[]> rows = transactionRepository.findTransactionRows(PageRequest.of(Math.max(page, 0), safeSize));
        return PageResponse.of(rows, this::mapTransactionRow);
    }

    public FinancialSummaryResponse getFinancialSummary(int page, int size) {
        PageResponse<TransactionResponse> txPage = getTransactionsPage(page, size);

        List<Object[]> totalsRows = transactionRepository.getFinancialTotals();
        long completedCount = 0L;
        BigDecimal totalValue = BigDecimal.ZERO;
        BigDecimal totalFees = BigDecimal.ZERO;
        if (!totalsRows.isEmpty()) {
            Object[] r = totalsRows.get(0);
            completedCount = r[0] != null ? ((Number) r[0]).longValue() : 0L;
            totalValue = r[1] != null ? (BigDecimal) r[1] : BigDecimal.ZERO;
            totalFees = r[2] != null ? (BigDecimal) r[2] : BigDecimal.ZERO;
        }

        Map<String, FeeCalculationResponse> previews = new LinkedHashMap<>();
        previews.put("50k", calculate(new BigDecimal("50000")));
        previews.put("500k", calculate(new BigDecimal("500000")));
        previews.put("2m", calculate(new BigDecimal("2000000")));

        return FinancialSummaryResponse.builder()
                .totalTransactionValue(totalValue)
                .totalPlatformFees(totalFees)
                .totalCompletedOrders(completedCount)
                .currentFeeRate(getCurrentFeeRate())
                .minFee(getMinFee())
                .maxFee(getMaxFee())
                .roundStep(getRoundStep())
                .feePayer(FEE_PAYER_SELLER)
                .feeEnabled(isFeeEnabled())
                .recentTransactions(txPage.getContent())
                .transactionsPage(txPage)
                .feeTiers(getAllFeeTiers())
                .feePreviews(previews)
                .build();
    }

    private TransactionResponse mapTransactionRow(Object[] r) {
        return TransactionResponse.builder()
                .id((Long) r[0])
                .orderId((Long) r[1])
                .productTitle((String) r[2])
                .buyerName((String) r[3])
                .sellerName((String) r[4])
                .transactionAmount((BigDecimal) r[5])
                .platformFeeRate((BigDecimal) r[6])
                .platformFeeAmount((BigDecimal) r[7])
                .sellerReceiveAmount((BigDecimal) r[8])
                .createdAt(DisplayFormat.dateTime((LocalDateTime) r[9]))
                .refunded(Boolean.TRUE.equals(r[10]))
                .orderCode((String) r[11])
                .paymentMethod(r[12] != null ? r[12].toString() : "CASH")
                .build();
    }
}
