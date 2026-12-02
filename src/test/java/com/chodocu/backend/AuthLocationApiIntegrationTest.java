package com.chodocu.backend;

import com.chodocu.backend.entity.User;
import com.chodocu.backend.enums.Role;
import com.chodocu.backend.support.ApiTestBase;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Đăng ký và sửa hồ sơ với khu vực Tỉnh / Thành phố -> Phường / Xã (thay cho trường đại học): bắt buộc khi đăng ký,
 * phải là một cặp hợp lệ, sửa hồ sơ chỉ đổi khi gửi đủ cặp, tài khoản cũ chưa có khu vực vẫn dùng được.
 */
class AuthLocationApiIntegrationTest extends ApiTestBase {

    private static final String PROVINCE_REQUIRED = "Vui lòng chọn Tỉnh / Thành phố";
    private static final String WARD_REQUIRED = "Vui lòng chọn Phường / Xã";
    private static final String WRONG_PAIR = "Phường / Xã không thuộc Tỉnh / Thành phố đã chọn";

    /** Một phường / xã thật kèm tỉnh của nó. */
    private record Place(long provinceId, String provinceName, long wardId, String wardName) {
    }

    // =====================================================================
    // Đăng ký
    // =====================================================================

    @Test
    void registerWithAValidPairExposesTheLocationForEveryWardType() throws Exception {
        for (String prefix : List.of("Phường %", "Xã %", "Đặc khu %")) {
            Place place = firstPlace(prefix);
            String email = "reg-" + token() + "@test.local";

            MvcResult res = mvc.perform(asGuest(post("/api/auth/register")
                            .content(registerBody(email, place.provinceId(), place.wardId()).toString())))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true))
                    .andExpect(jsonPath("$.message").value("Đăng ký tài khoản thành công!"))
                    .andExpect(jsonPath("$.data.accessToken").isNotEmpty())
                    .andExpect(jsonPath("$.data.user.email").value(email))
                    .andExpect(jsonPath("$.data.user.role").value("STUDENT"))
                    .andExpect(jsonPath("$.data.user.provinceId").value(place.provinceId()))
                    .andExpect(jsonPath("$.data.user.provinceName").value(place.provinceName()))
                    .andExpect(jsonPath("$.data.user.wardId").value(place.wardId()))
                    .andExpect(jsonPath("$.data.user.wardName").value(place.wardName()))
                    .andReturn();

            // Không còn dữ liệu trường đại học / mã số sinh viên trong hồ sơ trả về
            JsonNode user = data(res).get("user");
            for (String gone : List.of("universityId", "universityName", "universityShortName", "studentId")) {
                assertFalse(user.has(gone), gone + " không còn trong hồ sơ: " + user);
            }

            Map<String, Object> row = jdbc.queryForMap("SELECT province_id, ward_id FROM users WHERE email = ?", email);
            assertEquals(place.provinceId(), ((Number) row.get("province_id")).longValue());
            assertEquals(place.wardId(), ((Number) row.get("ward_id")).longValue());

            // Token nhận được dùng ngay được, /me trả đúng khu vực
            String token = data(res).get("accessToken").asText();
            mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.provinceName").value(place.provinceName()))
                    .andExpect(jsonPath("$.data.wardName").value(place.wardName()));
        }
    }

    @Test
    void registerRequiresBothProvinceAndWard() throws Exception {
        Place place = firstPlace("Phường %");

        String noProvince = "reg-" + token() + "@test.local";
        mvc.perform(asGuest(post("/api/auth/register").content(registerBody(noProvince, null, place.wardId()).toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, PROVINCE_REQUIRED));
        String noWard = "reg-" + token() + "@test.local";
        mvc.perform(asGuest(post("/api/auth/register").content(registerBody(noWard, place.provinceId(), null).toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, WARD_REQUIRED));
        String neither = "reg-" + token() + "@test.local";
        mvc.perform(asGuest(post("/api/auth/register").content(registerBody(neither, null, null).toString())))
                .andExpect(failureContaining(HttpStatus.BAD_REQUEST, PROVINCE_REQUIRED, WARD_REQUIRED));
        // JSON null giống như không gửi
        String explicitNull = "reg-" + token() + "@test.local";
        ObjectNode nulls = registerBody(explicitNull, place.provinceId(), place.wardId());
        nulls.putNull("provinceId");
        nulls.putNull("wardId");
        mvc.perform(asGuest(post("/api/auth/register").content(nulls.toString())))
                .andExpect(failureContaining(HttpStatus.BAD_REQUEST, PROVINCE_REQUIRED, WARD_REQUIRED));

        // App cũ chỉ gửi universityId: thiếu khu vực nên bị từ chối, không tạo tài khoản
        String oldClient = "reg-" + token() + "@test.local";
        ObjectNode legacy = registerBody(oldClient, null, null);
        legacy.put("universityId", 1);
        legacy.put("studentId", "SV001");
        mvc.perform(asGuest(post("/api/auth/register").content(legacy.toString())))
                .andExpect(failureContaining(HttpStatus.BAD_REQUEST, PROVINCE_REQUIRED, WARD_REQUIRED));

        for (String email : List.of(noProvince, noWard, neither, explicitNull, oldClient)) {
            assertEquals(0L, userCount(email), "đăng ký lỗi không tạo tài khoản: " + email);
        }
    }

    @Test
    void registerRejectsAWardOfAnotherProvinceAndUnknownIds() throws Exception {
        Place anyPlace = firstPlace("Phường %");
        long otherProvince = jdbc.queryForObject("SELECT MIN(id) FROM provinces WHERE id <> ?", Long.class, anyPlace.provinceId());

        String mismatch = "reg-" + token() + "@test.local";
        mvc.perform(asGuest(post("/api/auth/register").content(registerBody(mismatch, otherProvince, anyPlace.wardId()).toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, WRONG_PAIR));

        String unknownProvince = "reg-" + token() + "@test.local";
        mvc.perform(asGuest(post("/api/auth/register").content(registerBody(unknownProvince, 999_999L, anyPlace.wardId()).toString())))
                .andExpect(failure(HttpStatus.NOT_FOUND, "Tỉnh / Thành phố không tồn tại"));

        String unknownWard = "reg-" + token() + "@test.local";
        mvc.perform(asGuest(post("/api/auth/register").content(registerBody(unknownWard, anyPlace.provinceId(), 999_999_999L).toString())))
                .andExpect(failure(HttpStatus.NOT_FOUND, "Phường / Xã không tồn tại"));

        for (String email : List.of(mismatch, unknownProvince, unknownWard)) {
            assertEquals(0L, userCount(email), "đăng ký lỗi không tạo tài khoản: " + email);
        }
    }

    @Test
    void registerIgnoresLegacyFieldsSentByOldClients() throws Exception {
        Place place = firstPlace("Xã %");
        String email = "reg-" + token() + "@test.local";
        ObjectNode withLegacy = registerBody(email, place.provinceId(), place.wardId());
        withLegacy.put("universityId", 12345);
        withLegacy.put("studentId", "SV123456");
        mvc.perform(asGuest(post("/api/auth/register").content(withLegacy.toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.user.wardName").value(place.wardName()));
        Map<String, Object> row = jdbc.queryForMap("SELECT university_id, student_id FROM users WHERE email = ?", email);
        assertNull(row.get("university_id"), "backend mới không ghi trường đại học");
        assertNull(row.get("student_id"), "backend mới không ghi mã số sinh viên");
    }

    // =====================================================================
    // Sửa hồ sơ
    // =====================================================================

    @Test
    void updateProfileChangesTheLocationWithAValidPair() throws Exception {
        User user = newUser(Role.STUDENT);
        Place target = place("TP. Hồ Chí Minh", 3);

        mvc.perform(as(user, put("/api/auth/profile").content(body()
                        .put("provinceId", target.provinceId()).put("wardId", target.wardId()).toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("Cập nhật hồ sơ thành công!"))
                .andExpect(jsonPath("$.data.provinceId").value(target.provinceId()))
                .andExpect(jsonPath("$.data.provinceName").value(target.provinceName()))
                .andExpect(jsonPath("$.data.wardId").value(target.wardId()))
                .andExpect(jsonPath("$.data.wardName").value(target.wardName()));
        assertStoredLocation(user, target);

        mvc.perform(as(user, get("/api/auth/me")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.provinceName").value("TP. Hồ Chí Minh"))
                .andExpect(jsonPath("$.data.wardName").value(target.wardName()));

        // Đổi sang tỉnh khác một lần nữa
        Place again = place("Đà Nẵng", 0);
        mvc.perform(as(user, put("/api/auth/profile").content(body()
                        .put("provinceId", again.provinceId()).put("wardId", again.wardId()).toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.provinceName").value("Đà Nẵng"));
        assertStoredLocation(user, again);
    }

    @Test
    void updateProfileNeedsBothProvinceAndWardOrNeither() throws Exception {
        User user = newUser(Role.STUDENT);
        Place original = place(DEFAULT_PROVINCE_NAME, 0);
        Place other = place("Cần Thơ", 2);

        mvc.perform(as(user, put("/api/auth/profile").content(body().put("provinceId", other.provinceId()).toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, WARD_REQUIRED));
        mvc.perform(as(user, put("/api/auth/profile").content(body().put("wardId", other.wardId()).toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, PROVINCE_REQUIRED));
        assertStoredLocation(user, original); // thiếu một nửa thì không đổi gì

        // Ghép sai cặp / mã không tồn tại: không đổi gì
        mvc.perform(as(user, put("/api/auth/profile").content(body()
                        .put("provinceId", original.provinceId()).put("wardId", other.wardId()).toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, WRONG_PAIR));
        mvc.perform(as(user, put("/api/auth/profile").content(body()
                        .put("provinceId", 999_999L).put("wardId", other.wardId()).toString())))
                .andExpect(failure(HttpStatus.NOT_FOUND, "Tỉnh / Thành phố không tồn tại"));
        mvc.perform(as(user, put("/api/auth/profile").content(body()
                        .put("provinceId", other.provinceId()).put("wardId", 999_999_999L).toString())))
                .andExpect(failure(HttpStatus.NOT_FOUND, "Phường / Xã không tồn tại"));
        assertStoredLocation(user, original);
    }

    @Test
    void updateProfileWithoutLocationKeepsTheStoredLocation() throws Exception {
        User user = newUser(Role.STUDENT);
        Place original = place(DEFAULT_PROVINCE_NAME, 0);

        mvc.perform(as(user, put("/api/auth/profile").content(body().put("fullName", "Tên mới của người dùng").toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fullName").value("Tên mới của người dùng"))
                .andExpect(jsonPath("$.data.provinceId").value(original.provinceId()))
                .andExpect(jsonPath("$.data.wardId").value(original.wardId()));
        mvc.perform(as(user, put("/api/auth/profile").content("{}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.provinceName").value(original.provinceName()))
                .andExpect(jsonPath("$.data.wardName").value(original.wardName()));
        mvc.perform(as(user, put("/api/auth/profile").content(body().put("dormArea", "Tòa A, tầng 5").toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dormArea").value("Tòa A, tầng 5"))
                .andExpect(jsonPath("$.data.wardName").value(original.wardName()));
        assertStoredLocation(user, original);

        // Khu vực cụ thể (văn bản tự do) tối đa 255 ký tự
        mvc.perform(as(user, put("/api/auth/profile").content(body().put("dormArea", "x".repeat(256)).toString())))
                .andExpect(failure(HttpStatus.BAD_REQUEST, "Khu vực cụ thể tối đa 255 ký tự"));
    }

    @Test
    void legacyAccountWithoutLocationCanBeReadEditedAndThenGivenALocation() throws Exception {
        User legacy = newUser(Role.STUDENT, null, null);

        mvc.perform(as(legacy, get("/api/auth/me")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email").value(legacy.getEmail()))
                .andExpect(jsonPath("$.data.provinceId").value(nullValue()))
                .andExpect(jsonPath("$.data.provinceName").value(nullValue()))
                .andExpect(jsonPath("$.data.wardId").value(nullValue()))
                .andExpect(jsonPath("$.data.wardName").value(nullValue()));

        // Sửa thông tin khác: vẫn chưa có khu vực, không lỗi
        mvc.perform(as(legacy, put("/api/auth/profile").content(body().put("bio", "Hay bán đồ gia dụng").toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bio").value("Hay bán đồ gia dụng"))
                .andExpect(jsonPath("$.data.provinceName").value(nullValue()));
        assertNull(jdbc.queryForMap("SELECT province_id FROM users WHERE id = ?", legacy.getId()).get("province_id"));

        // Cập nhật khu vực theo lời nhắc của app
        Place place = place("Lâm Đồng", 5);
        mvc.perform(as(legacy, put("/api/auth/profile").content(body()
                        .put("provinceId", place.provinceId()).put("wardId", place.wardId()).toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.provinceName").value("Lâm Đồng"))
                .andExpect(jsonPath("$.data.wardName").value(place.wardName()));
        assertStoredLocation(legacy, place);
    }

    @Test
    void userSummaryNoLongerExposesUniversityOrStudentFields() throws Exception {
        User user = newUser(Role.STUDENT);
        MvcResult res = mvc.perform(as(user, get("/api/auth/me"))).andExpect(status().isOk()).andReturn();
        JsonNode me = data(res);
        for (String gone : List.of("universityId", "universityName", "universityShortName", "studentId")) {
            assertFalse(me.has(gone), gone + " không còn trong hồ sơ: " + me);
        }
        for (String present : List.of("id", "email", "fullName", "phone", "provinceId", "provinceName", "wardId", "wardName",
                "dormArea", "role", "active", "rating", "completedDeals")) {
            assertTrue(me.has(present), present + " phải có trong hồ sơ: " + me);
        }
    }

    // ---------------------------------------------------------------- hỗ trợ

    private ObjectNode registerBody(String email, Long provinceId, Long wardId) {
        ObjectNode n = body();
        n.put("fullName", "Nguyễn Văn Khách");
        n.put("email", email);
        n.put("password", "matkhau123");
        n.put("phone", "0912345678");
        if (provinceId != null) {
            n.put("provinceId", provinceId);
        }
        if (wardId != null) {
            n.put("wardId", wardId);
        }
        return n;
    }

    /** Phường / xã đầu tiên (theo mã) có tên bắt đầu bằng tiền tố (vd "Phường %"). */
    private Place firstPlace(String namePattern) {
        Map<String, Object> row = jdbc.queryForMap("SELECT w.id AS ward_id, w.name AS ward_name, p.id AS province_id, "
                + "p.name AS province_name FROM wards w JOIN provinces p ON p.id = w.province_id "
                + "WHERE w.name LIKE ? ORDER BY w.id LIMIT 1", namePattern);
        return toPlace(row);
    }

    /** Phường / xã thứ index (theo mã) của tỉnh có tên cho trước. */
    private Place place(String provinceName, int index) {
        Map<String, Object> row = jdbc.queryForMap("SELECT w.id AS ward_id, w.name AS ward_name, p.id AS province_id, "
                + "p.name AS province_name FROM wards w JOIN provinces p ON p.id = w.province_id "
                + "WHERE p.name = ? ORDER BY w.id OFFSET ? LIMIT 1", provinceName, index);
        return toPlace(row);
    }

    private static Place toPlace(Map<String, Object> row) {
        return new Place(((Number) row.get("province_id")).longValue(), (String) row.get("province_name"),
                ((Number) row.get("ward_id")).longValue(), (String) row.get("ward_name"));
    }

    private void assertStoredLocation(User user, Place expected) {
        Map<String, Object> row = jdbc.queryForMap("SELECT province_id, ward_id FROM users WHERE id = ?", user.getId());
        assertEquals(expected.provinceId(), ((Number) row.get("province_id")).longValue(), "province_id đã lưu");
        assertEquals(expected.wardId(), ((Number) row.get("ward_id")).longValue(), "ward_id đã lưu");
    }

    private long userCount(String email) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE email = ?", Long.class, email);
    }
}
