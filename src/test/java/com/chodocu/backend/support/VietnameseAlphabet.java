package com.chodocu.backend.support;

import java.math.BigInteger;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * "Đáp án chuẩn" cho thứ tự chữ cái tiếng Việt, viết ĐỘC LẬP với com.chodocu.backend.util.VietnameseOrder
 * (không dùng java.text.Collator) để test không tự chứng minh chính nó.
 *
 * Quy ước như từ điển:
 * - bảng chữ cái: A Ă Â B C D Đ E Ê (F) G H I (J) K L M N O Ô Ơ P Q R S T U Ư V (W) X Y (Z); chữ F J W Z (không thuộc
 *   bảng chữ cái tiếng Việt nhưng có trong vài tên riêng) xếp đúng vị trí Latinh;
 * - so từng TỪ một (không bỏ khoảng trắng): "Hà Nội" đứng trước "Hải Phòng" vì từ "Hà" ngắn hơn "Hải";
 * - trong cùng một từ: so chữ cái trước (không phân biệt hoa thường, bỏ dấu câu), cùng chữ cái thì so dấu thanh:
 *   không dấu < huyền < hỏi < ngã < sắc < nặng;
 * - từ toàn chữ số so theo giá trị ("Phường 2" đứng trước "Phường 10").
 */
public final class VietnameseAlphabet {

    /** Thứ tự các chữ cái (đã gồm chữ có dấu mũ / móc / á, ă, â, ê, ô, ơ, ư, đ). */
    private static final String LETTERS = "aăâbcdđeêfghijklmnoôơpqrstuưvwxyz";
    /** Dấu thanh theo thứ tự: huyền, hỏi, ngã, sắc, nặng (không dấu = 0). */
    private static final String TONES = "̣̀̉̃́";

    private static final char BREVE = '̆';
    private static final char CIRCUMFLEX = '̂';
    private static final char HORN = '̛';

    /** Thứ tự chuẩn để so với kết quả của API. */
    public static final Comparator<String> ORDER = VietnameseAlphabet::compare;

    private VietnameseAlphabet() {
    }

    public static int compare(String a, String b) {
        String[] x = a.strip().split("\\s+");
        String[] y = b.strip().split("\\s+");
        int common = Math.min(x.length, y.length);
        for (int i = 0; i < common; i++) {
            int result = compareWord(x[i], y[i]);
            if (result != 0) {
                return result;
            }
        }
        return Integer.compare(x.length, y.length);
    }

    private static int compareWord(String a, String b) {
        if (isNumber(a) && isNumber(b)) {
            int byValue = new BigInteger(a).compareTo(new BigInteger(b));
            if (byValue != 0) {
                return byValue;
            }
        }
        Key x = key(a);
        Key y = key(b);
        int result = compareLists(x.letters, y.letters);
        if (result == 0) {
            result = compareLists(x.tones, y.tones);
        }
        return result != 0 ? result : a.compareTo(b);
    }

    private static boolean isNumber(String word) {
        return !word.isEmpty() && word.chars().allMatch(c -> c >= '0' && c <= '9');
    }

    private record Key(List<Integer> letters, List<Integer> tones) {
    }

    private static Key key(String word) {
        String nfd = Normalizer.normalize(word.toLowerCase(Locale.ROOT), Normalizer.Form.NFD);
        List<Integer> letters = new ArrayList<>();
        List<Integer> tones = new ArrayList<>();
        int i = 0;
        while (i < nfd.length()) {
            char c = nfd.charAt(i++);
            if (c >= '0' && c <= '9') {
                letters.add(-100 + (c - '0')); // chữ số đứng trước chữ cái
                tones.add(0);
            } else if (c == 'đ') {
                letters.add(LETTERS.indexOf('đ')); // đ không có dạng tổ hợp
                tones.add(0);
            } else if (c >= 'a' && c <= 'z') {
                boolean breve = false;
                boolean circumflex = false;
                boolean horn = false;
                int tone = 0;
                while (i < nfd.length() && Character.getType(nfd.charAt(i)) == Character.NON_SPACING_MARK) {
                    char mark = nfd.charAt(i++);
                    if (mark == BREVE) {
                        breve = true;
                    } else if (mark == CIRCUMFLEX) {
                        circumflex = true;
                    } else if (mark == HORN) {
                        horn = true;
                    } else if (TONES.indexOf(mark) >= 0) {
                        tone = TONES.indexOf(mark) + 1;
                    }
                }
                char letter = c;
                if (c == 'a' && breve) {
                    letter = 'ă';
                } else if (c == 'a' && circumflex) {
                    letter = 'â';
                } else if (c == 'e' && circumflex) {
                    letter = 'ê';
                } else if (c == 'o' && circumflex) {
                    letter = 'ô';
                } else if (c == 'o' && horn) {
                    letter = 'ơ';
                } else if (c == 'u' && horn) {
                    letter = 'ư';
                }
                letters.add(LETTERS.indexOf(letter));
                tones.add(tone);
            } else if (Character.isLetter(c)) {
                letters.add(1000 + c); // chữ cái ngoài bảng chữ cái: xếp sau cùng
                tones.add(0);
            } // dấu câu (".", "’", "-"...) và dấu kết hợp lẻ: bỏ qua
        }
        return new Key(letters, tones);
    }

    private static int compareLists(List<Integer> a, List<Integer> b) {
        int common = Math.min(a.size(), b.size());
        for (int i = 0; i < common; i++) {
            int result = Integer.compare(a.get(i), b.get(i));
            if (result != 0) {
                return result;
            }
        }
        return Integer.compare(a.size(), b.size());
    }
}
