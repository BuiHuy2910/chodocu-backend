package com.chodocu.backend.service;

import com.chodocu.backend.enums.OrderStatus;
import com.chodocu.backend.repository.OrderRequestRepository;
import com.chodocu.backend.util.DisplayFormat;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Job nền định kỳ (chỉ chạy khi SchedulingConfig được bật — app.jobs.enabled, mặc định bật).
 *
 * - Hết hạn lệnh nạp: mã VietQR quá {@link WalletService#DEPOSIT_EXPIRE_MINUTES} phút mà người dùng
 *   chưa báo "đã chuyển" -> EXPIRED (admin vẫn duyệt được nếu tiền thực sự về).
 * - Tự hủy đơn PENDING quá order_auto_cancel_hours giờ (0 = tắt). Đơn chờ duyệt chưa giữ phí sàn nên không có
 *   tiền phải trả lại; đơn đã chấp nhận (đang giữ phí) không bị job đụng tới.
 *
 * Mỗi đơn được hủy trong transaction riêng: một đơn lỗi không làm hỏng cả lô.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MaintenanceJobs {

    static final int AUTO_CANCEL_BATCH = 50;

    private final WalletService walletService;
    private final OrderService orderService;
    private final OrderRequestRepository orderRepository;
    private final PlatformSettingService platformSettingService;

    @Scheduled(initialDelayString = "${app.jobs.deposit-expiry.initial-delay-ms:30000}",
            fixedDelayString = "${app.jobs.deposit-expiry.delay-ms:60000}")
    public void expireStaleDeposits() {
        try {
            int expired = walletService.expireStaleDeposits();
            if (expired > 0) {
                log.info("Đã chuyển {} lệnh nạp quá hạn sang EXPIRED", expired);
            }
        } catch (RuntimeException e) {
            log.warn("Job hết hạn lệnh nạp lỗi: {}", e.getMessage());
        }
    }

    @Scheduled(initialDelayString = "${app.jobs.order-auto-cancel.initial-delay-ms:120000}",
            fixedDelayString = "${app.jobs.order-auto-cancel.delay-ms:600000}")
    public void autoCancelStalePendingOrders() {
        try {
            int cancelled = runAutoCancel();
            if (cancelled > 0) {
                log.info("Đã tự hủy {} đơn PENDING quá hạn", cancelled);
            }
        } catch (RuntimeException e) {
            log.warn("Job tự hủy đơn quá hạn lỗi: {}", e.getMessage());
        }
    }

    /** Một lượt quét (tối đa {@link #AUTO_CANCEL_BATCH} đơn). Trả về số đơn đã hủy. */
    public int runAutoCancel() {
        int hours = platformSettingService.getOrderAutoCancelHours();
        if (hours <= 0) {
            return 0;
        }
        LocalDateTime before = DisplayFormat.nowUtc().minusHours(hours);
        List<Long> ids = orderRepository.findIdsByStatusCreatedBefore(
                OrderStatus.PENDING, before, PageRequest.of(0, AUTO_CANCEL_BATCH));
        int cancelled = 0;
        for (Long id : ids) {
            try {
                if (orderService.autoCancelStalePending(id, hours)) {
                    cancelled++;
                }
            } catch (RuntimeException e) {
                log.warn("Không tự hủy được đơn #{}: {}", id, e.getMessage());
            }
        }
        return cancelled;
    }
}
