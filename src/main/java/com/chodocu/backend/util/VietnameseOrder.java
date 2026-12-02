package com.chodocu.backend.util;

import java.math.BigInteger;
import java.text.Collator;
import java.util.Comparator;
import java.util.Locale;

/**
 * Thứ tự chữ cái tiếng Việt cho tên tỉnh / phường / xã: A Ă Â B C D Đ E Ê G H I K L M N O Ô Ơ P Q R S T U Ư V X Y,
 * dấu thanh xếp sau chữ cái (không dấu, huyền, hỏi, ngã, sắc, nặng).
 *
 * Dùng {@link Collator} của Java (locale vi) nhưng so từng từ một: Collator của JDK bỏ qua khoảng trắng nên sẽ
 * xếp "Hải Phòng" trước "Hà Nội", trong khi từ điển / Excel xếp "Hà Nội" (từ "Hà" ngắn hơn) lên trước.
 * Số được so theo giá trị ("Phường 2" đứng trước "Phường 10").
 */
public final class VietnameseOrder {

    /** So sánh hai tên theo thứ tự chữ cái tiếng Việt (dùng để sắp xếp một lần rồi cache). */
    public static final Comparator<String> BY_NAME = VietnameseOrder::compare;

    private static final Collator COLLATOR = newCollator();

    private VietnameseOrder() {
    }

    private static Collator newCollator() {
        Collator collator = Collator.getInstance(Locale.forLanguageTag("vi-VN"));
        collator.setStrength(Collator.TERTIARY);
        // Chữ có dấu viết sẵn (NFC) và dạng tổ hợp (NFD) phải cho cùng một kết quả
        collator.setDecomposition(Collator.CANONICAL_DECOMPOSITION);
        return collator;
    }

    private static int compare(String a, String b) {
        String[] x = words(a);
        String[] y = words(b);
        int common = Math.min(x.length, y.length);
        for (int i = 0; i < common; i++) {
            int result = compareWord(x[i], y[i]);
            if (result != 0) {
                return result;
            }
        }
        return Integer.compare(x.length, y.length); // hết từ chung: tên ngắn hơn đứng trước
    }

    private static int compareWord(String a, String b) {
        if (isNumber(a) && isNumber(b)) {
            int byValue = new BigInteger(a).compareTo(new BigInteger(b));
            if (byValue != 0) {
                return byValue;
            }
        }
        return COLLATOR.compare(a, b);
    }

    private static String[] words(String text) {
        return text == null ? new String[0] : text.strip().split("\\s+");
    }

    private static boolean isNumber(String word) {
        return !word.isEmpty() && word.chars().allMatch(c -> c >= '0' && c <= '9');
    }
}
