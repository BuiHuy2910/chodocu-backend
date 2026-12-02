package com.chodocu.backend;

import com.chodocu.backend.dto.location.ProvinceDto;
import com.chodocu.backend.dto.location.WardDto;
import com.chodocu.backend.entity.User;
import com.chodocu.backend.enums.Role;
import com.chodocu.backend.exception.BadRequestException;
import com.chodocu.backend.exception.ResourceNotFoundException;
import com.chodocu.backend.service.LocationService;
import com.chodocu.backend.support.ApiTestBase;
import com.chodocu.backend.support.VietnameseAlphabet;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MvcResult;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Danh mục khu vực công khai: GET /api/provinces và GET /api/provinces/{id}/wards (DTO nhỏ, không lộ entity,
 * sắp theo thứ tự chữ cái tiếng Việt, ai cũng xem được kể cả khách chưa đăng nhập), việc bỏ GET /api/universities,
 * danh mục sản phẩm vẫn ở đúng URL cũ và việc kiểm tra cặp (tỉnh, phường / xã) ở LocationService.
 */
class LocationApiIntegrationTest extends ApiTestBase {

    @Autowired LocationService locationService;

    // =====================================================================
    // GET /api/provinces
    // =====================================================================

    @Test
    void provincesArePublicCompleteAndInVietnameseOrder() throws Exception {
        // Khách chưa đăng nhập (không gửi Authorization) vẫn xem được: màn đăng ký cần danh sách này
        MvcResult res = mvc.perform(asGuest(get("/api/provinces")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("Danh sách Tỉnh / Thành phố"))
                .andExpect(jsonPath("$.data.length()").value(34))
                .andReturn();

        Map<Long, String> inDb = new TreeMap<>();
        jdbc.queryForList("SELECT id, name FROM provinces").forEach(
                r -> inDb.put(((Number) r.get("id")).longValue(), (String) r.get("name")));
        assertEquals(34, inDb.size());

        List<String> names = new ArrayList<>();
        Map<Long, String> inResponse = new TreeMap<>();
        for (JsonNode province : data(res)) {
            // Chỉ trả đúng 2 trường id + name (DTO, không phải entity JPA)
            assertEquals(Set.of("id", "name"), fieldNames(province), province.toString());
            assertTrue(province.get("id").isIntegralNumber(), province.toString());
            assertTrue(province.get("name").isTextual() && !province.get("name").asText().isBlank(), province.toString());
            names.add(province.get("name").asText());
            inResponse.put(province.get("id").asLong(), province.get("name").asText());
        }
        assertEquals(inDb, inResponse, "đúng 34 tỉnh / thành phố của danh mục, không trùng");
        assertTrue(names.contains("Hà Nội"), names.toString());
        assertTrue(names.contains("TP. Hồ Chí Minh"), names.toString());

        assertEquals(names.stream().sorted(VietnameseAlphabet.ORDER).toList(), names,
                "sắp theo thứ tự chữ cái tiếng Việt");
        assertEquals("An Giang", names.get(0));
        assertEquals("Vĩnh Long", names.get(names.size() - 1));
        assertTrue(names.indexOf("Hà Nội") < names.indexOf("Hải Phòng"),
                "\"Hà Nội\" (từ \"Hà\" ngắn hơn) phải đứng trước \"Hải Phòng\"");
        assertTrue(names.indexOf("Cao Bằng") < names.indexOf("Cần Thơ"));
        assertTrue(names.indexOf("Cần Thơ") < names.indexOf("Đà Nẵng"), "Đ đứng sau C");
    }

    @Test
    void provincesAreCacheableAndServedForAnyCaller() throws Exception {
        mvc.perform(asGuest(get("/api/provinces")))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("public")))
                .andExpect(header().string("Cache-Control", containsString("max-age=3600")))
                .andExpect(header().string("Cache-Control", containsString("stale-while-revalidate=86400")));

        // HEAD cũng công khai; token hỏng / hết hạn của app cũ không làm hỏng endpoint công khai
        mvc.perform(head("/api/provinces")).andExpect(status().isOk());
        mvc.perform(get("/api/provinces").header("Authorization", "Bearer khong-phai-token-hop-le"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(34));

        User user = newUser(Role.STUDENT);
        mvc.perform(as(user, get("/api/provinces")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(34));
    }

    // =====================================================================
    // GET /api/provinces/{provinceId}/wards
    // =====================================================================

    @Test
    void everyProvinceListsExactlyItsOwnWardsInVietnameseOrder() throws Exception {
        Map<Long, Map<Long, String>> wardsInDb = new LinkedHashMap<>();
        jdbc.queryForList("SELECT id, province_id, name FROM wards ORDER BY id").forEach(r ->
                wardsInDb.computeIfAbsent(((Number) r.get("province_id")).longValue(), k -> new TreeMap<>())
                        .put(((Number) r.get("id")).longValue(), (String) r.get("name")));
        List<Map<String, Object>> provinces = jdbc.queryForList("SELECT id, name FROM provinces ORDER BY id");
        assertEquals(34, provinces.size());

        int total = 0;
        Set<Long> seenWardIds = new HashSet<>();
        for (Map<String, Object> province : provinces) {
            long provinceId = ((Number) province.get("id")).longValue();
            String provinceName = (String) province.get("name");
            MvcResult res = mvc.perform(asGuest(get("/api/provinces/{id}/wards", provinceId)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true))
                    .andExpect(jsonPath("$.message").value("Danh sách Phường / Xã"))
                    .andExpect(header().string("Cache-Control", containsString("max-age=3600")))
                    .andReturn();

            List<String> names = new ArrayList<>();
            Map<Long, String> inResponse = new TreeMap<>();
            for (JsonNode ward : data(res)) {
                assertEquals(Set.of("id", "name"), fieldNames(ward), provinceName + ": " + ward);
                names.add(ward.get("name").asText());
                inResponse.put(ward.get("id").asLong(), ward.get("name").asText());
            }
            assertTrue(!names.isEmpty(), provinceName + " phải có phường / xã");
            // Đúng tập phường / xã của tỉnh này (không lẫn tỉnh khác), tên khớp DB, không trùng mã
            assertEquals(wardsInDb.get(provinceId), inResponse, provinceName);
            assertEquals(names.size(), inResponse.size(), provinceName + ": có mã phường / xã bị lặp");
            assertEquals(names.stream().sorted(VietnameseAlphabet.ORDER).toList(), names,
                    provinceName + ": phải sắp theo thứ tự chữ cái tiếng Việt");
            assertTrue(seenWardIds.addAll(inResponse.keySet()), provinceName + ": phường / xã thuộc 2 tỉnh");
            total += names.size();
        }
        assertEquals(3321, total, "tổng số phường / xã của 34 tỉnh");
    }

    @Test
    void wardsOfAProvinceAreGroupedByTypeBecauseTheNameCarriesThePrefix() throws Exception {
        // Tên đầy đủ có tiền tố loại đơn vị nên xếp theo chữ cái là: "Đặc khu ..." < "Phường ..." < "Xã ..."
        MvcResult res = mvc.perform(asGuest(get("/api/provinces/{id}/wards", provinceId("TP. Hồ Chí Minh"))))
                .andExpect(status().isOk())
                .andReturn();
        List<String> names = new ArrayList<>();
        data(res).forEach(w -> names.add(w.get("name").asText()));
        assertEquals("Đặc khu Côn Đảo", names.get(0));
        int firstWard = names.indexOf("Phường An Đông");
        assertTrue(firstWard == 1, "sau đặc khu là các phường: " + names.subList(0, 3));
        int firstCommune = -1;
        for (int i = 0; i < names.size(); i++) {
            if (names.get(i).startsWith("Xã ")) {
                firstCommune = i;
                break;
            }
        }
        assertTrue(firstCommune > firstWard, "các xã đứng sau các phường");
        for (int i = firstCommune; i < names.size(); i++) {
            assertTrue(names.get(i).startsWith("Xã "), "sau xã đầu tiên chỉ còn xã: " + names.get(i));
        }
    }

    @Test
    void unknownProvinceHasNoWards() throws Exception {
        // Mã tỉnh có thật là 1, 4, 8, 11, ...; 2, 3 và 999999 không phải tỉnh
        for (String unknown : List.of("2", "3", "0", "-5", "999999")) {
            mvc.perform(asGuest(get("/api/provinces/{id}/wards", unknown)))
                    .andExpect(failure(HttpStatus.NOT_FOUND, "Không tìm thấy Tỉnh / Thành phố"));
        }
        // Mã phường / xã không dùng thay cho mã tỉnh được
        Long aWardIdThatIsNotAProvince = jdbc.queryForObject(
                "SELECT MIN(w.id) FROM wards w WHERE NOT EXISTS (SELECT 1 FROM provinces p WHERE p.id = w.id)", Long.class);
        mvc.perform(asGuest(get("/api/provinces/{id}/wards", aWardIdThatIsNotAProvince)))
                .andExpect(failure(HttpStatus.NOT_FOUND, "Không tìm thấy Tỉnh / Thành phố"));
        mvc.perform(asGuest(get("/api/provinces/{id}/wards", "abc")))
                .andExpect(failure(HttpStatus.BAD_REQUEST, "Tham số không hợp lệ"));
    }

    // =====================================================================
    // Đường dẫn đã bỏ / giữ nguyên
    // =====================================================================

    @Test
    void universitiesEndpointIsGone() throws Exception {
        // Khách: không còn mở công khai (401). Người dùng đã đăng nhập: không còn đường dẫn (404). Không trường hợp nào có dữ liệu
        mvc.perform(asGuest(get("/api/universities")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.data").doesNotExist());

        User user = newUser(Role.STUDENT);
        for (String path : List.of("/api/universities", "/api/universities/1", "/api/universities/1/meetup-spots")) {
            mvc.perform(as(user, get(path)))
                    .andExpect(failure(HttpStatus.NOT_FOUND, "Không tìm thấy đường dẫn yêu cầu"));
        }
    }

    @Test
    void categoriesStayAtTheSameUrlAndStayPublic() throws Exception {
        MvcResult res = mvc.perform(asGuest(get("/api/categories")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("Danh sách danh mục"))
                .andExpect(header().string("Cache-Control", containsString("public")))
                .andExpect(header().string("Cache-Control", containsString("max-age=300")))
                .andExpect(header().string("Cache-Control", containsString("stale-while-revalidate=600")))
                .andReturn();
        JsonNode categories = data(res);
        assertTrue(categories.isArray() && categories.size() > 0, "danh mục không được rỗng");
        assertEquals(jdbc.queryForObject("SELECT COUNT(*) FROM categories", Long.class), (long) categories.size());
        for (JsonNode category : categories) {
            assertTrue(category.get("id").isIntegralNumber(), category.toString());
            assertTrue(category.get("name").isTextual(), category.toString());
        }
        mvc.perform(head("/api/categories")).andExpect(status().isOk());
    }

    // =====================================================================
    // LocationService: kiểm tra cặp (tỉnh, phường / xã) dùng chung cho đăng ký, sửa hồ sơ, đăng / sửa tin
    // =====================================================================

    @Test
    void requireValidLocationAcceptsOnlyAWardOfTheChosenProvince() {
        for (String prefix : List.of("Phường %", "Xã %", "Đặc khu %")) {
            Map<String, Object> row = jdbc.queryForMap("SELECT w.id AS ward_id, w.name AS ward_name, p.id AS province_id, "
                    + "p.name AS province_name FROM wards w JOIN provinces p ON p.id = w.province_id "
                    + "WHERE w.name LIKE ? ORDER BY w.id LIMIT 1", prefix);
            LocationService.ResolvedLocation location = locationService.requireValidLocation(
                    ((Number) row.get("province_id")).longValue(), ((Number) row.get("ward_id")).longValue());
            assertEquals(row.get("province_id"), location.province().getId());
            assertEquals(row.get("province_name"), location.province().getName());
            assertEquals(row.get("ward_id"), location.ward().getId());
            assertEquals(row.get("ward_name"), location.ward().getName());
        }

        // Phường Ba Đình thuộc Hà Nội: ghép với tỉnh khác thì sai cặp
        Long hanoi = provinceId("Hà Nội");
        Long hcm = provinceId("TP. Hồ Chí Minh");
        Long baDinh = jdbc.queryForObject("SELECT id FROM wards WHERE name = 'Phường Ba Đình' AND province_id = ?",
                Long.class, hanoi);
        assertEquals("Phường Ba Đình", locationService.requireValidLocation(hanoi, baDinh).ward().getName());
        BadRequestException wrongPair = assertThrows(BadRequestException.class,
                () -> locationService.requireValidLocation(hcm, baDinh));
        assertEquals("Phường / Xã không thuộc Tỉnh / Thành phố đã chọn", wrongPair.getMessage());
    }

    @Test
    void requireValidLocationExplainsEachWayTheInputCanBeWrong() {
        Long hanoi = provinceId("Hà Nội");
        Long aWard = jdbc.queryForObject("SELECT MIN(id) FROM wards WHERE province_id = ?", Long.class, hanoi);

        assertEquals("Vui lòng chọn Tỉnh / Thành phố", assertThrows(BadRequestException.class,
                () -> locationService.requireValidLocation(null, aWard)).getMessage());
        assertEquals("Vui lòng chọn Phường / Xã", assertThrows(BadRequestException.class,
                () -> locationService.requireValidLocation(hanoi, null)).getMessage());
        assertEquals("Vui lòng chọn Tỉnh / Thành phố", assertThrows(BadRequestException.class,
                () -> locationService.requireValidLocation(null, null)).getMessage(), "thiếu cả hai: báo tỉnh trước");
        assertEquals("Tỉnh / Thành phố không tồn tại", assertThrows(ResourceNotFoundException.class,
                () -> locationService.requireValidLocation(999_999L, aWard)).getMessage());
        assertEquals("Phường / Xã không tồn tại", assertThrows(ResourceNotFoundException.class,
                () -> locationService.requireValidLocation(hanoi, 999_999_999L)).getMessage());
    }

    @Test
    void locationListsAreSortedOnceAndKeptInMemory() {
        locationService.invalidateCache();
        List<ProvinceDto> first = locationService.getProvinces();
        assertEquals(34, first.size());
        assertSame(first, locationService.getProvinces(), "lần sau lấy từ bộ nhớ, không đọc lại DB");

        Long hcm = provinceId("TP. Hồ Chí Minh");
        List<WardDto> wards = locationService.getWards(hcm);
        assertEquals(168, wards.size());
        assertSame(wards, locationService.getWards(hcm));
        assertEquals(wards.stream().map(WardDto::name).sorted(VietnameseAlphabet.ORDER).toList(),
                wards.stream().map(WardDto::name).toList());

        locationService.invalidateCache();
        List<ProvinceDto> reloaded = locationService.getProvinces();
        assertNotSame(first, reloaded, "xóa cache thì đọc lại từ DB");
        assertEquals(first, reloaded, "dữ liệu giống hệt");

        assertThrows(ResourceNotFoundException.class, () -> locationService.getWards(null));
        assertThrows(ResourceNotFoundException.class, () -> locationService.getWards(999_999L));
    }

    // ---------------------------------------------------------------- hỗ trợ

    private Long provinceId(String name) {
        return jdbc.queryForObject("SELECT id FROM provinces WHERE name = ?", Long.class, name);
    }

    private static Set<String> fieldNames(JsonNode node) {
        Set<String> names = new HashSet<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }
}
