package com.chodocu.backend.dto.order;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;

/**
 * Yêu cầu đặt mua + hẹn gặp. Người mua phải tự nhập địa điểm và chọn thời gian hẹn,
 * hệ thống không tự điền.
 */
@Data
public class OrderCreateRequest {

    @NotNull(message = "Mã sản phẩm không được để trống")
    private Long productId;

    /** Giá đề nghị; bỏ trống = mua đúng giá niêm yết. */
    @DecimalMin(value = "0", message = "Giá đề nghị không được âm")
    private BigDecimal offeredPrice;

    /** Địa điểm hẹn gặp: văn bản tự do, bắt buộc, 1-255 ký tự (xem MeetupRules.requireLocation). */
    @NotBlank(message = "Vui lòng nhập địa điểm hẹn gặp.")
    @Size(max = 255, message = "Địa điểm hẹn gặp tối đa 255 ký tự.")
    private String meetupLocation;

    /** Định dạng ISO "yyyy-MM-dd'T'HH:mm", ví dụ "2026-11-20T17:30". */
    @NotBlank(message = "Vui lòng chọn thời gian hẹn")
    private String meetupTime;

    @Size(max = 500, message = "Ghi chú tối đa 500 ký tự")
    private String buyerNote;

    /**
     * Không bắt buộc: bỏ trống hoặc "CASH" = thanh toán trực tiếp cho người bán (tiền mặt / chuyển khoản).
     * "WALLET" (app cũ) bị từ chối với lỗi 400 vì sàn không còn giữ tiền hộ.
     */
    private String paymentMethod;

    /** Bỏ khoảng trắng hai đầu ngay khi nhận để @NotBlank / @Size kiểm tra đúng giá trị được lưu (như MeetupRules). */
    public void setMeetupLocation(String meetupLocation) {
        this.meetupLocation = meetupLocation == null ? null : meetupLocation.trim();
    }
}
