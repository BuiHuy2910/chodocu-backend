package com.chodocu.backend.support;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * Postgres nhúng cho test tích hợp: dựng schema bằng đúng các file SQL triển khai thật
 * (database_schema.sql -> wallet_migration.sql -> wallet_v2_migration.sql -> wallet_v3_direct_payment_migration.sql
 * -> location_migration.sql),
 * nên DB test có đúng cấu trúc cuối cùng của production (thanh toán trực tiếp, không ví escrow, không rút tiền,
 * khu vực Tỉnh / Thành phố -> Phường / Xã với danh mục 34 tỉnh, 3.321 phường / xã đã nạp sẵn),
 * đồng thời kiểm tra migration chạy lại được (idempotent) và entity khớp schema (ddl-auto=validate).
 * Tạo sẵn role anon/authenticated như Supabase để chạy cả nhánh REVOKE / GRANT / policy RLS.
 */
@TestConfiguration(proxyBeanMethods = false)
public class EmbeddedPostgresConfig {

    static final List<String> SCRIPTS = List.of(
            "database_schema.sql",
            "wallet_migration.sql",
            "wallet_v2_migration.sql",
            // chạy lại lần 2: migration phải idempotent
            "wallet_v2_migration.sql",
            "wallet_v3_direct_payment_migration.sql",
            "wallet_v3_direct_payment_migration.sql",
            // khu vực Tỉnh / Thành phố -> Phường / Xã; chạy lại lần 2: migration phải idempotent
            "location_migration.sql",
            "location_migration.sql"
    );

    @Bean(destroyMethod = "close")
    public EmbeddedPostgres embeddedPostgres() throws IOException {
        EmbeddedPostgres pg = EmbeddedPostgres.builder()
                .setServerConfig("timezone", "UTC")
                .setServerConfig("max_connections", "50")
                .start();
        try (Connection c = pg.getPostgresDatabase().getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE ROLE anon NOLOGIN");
            st.execute("CREATE ROLE authenticated NOLOGIN");
            for (String script : SCRIPTS) {
                String sql = Files.readString(Path.of(script), StandardCharsets.UTF_8);
                try {
                    st.execute(sql);
                } catch (SQLException e) {
                    throw new IllegalStateException("Chạy " + script + " lỗi: " + e.getMessage(), e);
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Không khởi tạo được Postgres nhúng: " + e.getMessage(), e);
        }
        return pg;
    }

    @Bean
    @Primary
    public DataSource dataSource(EmbeddedPostgres pg) {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(pg.getJdbcUrl("postgres", "postgres"));
        cfg.setUsername("postgres");
        cfg.setPassword("postgres");
        cfg.setMaximumPoolSize(12);
        cfg.setPoolName("test-pg");
        return new HikariDataSource(cfg);
    }
}
