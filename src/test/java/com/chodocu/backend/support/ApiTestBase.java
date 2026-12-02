package com.chodocu.backend.support;

import com.chodocu.backend.entity.User;
import com.chodocu.backend.security.JwtTokenProvider;
import com.chodocu.backend.service.AdminStatsCache;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Nền cho test tầng API thật (bộ lọc JWT + phân quyền + binding JSON + GlobalExceptionHandler) qua MockMvc,
 * trên cùng Postgres nhúng và cùng Spring context với {@link IntegrationTestBase}.
 */
public abstract class ApiTestBase extends IntegrationTestBase {

    protected static final ObjectMapper JSON = new ObjectMapper();

    @Autowired protected MockMvc mvc;
    @Autowired protected JwtTokenProvider jwt;
    @Autowired protected AdminStatsCache adminStatsCache;

    /** Gắn token đăng nhập của user (đúng như app gửi) và kiểu nội dung JSON. */
    protected MockHttpServletRequestBuilder as(User user, MockHttpServletRequestBuilder builder) {
        String token = jwt.generateTokenFromEmail(user.getEmail(), user.getId(), user.getRole().name());
        return builder.header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON);
    }

    /** Khách chưa đăng nhập (không gửi Authorization). */
    protected static MockHttpServletRequestBuilder asGuest(MockHttpServletRequestBuilder builder) {
        return builder.contentType(MediaType.APPLICATION_JSON);
    }

    /** Thân phản hồi dạng chữ UTF-8 (tiếng Việt đọc đúng). */
    protected static String text(MvcResult result) throws UnsupportedEncodingException {
        return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    protected static JsonNode json(MvcResult result) throws Exception {
        return JSON.readTree(text(result));
    }

    /** Trường "data" của ApiResponse. */
    protected static JsonNode data(MvcResult result) throws Exception {
        return json(result).get("data");
    }

    /** Thân request JSON rỗng, để test tự thêm từng trường (thiếu trường nào thì không thêm trường đó). */
    protected static ObjectNode body() {
        return JSON.createObjectNode();
    }

    /** Mã ngắn duy nhất để gắn vào tên / tiêu đề, tìm lại đúng dữ liệu của test trong DB dùng chung. */
    protected static String token() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    /**
     * Kết quả lỗi theo đúng ApiResponse.error: mã HTTP, success = false, message đúng bằng {@code message}
     * (không có dữ liệu kèm theo).
     */
    protected static ResultMatcher failure(HttpStatus status, String message) {
        return result -> {
            String body = text(result);
            assertEquals(status.value(), result.getResponse().getStatus(), body);
            JsonNode node = JSON.readTree(body);
            assertFalse(node.get("success").asBoolean(), body);
            assertEquals(message, node.get("message").asText(), body);
            assertTrue(node.get("data") == null || node.get("data").isNull(), "lỗi không kèm dữ liệu: " + body);
        };
    }

    /** Như {@link #failure} nhưng thông báo chỉ cần chứa đủ các đoạn (lỗi @Valid gộp nhiều thông báo). */
    protected static ResultMatcher failureContaining(HttpStatus status, String... parts) {
        return result -> {
            String body = text(result);
            assertEquals(status.value(), result.getResponse().getStatus(), body);
            JsonNode node = JSON.readTree(body);
            assertFalse(node.get("success").asBoolean(), body);
            String message = node.get("message").asText();
            for (String part : parts) {
                assertTrue(message.contains(part), "thiếu \"" + part + "\" trong: " + message);
            }
        };
    }
}
