package com.chodocu.backend.controller;

import com.chodocu.backend.dto.ApiResponse;
import com.chodocu.backend.dto.wallet.DepositResponse;
import com.chodocu.backend.dto.wallet.VietQrWebhookPayload;
import com.chodocu.backend.service.WalletService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

/**
 * Endpoint dự phòng cho webhook tự động (SePay / Casso / ngân hàng).
 * - Tạm thời ở chế độ duyệt thủ công: nếu chưa đặt biến môi trường VIETQR_WEBHOOK_SECRET
 *   thì endpoint sẽ từ chối (503) để tránh người ngoài tự gọi cộng tiền.
 * - Khi cần bật tự động: đặt VIETQR_WEBHOOK_SECRET và trỏ SePay/Casso về POST /api/webhooks/vietqr
 *   kèm header "X-Webhook-Secret: <secret>" hoặc "Authorization: Apikey <secret>".
 */
@RestController
@RequestMapping("/api/webhooks")
@RequiredArgsConstructor
@Slf4j
public class WebhookController {

    private final WalletService walletService;

    @Value("${app.vietqr.webhook-secret:}")
    private String webhookSecret;

    @PostMapping("/vietqr")
    public ResponseEntity<ApiResponse<DepositResponse>> handleVietQrWebhook(
            @RequestHeader(value = "X-Webhook-Secret", required = false) String headerSecret,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody VietQrWebhookPayload payload
    ) {
        if (!StringUtils.hasText(webhookSecret)) {
            log.warn("Nhận webhook VietQR nhưng chưa cấu hình VIETQR_WEBHOOK_SECRET");
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(ApiResponse.error("Webhook tự động chưa được kích hoạt (đang ở chế độ duyệt thủ công)"));
        }

        String provided = extractSecret(headerSecret, authorization);
        if (!webhookSecret.equals(provided)) {
            log.warn("Webhook VietQR bị từ chối do sai secret");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResponse.error("Webhook secret không hợp lệ"));
        }

        DepositResponse approved = walletService.processWebhookDeposit(payload);
        return ResponseEntity.ok(ApiResponse.ok("Đã tự động cộng ví thành công", approved));
    }

    private String extractSecret(String headerSecret, String authorization) {
        if (StringUtils.hasText(headerSecret)) {
            return headerSecret.trim();
        }
        if (StringUtils.hasText(authorization)) {
            String trimmed = authorization.trim();
            if (trimmed.regionMatches(true, 0, "Apikey ", 0, 7)) {
                return trimmed.substring(7).trim();
            }
            if (trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
                return trimmed.substring(7).trim();
            }
            return trimmed;
        }
        return "";
    }
}
