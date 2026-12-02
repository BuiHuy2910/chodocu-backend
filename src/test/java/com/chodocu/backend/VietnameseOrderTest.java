package com.chodocu.backend;

import com.chodocu.backend.support.VietnameseAlphabet;
import com.chodocu.backend.util.VietnameseOrder;
import org.junit.jupiter.api.Test;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Thứ tự chữ cái tiếng Việt của danh sách Tỉnh / Thành phố và Phường / Xã (không dùng Spring, không DB).
 * Đáp án viết tay trong test (và {@link VietnameseAlphabet} viết độc lập) chứ không lấy lại từ chính VietnameseOrder.
 */
class VietnameseOrderTest {

    /** 34 tỉnh / thành phố theo đúng thứ tự chữ cái tiếng Việt (tên ngắn như trong danh mục khu vực). */
    private static final List<String> PROVINCES_IN_ORDER = List.of(
            "An Giang", "Bắc Ninh", "Cà Mau", "Cao Bằng", "Cần Thơ", "Đà Nẵng", "Đắk Lắk", "Điện Biên", "Đồng Nai",
            "Đồng Tháp", "Gia Lai", "Hà Nội", "Hà Tĩnh", "Hải Phòng", "Huế", "Hưng Yên", "Khánh Hòa", "Lai Châu",
            "Lạng Sơn", "Lào Cai", "Lâm Đồng", "Nghệ An", "Ninh Bình", "Phú Thọ", "Quảng Ngãi", "Quảng Ninh",
            "Quảng Trị", "Sơn La", "Tây Ninh", "Thái Nguyên", "Thanh Hóa", "TP. Hồ Chí Minh", "Tuyên Quang",
            "Vĩnh Long");

    @Test
    void sortsTheThirtyFourProvincesInVietnameseAlphabeticalOrder() {
        for (long seed : new long[]{1, 7, 42, 2026}) {
            List<String> shuffled = new ArrayList<>(PROVINCES_IN_ORDER);
            Collections.shuffle(shuffled, new Random(seed));
            shuffled.sort(VietnameseOrder.BY_NAME);
            assertEquals(PROVINCES_IN_ORDER, shuffled, "seed " + seed);
        }
        List<String> reference = new ArrayList<>(PROVINCES_IN_ORDER);
        Collections.shuffle(reference, new Random(5));
        reference.sort(VietnameseAlphabet.ORDER);
        assertEquals(PROVINCES_IN_ORDER, reference, "đáp án viết độc lập phải khớp danh sách viết tay");
    }

    @Test
    void shorterWordComesFirstEvenWhenTheNextWordWouldSortEarlier() {
        // Collator thuần của JDK bỏ qua khoảng trắng nên xếp "Hải Phòng" trước "Hà Nội": thứ tự đúng là từng từ một
        assertTrue(VietnameseOrder.BY_NAME.compare("Hà Nội", "Hải Phòng") < 0);
        assertTrue(VietnameseOrder.BY_NAME.compare("Hà Tĩnh", "Hải Phòng") < 0);
        assertTrue(VietnameseOrder.BY_NAME.compare("Hà Nội", "Hà Tĩnh") < 0);
        assertTrue(VietnameseOrder.BY_NAME.compare("Lai Châu", "Lạng Sơn") < 0);
        assertTrue(VietnameseOrder.BY_NAME.compare("Cà Mau", "Cao Bằng") < 0, "\"Cà\" là phần đầu của \"Cao\"");
        assertTrue(VietnameseOrder.BY_NAME.compare("Cao Bằng", "Cần Thơ") < 0, "A đứng trước Â");
        assertTrue(VietnameseOrder.BY_NAME.compare("Tây Ninh", "Thái Nguyên") < 0, "Â đứng trước H");
        assertTrue(VietnameseOrder.BY_NAME.compare("Thanh Hóa", "TP. Hồ Chí Minh") < 0, "H đứng trước P");
        assertTrue(VietnameseOrder.BY_NAME.compare("TP. Hồ Chí Minh", "Tuyên Quang") < 0, "P đứng trước U");
    }

    @Test
    void ordersLettersWithDiacriticsAndTonesLikeTheVietnameseAlphabet() {
        // Cùng chữ cái: không dấu < huyền < hỏi < ngã < sắc < nặng; A < Ă < Â; D < Đ; E < Ê; O < Ô < Ơ; U < Ư
        List<String> expected = List.of("a", "à", "ả", "ã", "á", "ạ", "ă", "ằ", "ẳ", "ẵ", "ắ", "ặ", "â", "ầ", "ẩ", "ẫ", "ấ",
                "ậ", "b", "d", "đ", "e", "è", "é", "ê", "ề", "ế", "ệ", "o", "ò", "ó", "ọ", "ô", "ồ", "ố", "ộ", "ơ", "ờ",
                "ớ", "ợ", "u", "ù", "ú", "ụ", "ư", "ừ", "ứ", "ự", "y");
        List<String> shuffled = new ArrayList<>(expected);
        Collections.shuffle(shuffled, new Random(11));
        shuffled.sort(VietnameseOrder.BY_NAME);
        assertEquals(expected, shuffled);

        List<String> reference = new ArrayList<>(expected);
        Collections.shuffle(reference, new Random(12));
        reference.sort(VietnameseAlphabet.ORDER);
        assertEquals(expected, reference, "đáp án viết độc lập");
    }

    @Test
    void lettersDecideTheOrderBeforeUpperOrLowerCase() {
        List<String> names = new ArrayList<>(List.of("Ca", "bb", "Ba", "ca"));
        names.sort(VietnameseOrder.BY_NAME);
        assertEquals(List.of("Ba", "bb"), names.subList(0, 2));
        assertEquals(List.of("Ca", "ca"), names.subList(2, 4).stream().sorted().toList());

        List<String> wards = new ArrayList<>(List.of("Xã Ea Súp", "Xã Ea Kar", "Xã Ea H’Leo", "Xã Bắc Sơn"));
        wards.sort(VietnameseOrder.BY_NAME);
        assertEquals(List.of("Xã Bắc Sơn", "Xã Ea H’Leo", "Xã Ea Kar", "Xã Ea Súp"), wards);
        wards.sort(VietnameseAlphabet.ORDER);
        assertEquals(List.of("Xã Bắc Sơn", "Xã Ea H’Leo", "Xã Ea Kar", "Xã Ea Súp"), wards, "đáp án viết độc lập");
    }

    @Test
    void comparesNumbersByValueNotAlphabetically() {
        List<String> expected = List.of("Phường 1", "Phường 2", "Phường 9", "Phường 10", "Phường 11", "Phường 100");
        List<String> shuffled = new ArrayList<>(expected);
        Collections.shuffle(shuffled, new Random(3));
        shuffled.sort(VietnameseOrder.BY_NAME);
        assertEquals(expected, shuffled);
        List<String> reference = new ArrayList<>(expected);
        Collections.shuffle(reference, new Random(4));
        reference.sort(VietnameseAlphabet.ORDER);
        assertEquals(expected, reference);
    }

    @Test
    void precomposedAndDecomposedSpellingsAreTheSame() {
        for (String name : PROVINCES_IN_ORDER) {
            String decomposed = Normalizer.normalize(name, Normalizer.Form.NFD);
            assertEquals(0, VietnameseOrder.BY_NAME.compare(name, decomposed), name);
            assertEquals(0, VietnameseOrder.BY_NAME.compare(decomposed, name), name);
        }
        // Một bên viết sẵn, một bên tổ hợp vẫn xếp đúng chỗ
        List<String> mixed = new ArrayList<>(List.of(Normalizer.normalize("Hải Phòng", Normalizer.Form.NFD), "Hà Tĩnh",
                Normalizer.normalize("Hà Nội", Normalizer.Form.NFD)));
        mixed.sort(VietnameseOrder.BY_NAME);
        assertEquals(List.of("Hà Nội", "Hà Tĩnh", "Hải Phòng"),
                mixed.stream().map(s -> Normalizer.normalize(s, Normalizer.Form.NFC)).toList());
    }

    @Test
    void isAConsistentOrderingAndToleratesNulls() {
        // Quan hệ thứ tự nhất quán trên mọi cặp (sort không báo "Comparison method violates its general contract")
        for (String a : PROVINCES_IN_ORDER) {
            assertEquals(0, VietnameseOrder.BY_NAME.compare(a, a));
            for (String b : PROVINCES_IN_ORDER) {
                assertEquals(Integer.signum(VietnameseOrder.BY_NAME.compare(a, b)),
                        -Integer.signum(VietnameseOrder.BY_NAME.compare(b, a)), a + " / " + b);
                assertEquals(Integer.signum(VietnameseAlphabet.compare(a, b)),
                        Integer.signum(VietnameseOrder.BY_NAME.compare(a, b)), a + " / " + b);
            }
        }
        assertTrue(VietnameseOrder.BY_NAME.compare(null, "An Giang") < 0, "tên rỗng đứng đầu");
        assertTrue(VietnameseOrder.BY_NAME.compare("An Giang", null) > 0);
        assertEquals(0, VietnameseOrder.BY_NAME.compare(null, null));
        assertEquals(0, VietnameseOrder.BY_NAME.compare("  Hà   Nội ", "Hà Nội"), "khoảng trắng thừa không đổi thứ tự");
    }
}
