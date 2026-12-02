package com.chodocu.backend.service;

import com.chodocu.backend.exception.BadRequestException;
import com.chodocu.backend.util.DisplayFormat;

import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.regex.Pattern;

/**
 * Luật hẹn gặp dùng chung cho đặt mua (OrderService) và tin nhắn hẹn gặp (ChatService).
 * - Địa điểm hẹn do người dùng TỰ NHẬP (văn bản tự do, bắt buộc, 1-255 ký tự).
 * - Giờ hẹn (khớp hàm _check_meetup_time trong supabase_direct_setup.sql) là giờ Việt Nam dạng "2026-11-20T17:30",
 *   sau thời điểm hiện tại và trong vòng 30 ngày.
 */
final class MeetupRules {

    /** Chỉ được hẹn trong vòng 30 ngày tới. */
    static final int MAX_DAYS_AHEAD = 30;

    /** Khớp độ dài cột meetup_location của order_requests / chat_messages. */
    static final int MAX_LOCATION_LENGTH = 255;

    private static final Pattern TIME_FORMAT = Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}");

    private MeetupRules() {
    }

    /** Trả về địa điểm hẹn đã bỏ khoảng trắng thừa; báo lỗi nếu để trống hoặc dài quá 255 ký tự. */
    static String requireLocation(String location) {
        String value = location == null ? "" : location.trim();
        if (value.isEmpty()) {
            throw new BadRequestException("Vui lòng nhập địa điểm hẹn gặp.");
        }
        if (value.length() > MAX_LOCATION_LENGTH) {
            throw new BadRequestException("Địa điểm hẹn gặp tối đa " + MAX_LOCATION_LENGTH + " ký tự.");
        }
        return value;
    }

    /** Trả về giờ hẹn đã bỏ khoảng trắng thừa; báo lỗi nếu sai định dạng, đã qua hoặc xa hơn 30 ngày. */
    static String requireTime(String time) {
        String value = time == null ? "" : time.trim();
        if (!TIME_FORMAT.matcher(value).matches()) {
            throw new BadRequestException("Vui lòng chọn ngày và giờ hẹn gặp.");
        }

        LocalDateTime meetupAt;
        try {
            meetupAt = LocalDateTime.parse(value);
        } catch (DateTimeParseException e) {
            throw new BadRequestException("Ngày giờ hẹn không hợp lệ.");
        }

        LocalDateTime now = DisplayFormat.nowInVietnam();
        if (!meetupAt.isAfter(now)) {
            throw new BadRequestException("Giờ hẹn phải sau thời điểm hiện tại.");
        }
        if (meetupAt.isAfter(now.plusDays(MAX_DAYS_AHEAD))) {
            throw new BadRequestException("Chỉ được hẹn trong vòng " + MAX_DAYS_AHEAD + " ngày tới.");
        }
        return value;
    }
}
