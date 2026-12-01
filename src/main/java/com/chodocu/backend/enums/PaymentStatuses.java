package com.chodocu.backend.enums;

/**
 * Giá trị cột order_requests.payment_status (kiểu chuỗi vì dữ liệu cũ có giá trị ngoài danh sách, ví dụ "PENDING").
 * Đây là "máy trạng thái phí sàn" của đơn, tách khỏi trạng thái đơn (OrderStatus). Người mua trả tiền trực tiếp
 * cho người bán nên trạng thái này chỉ theo dõi phí sàn của người bán:
 * PENDING_PAYMENT -> FEE_HELD (chấp nhận) -> COMPLETED (hoàn tất, đã thu phí) | FEE_RELEASED (hủy, trả lại phí);
 * đơn phí 0đ hoặc được admin miễn phí -> WAIVED; hủy khi chưa giữ phí -> CANCELLED.
 */
public final class PaymentStatuses {

    /** Giá trị cũ của dữ liệu trước khi có ví (tương đương PENDING_PAYMENT). */
    public static final String LEGACY_PENDING = "PENDING";
    /** Chưa giữ phí sàn (chờ người bán chấp nhận). */
    public static final String PENDING_PAYMENT = "PENDING_PAYMENT";
    /** Người bán đã chấp nhận: phí sàn đang được giữ trong ví người bán. */
    public static final String FEE_HELD = "FEE_HELD";
    /** Đơn hoàn tất, đã thu phí sàn. */
    public static final String COMPLETED = "COMPLETED";
    /** Đơn không mất phí sàn (phí 0đ hoặc admin miễn phí). */
    public static final String WAIVED = "WAIVED";
    /** Đơn bị hủy sau khi đã giữ phí: phí đã trả lại người bán. */
    public static final String FEE_RELEASED = "FEE_RELEASED";
    /** Đơn bị hủy khi chưa giữ phí sàn. */
    public static final String CANCELLED = "CANCELLED";

    private PaymentStatuses() {
    }

    public static String label(String status) {
        if (status == null) return "";
        return switch (status) {
            case PENDING_PAYMENT, LEGACY_PENDING -> "Chờ thanh toán";
            case FEE_HELD -> "Đã giữ phí sàn";
            case COMPLETED -> "Đã thanh toán";
            case WAIVED -> "Miễn phí sàn";
            case FEE_RELEASED -> "Đã trả lại phí sàn";
            case CANCELLED -> "Đã hủy";
            default -> status;
        };
    }
}
