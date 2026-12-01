package com.chodocu.backend.controller;

import com.chodocu.backend.dto.ApiResponse;
import com.chodocu.backend.dto.wallet.DepositCreateRequest;
import com.chodocu.backend.dto.wallet.DepositResponse;
import com.chodocu.backend.dto.wallet.WalletSummaryResponse;
import com.chodocu.backend.dto.wallet.WalletTransactionResponse;
import com.chodocu.backend.security.CustomUserDetails;
import com.chodocu.backend.service.WalletService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Ví của người dùng: chỉ nạp tiền VietQR và xem số dư / lịch sử. Ví dùng để đủ điều kiện đăng tin bán
 * và trả phí sàn của người bán; không thanh toán đơn hàng và không rút tiền về ngân hàng.
 */
@RestController
@RequestMapping("/api/wallet")
@RequiredArgsConstructor
public class WalletController {

    private final WalletService walletService;

    @GetMapping
    public ResponseEntity<ApiResponse<WalletSummaryResponse>> getMyWallet(
            @AuthenticationPrincipal CustomUserDetails currentUser
    ) {
        return ResponseEntity.ok(ApiResponse.ok("Thông tin ví", walletService.getMyWallet(currentUser.getEmail())));
    }

    @PostMapping("/deposits")
    public ResponseEntity<ApiResponse<DepositResponse>> createDeposit(
            @Valid @RequestBody DepositCreateRequest request,
            @AuthenticationPrincipal CustomUserDetails currentUser
    ) {
        DepositResponse created = walletService.createDeposit(request, currentUser.getEmail());
        return ResponseEntity.ok(ApiResponse.ok("Đã tạo mã VietQR nạp tiền!", created));
    }

    @GetMapping("/deposits")
    public ResponseEntity<ApiResponse<List<DepositResponse>>> getMyDeposits(
            @AuthenticationPrincipal CustomUserDetails currentUser
    ) {
        return ResponseEntity.ok(ApiResponse.ok("Lịch sử nạp tiền", walletService.getMyDeposits(currentUser.getEmail())));
    }

    @PutMapping("/deposits/{id}/confirm-transfer")
    public ResponseEntity<ApiResponse<DepositResponse>> confirmTransferred(
            @PathVariable Long id,
            @RequestBody(required = false) Map<String, String> body,
            @AuthenticationPrincipal CustomUserDetails currentUser
    ) {
        String proofUrl = body != null ? body.get("proofImageUrl") : null;
        DepositResponse updated = walletService.confirmTransferred(id, proofUrl, currentUser.getEmail());
        return ResponseEntity.ok(ApiResponse.ok("Đã ghi nhận! Quản trị viên sẽ kiểm tra và cộng tiền vào ví sớm nhất.", updated));
    }

    @GetMapping("/transactions")
    public ResponseEntity<ApiResponse<List<WalletTransactionResponse>>> getMyTransactions(
            @AuthenticationPrincipal CustomUserDetails currentUser
    ) {
        return ResponseEntity.ok(ApiResponse.ok("Lịch sử biến động ví", walletService.getMyTransactions(currentUser.getEmail())));
    }
}
