-- =================================================================================
-- CHỢ ĐỒ CŨ SINH VIÊN — "Cũ người mới ta"
-- DATABASE SCHEMA (BẢN DUY NHẤT — dùng cho cả cài mới và nâng cấp)
-- Supabase PostgreSQL
--
-- Cách chạy (theo đúng thứ tự):
--   psql "$SUPABASE_DB_URL" -f database_schema.sql
--   psql "$SUPABASE_DB_URL" -f seed_data.sql              -- (tuỳ chọn) dữ liệu mẫu
--   psql "$SUPABASE_DB_URL" -f supabase_direct_setup.sql  -- RPC cho app gọi thẳng Supabase
--
-- Ghi chú: file này idempotent (IF NOT EXISTS / ADD COLUMN IF NOT EXISTS),
-- chạy lại nhiều lần không lỗi và không mất dữ liệu hiện có.
--
-- Mô hình tiền (sau wallet_v3_direct_payment_migration.sql): người mua thanh toán TRỰC TIẾP cho người bán
-- (tiền mặt / chuyển khoản), sàn không giữ tiền hộ, không có thanh toán bằng ví và không có rút tiền.
-- Ví chỉ để nạp tiền VietQR, đủ số dư tối thiểu để đăng bài bán và trả phí sàn của người bán.
-- DB cài mới bằng file này đã giống hệt DB production sau v3. DB đang chạy bản ví v1 / v2 thì nâng cấp bằng
-- wallet_v3_direct_payment_migration.sql (xóa bảng lệnh rút tiền, siết ràng buộc, có bước kiểm tra an toàn).
-- =================================================================================

CREATE EXTENSION IF NOT EXISTS "uuid-ossp";
CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- =================================================================================
-- 1. DANH MỤC GỐC
-- =================================================================================

CREATE TABLE IF NOT EXISTS universities (
    id BIGSERIAL PRIMARY KEY,
    name VARCHAR(255) NOT NULL UNIQUE,
    short_name VARCHAR(100) NOT NULL,
    email_domain VARCHAR(100),
    address VARCHAR(255),
    safe_meetup_spots VARCHAR(500)
);

CREATE TABLE IF NOT EXISTS categories (
    id BIGSERIAL PRIMARY KEY,
    name VARCHAR(255) NOT NULL UNIQUE,
    slug VARCHAR(255) NOT NULL UNIQUE,
    icon VARCHAR(100),
    description VARCHAR(500)
);

-- =================================================================================
-- 2. NGƯỜI DÙNG (3 vai trò: STUDENT | MODERATOR | ADMIN)
-- =================================================================================

CREATE TABLE IF NOT EXISTS users (
    id BIGSERIAL PRIMARY KEY,
    email VARCHAR(255) NOT NULL UNIQUE,
    password VARCHAR(255) NOT NULL,
    full_name VARCHAR(255) NOT NULL,
    student_id VARCHAR(50),
    phone VARCHAR(30),
    avatar_url VARCHAR(1000),
    bio VARCHAR(500),
    university_id BIGINT REFERENCES universities(id) ON DELETE SET NULL,
    dorm_area VARCHAR(255),
    role VARCHAR(30) NOT NULL DEFAULT 'STUDENT',
    verified_student BOOLEAN DEFAULT TRUE,
    active BOOLEAN DEFAULT TRUE,
    rating DOUBLE PRECISION DEFAULT 5.0,
    completed_deals INT DEFAULT 0,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Ràng buộc role: STUDENT | ADMIN | MODERATOR
-- (bản schema cũ chỉ cho STUDENT/ADMIN nên phải thay thế để seed được tài khoản kiểm duyệt)
ALTER TABLE users DROP CONSTRAINT IF EXISTS users_role_check;
ALTER TABLE users DROP CONSTRAINT IF EXISTS chk_users_role;
ALTER TABLE users ADD CONSTRAINT chk_users_role
    CHECK (role IN ('STUDENT', 'ADMIN', 'MODERATOR'));

-- =================================================================================
-- 3. SẢN PHẨM
-- status: PENDING | APPROVED | REJECTED | IN_TRANSACTION | SOLD | HIDDEN
-- =================================================================================

CREATE TABLE IF NOT EXISTS products (
    id BIGSERIAL PRIMARY KEY,
    title VARCHAR(255) NOT NULL,
    description TEXT,
    price NUMERIC(15, 0) NOT NULL,
    original_price NUMERIC(15, 0),
    is_free BOOLEAN DEFAULT FALSE,
    is_urgent BOOLEAN DEFAULT FALSE,
    item_condition VARCHAR(50) NOT NULL DEFAULT 'LIKE_NEW_95',
    condition_note VARCHAR(255),
    pass_reason VARCHAR(255),
    pickup_spot VARCHAR(255),
    status VARCHAR(50) NOT NULL DEFAULT 'PENDING',
    reject_reason VARCHAR(500),
    view_count INT DEFAULT 0,
    favorite_count INT DEFAULT 0,
    category_id BIGINT REFERENCES categories(id) ON DELETE SET NULL,
    university_id BIGINT REFERENCES universities(id) ON DELETE SET NULL,
    seller_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Chuẩn hoá tình trạng sản phẩm theo enum của backend (ProductCondition)
ALTER TABLE products DROP CONSTRAINT IF EXISTS products_item_condition_check;
ALTER TABLE products DROP CONSTRAINT IF EXISTS chk_products_item_condition;
ALTER TABLE products ADD CONSTRAINT chk_products_item_condition
    CHECK (item_condition IN ('NEW_100', 'LIKE_NEW_95', 'GOOD_85', 'USABLE'));

ALTER TABLE products DROP CONSTRAINT IF EXISTS products_status_check;
ALTER TABLE products DROP CONSTRAINT IF EXISTS chk_products_status;
ALTER TABLE products ADD CONSTRAINT chk_products_status
    CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'IN_TRANSACTION', 'SOLD', 'HIDDEN'));

CREATE TABLE IF NOT EXISTS product_images (
    id BIGSERIAL PRIMARY KEY,                   -- giữ đúng thứ tự ảnh (ảnh đầu tiên = ảnh bìa)
    product_id BIGINT NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    image_url VARCHAR(1000) NOT NULL
);
-- Nâng cấp DB cũ: bảng ảnh chưa có cột id
ALTER TABLE product_images ADD COLUMN IF NOT EXISTS id BIGSERIAL PRIMARY KEY;

-- =================================================================================
-- 4. PHÍ SÀN THEO BẬC (admin cấu hình)
-- =================================================================================

CREATE TABLE IF NOT EXISTS platform_fee_tiers (
    id BIGSERIAL PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    min_amount NUMERIC(15, 0) NOT NULL DEFAULT 0,
    max_amount NUMERIC(15, 0),                  -- NULL = không giới hạn
    fee_rate NUMERIC(5, 4) NOT NULL,            -- 0.05 = 5%
    active BOOLEAN NOT NULL DEFAULT TRUE,
    priority INT NOT NULL DEFAULT 0,            -- số lớn ưu tiên trước khi khoảng trùng
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_fee_tier_range CHECK (max_amount IS NULL OR max_amount >= min_amount),
    CONSTRAINT chk_fee_tier_rate CHECK (fee_rate >= 0 AND fee_rate <= 1)
);

-- =================================================================================
-- 5. ĐƠN HÀNG
-- status: PENDING | ACCEPTED | COMPLETED | DISPUTED | REJECTED | CANCELLED
-- fee_payer: luôn SELLER (phí sàn do người bán chịu); đơn cũ có thể còn BUYER / SPLIT, chỉ để tham khảo
-- payment_method: luôn CASH (người mua thanh toán trực tiếp cho người bán)
-- =================================================================================

CREATE TABLE IF NOT EXISTS order_requests (
    id BIGSERIAL PRIMARY KEY,
    product_id BIGINT NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    buyer_id BIGINT NOT NULL REFERENCES users(id),
    seller_id BIGINT NOT NULL REFERENCES users(id),
    offered_price NUMERIC(15, 0) NOT NULL,
    meetup_location VARCHAR(255),
    meetup_time VARCHAR(100),
    buyer_note VARCHAR(500),
    seller_note VARCHAR(500),
    status VARCHAR(50) NOT NULL DEFAULT 'PENDING',
    -- Phí sàn chốt tại thời điểm TẠO đơn
    platform_fee_rate NUMERIC(5, 4) DEFAULT 0,
    platform_fee_amount NUMERIC(15, 0) DEFAULT 0,
    final_seller_amount NUMERIC(15, 0),
    final_buyer_amount NUMERIC(15, 0),
    fee_payer VARCHAR(20) DEFAULT 'SELLER',
    fee_tier_id BIGINT REFERENCES platform_fee_tiers(id) ON DELETE SET NULL,
    payment_status VARCHAR(50) DEFAULT 'PENDING_PAYMENT',
    -- Vòng đời & audit
    order_code VARCHAR(20),
    confirmed_at TIMESTAMP,
    completed_at TIMESTAMP,
    cancel_reason VARCHAR(500),
    dispute_reason VARCHAR(500),
    admin_note VARCHAR(500),
    status_updated_by BIGINT REFERENCES users(id) ON DELETE SET NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Nâng cấp DB cũ: bổ sung cột nếu bảng đã tồn tại từ phiên bản trước
ALTER TABLE order_requests ADD COLUMN IF NOT EXISTS order_code VARCHAR(20);
ALTER TABLE order_requests ADD COLUMN IF NOT EXISTS fee_payer VARCHAR(20) DEFAULT 'SELLER';
ALTER TABLE order_requests ADD COLUMN IF NOT EXISTS fee_tier_id BIGINT REFERENCES platform_fee_tiers(id) ON DELETE SET NULL;
ALTER TABLE order_requests ADD COLUMN IF NOT EXISTS final_buyer_amount NUMERIC(15, 0);
ALTER TABLE order_requests ADD COLUMN IF NOT EXISTS confirmed_at TIMESTAMP;
ALTER TABLE order_requests ADD COLUMN IF NOT EXISTS completed_at TIMESTAMP;
ALTER TABLE order_requests ADD COLUMN IF NOT EXISTS cancel_reason VARCHAR(500);
ALTER TABLE order_requests ADD COLUMN IF NOT EXISTS dispute_reason VARCHAR(500);
ALTER TABLE order_requests ADD COLUMN IF NOT EXISTS admin_note VARCHAR(500);
ALTER TABLE order_requests ADD COLUMN IF NOT EXISTS status_updated_by BIGINT REFERENCES users(id) ON DELETE SET NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_order_code ON order_requests(order_code) WHERE order_code IS NOT NULL;

-- Trạng thái đơn: PENDING | ACCEPTED | COMPLETED | REJECTED | CANCELLED | DISPUTED
-- (bản cũ thiếu DISPUTED nên luồng khiếu nại của app bị chặn)
ALTER TABLE order_requests DROP CONSTRAINT IF EXISTS order_requests_status_check;
ALTER TABLE order_requests DROP CONSTRAINT IF EXISTS chk_order_requests_status;
ALTER TABLE order_requests ADD CONSTRAINT chk_order_requests_status
    CHECK (status IN ('PENDING', 'ACCEPTED', 'COMPLETED', 'REJECTED', 'CANCELLED', 'DISPUTED'));

-- Trạng thái tiền của đơn: PENDING (dữ liệu cũ) | PENDING_PAYMENT | FEE_HELD | COMPLETED | WAIVED
-- | FEE_RELEASED | CANCELLED (xem PaymentStatuses.java). Nội dung giống hệt wallet_v3_direct_payment_migration.sql.
ALTER TABLE order_requests DROP CONSTRAINT IF EXISTS chk_orders_payment_status;
ALTER TABLE order_requests ADD CONSTRAINT chk_orders_payment_status CHECK (
    payment_status IS NULL OR payment_status IN (
        'PENDING', 'PENDING_PAYMENT', 'FEE_HELD', 'COMPLETED', 'WAIVED', 'FEE_RELEASED', 'CANCELLED'
    )
);

-- Sinh mã đơn cho dữ liệu cũ chưa có
UPDATE order_requests
SET order_code = 'PD' || LPAD(id::TEXT, 6, '0')
WHERE order_code IS NULL;

UPDATE order_requests SET fee_payer = 'SELLER' WHERE fee_payer IS NULL;
UPDATE order_requests SET completed_at = COALESCE(completed_at, updated_at)
WHERE status = 'COMPLETED' AND completed_at IS NULL;

-- =================================================================================
-- 6. GIAO DỊCH (chỉ sinh khi đơn COMPLETED — nguồn tính doanh thu phí sàn)
-- =================================================================================

CREATE TABLE IF NOT EXISTS transactions (
    id BIGSERIAL PRIMARY KEY,
    order_id BIGINT NOT NULL REFERENCES order_requests(id) ON DELETE CASCADE,
    buyer_id BIGINT NOT NULL REFERENCES users(id),
    seller_id BIGINT NOT NULL REFERENCES users(id),
    product_id BIGINT NOT NULL REFERENCES products(id),
    transaction_amount NUMERIC(15, 0) NOT NULL,
    platform_fee_rate NUMERIC(5, 4) NOT NULL,
    platform_fee_amount NUMERIC(15, 0) NOT NULL,
    seller_receive_amount NUMERIC(15, 0) NOT NULL,
    refunded BOOLEAN NOT NULL DEFAULT FALSE,        -- Dữ liệu cũ (hoàn tiền đơn đã bỏ): đơn mới luôn FALSE
    refunded_at TIMESTAMP,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE transactions ADD COLUMN IF NOT EXISTS refunded BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE transactions ADD COLUMN IF NOT EXISTS refunded_at TIMESTAMP;
-- Mỗi đơn chỉ sinh đúng 1 dòng giao dịch
CREATE UNIQUE INDEX IF NOT EXISTS uq_transactions_order ON transactions(order_id);

-- =================================================================================
-- 7. CẤU HÌNH HỆ THỐNG
-- =================================================================================

CREATE TABLE IF NOT EXISTS platform_settings (
    setting_key VARCHAR(100) PRIMARY KEY,
    value VARCHAR(500) NOT NULL,
    description VARCHAR(500),
    updated_by BIGINT REFERENCES users(id) ON DELETE SET NULL,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

INSERT INTO platform_settings (setting_key, value, description) VALUES
('platform_fee_rate',       '0.05',   'Tỷ lệ phí sàn cơ bản (0.05 = 5%). Dùng khi đơn không khớp bậc phí nào'),
('min_platform_fee',        '2000',   'Phí sàn tối thiểu (VNĐ)'),
('max_platform_fee',        '50000',  'Phí sàn tối đa (VNĐ). 0 = không giới hạn'),
('fee_enabled',             'true',   'Bật/tắt thu phí sàn'),
('fee_round_step',          '1000',   'Làm tròn phí sàn theo bước (VNĐ). 0 = không làm tròn'),
('post_require_approval',   'true',   'Bài đăng phải chờ admin duyệt trước khi hiển thị'),
('max_images_per_post',     '5',      'Số ảnh tối đa mỗi bài đăng'),
('order_auto_cancel_hours', '72',     'Tự động hủy đơn PENDING sau N giờ (0 = tắt)'),
('app_name',                'Chợ Đồ Cũ','Tên ứng dụng hiển thị'),
('min_wallet_balance_to_post', '50000', 'Số dư ví khả dụng tối thiểu để đăng bài bán (VNĐ). 0 = tắt')
ON CONFLICT (setting_key) DO NOTHING;
-- Phí sàn luôn do người bán chịu (không còn fee_payer); ví không rút tiền (không còn min_withdraw_amount)

-- Bậc phí mặc định (chỉ chèn khi bảng còn rỗng)
INSERT INTO platform_fee_tiers (name, min_amount, max_amount, fee_rate, active, priority)
SELECT * FROM (VALUES
    ('Đơn nhỏ (< 100.000đ)',     0::NUMERIC,        100000::NUMERIC,  0.0300::NUMERIC, TRUE, 10),
    ('Đơn vừa (100k - 1 triệu)', 100000::NUMERIC,   1000000::NUMERIC, 0.0400::NUMERIC, TRUE, 20),
    ('Đơn lớn (> 1 triệu)',      1000000::NUMERIC,  NULL::NUMERIC,    0.0500::NUMERIC, TRUE, 30)
) AS v(name, min_amount, max_amount, fee_rate, active, priority)
WHERE NOT EXISTS (SELECT 1 FROM platform_fee_tiers);

-- =================================================================================
-- 8. TƯƠNG TÁC NGƯỜI DÙNG
-- =================================================================================

CREATE TABLE IF NOT EXISTS wishlists (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    product_id BIGINT NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(user_id, product_id)
);

CREATE TABLE IF NOT EXISTS chat_messages (
    id BIGSERIAL PRIMARY KEY,
    sender_id BIGINT NOT NULL REFERENCES users(id),
    receiver_id BIGINT NOT NULL REFERENCES users(id),
    product_id BIGINT REFERENCES products(id) ON DELETE SET NULL,
    content VARCHAR(1000) NOT NULL,             -- tin ảnh không có chú thích thì để chuỗi rỗng
    message_type VARCHAR(30) DEFAULT 'TEXT',   -- TEXT | IMAGE | OFFER | MEETUP | SYSTEM
    image_url VARCHAR(1000),                    -- chỉ có với tin IMAGE
    offered_price NUMERIC(15, 0),
    meetup_location VARCHAR(255),
    meetup_time VARCHAR(100),                   -- "yyyy-MM-ddTHH:mm" theo giờ Việt Nam
    is_read BOOLEAN DEFAULT FALSE,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
-- Nâng cấp DB cũ: thêm cột ảnh và giới hạn loại tin nhắn
ALTER TABLE chat_messages ADD COLUMN IF NOT EXISTS image_url VARCHAR(1000);
UPDATE chat_messages SET message_type = 'TEXT' WHERE message_type IS NULL
    OR message_type NOT IN ('TEXT', 'IMAGE', 'OFFER', 'MEETUP', 'SYSTEM');
ALTER TABLE chat_messages DROP CONSTRAINT IF EXISTS chk_chat_messages_type;
ALTER TABLE chat_messages ADD CONSTRAINT chk_chat_messages_type
    CHECK (message_type IN ('TEXT', 'IMAGE', 'OFFER', 'MEETUP', 'SYSTEM'));

CREATE TABLE IF NOT EXISTS notifications (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    type VARCHAR(100) NOT NULL,
    title VARCHAR(500) NOT NULL,
    message VARCHAR(1000) NOT NULL,
    reference_id BIGINT,
    is_read BOOLEAN DEFAULT FALSE,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS device_tokens (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    token VARCHAR(500) NOT NULL UNIQUE,
    platform VARCHAR(30) NOT NULL DEFAULT 'ANDROID',
    package_name VARCHAR(120),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS reviews (
    id BIGSERIAL PRIMARY KEY,
    order_id BIGINT NOT NULL REFERENCES order_requests(id) ON DELETE CASCADE,
    reviewer_id BIGINT NOT NULL REFERENCES users(id),
    reviewed_user_id BIGINT NOT NULL REFERENCES users(id),
    rating INT NOT NULL CHECK (rating >= 1 AND rating <= 5),
    comment VARCHAR(1000),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(order_id, reviewer_id)
);

CREATE TABLE IF NOT EXISTS reports (
    id BIGSERIAL PRIMARY KEY,
    reporter_id BIGINT NOT NULL REFERENCES users(id),
    product_id BIGINT REFERENCES products(id) ON DELETE SET NULL,
    reason VARCHAR(100) NOT NULL,               -- FAKE_PRODUCT | SPAM | INAPPROPRIATE | FRAUD | OTHER
    detail VARCHAR(1000),
    status VARCHAR(50) NOT NULL DEFAULT 'PENDING', -- PENDING | RESOLVED | DISMISSED
    admin_note VARCHAR(500),
    resolved_by BIGINT REFERENCES users(id) ON DELETE SET NULL,
    resolved_at TIMESTAMP,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- =================================================================================
-- 9. NHẬT KÝ KIỂM DUYỆT
-- =================================================================================

CREATE TABLE IF NOT EXISTS moderation_logs (
    id BIGSERIAL PRIMARY KEY,
    product_id BIGINT REFERENCES products(id) ON DELETE CASCADE,
    admin_id BIGINT REFERENCES users(id) ON DELETE SET NULL,
    action VARCHAR(30) NOT NULL,                -- APPROVE | REJECT | HIDE | UNHIDE | DELETE
    from_status VARCHAR(50),
    to_status VARCHAR(50),
    reason VARCHAR(500),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- =================================================================================
-- 10. INDEX
-- =================================================================================

CREATE INDEX IF NOT EXISTS idx_products_status      ON products(status);
CREATE INDEX IF NOT EXISTS idx_products_seller      ON products(seller_id);
CREATE INDEX IF NOT EXISTS idx_products_category    ON products(category_id);
CREATE INDEX IF NOT EXISTS idx_products_created     ON products(created_at DESC);

CREATE INDEX IF NOT EXISTS idx_orders_buyer         ON order_requests(buyer_id);
CREATE INDEX IF NOT EXISTS idx_orders_seller        ON order_requests(seller_id);
CREATE INDEX IF NOT EXISTS idx_orders_status        ON order_requests(status);
CREATE INDEX IF NOT EXISTS idx_orders_product       ON order_requests(product_id);
CREATE INDEX IF NOT EXISTS idx_orders_created       ON order_requests(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_orders_payment       ON order_requests(payment_status);

CREATE INDEX IF NOT EXISTS idx_transactions_seller  ON transactions(seller_id);
CREATE INDEX IF NOT EXISTS idx_transactions_created ON transactions(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_notifications_user   ON notifications(user_id);
CREATE INDEX IF NOT EXISTS idx_device_tokens_user   ON device_tokens(user_id);
CREATE INDEX IF NOT EXISTS idx_reports_status       ON reports(status);
CREATE INDEX IF NOT EXISTS idx_chat_sender          ON chat_messages(sender_id);
CREATE INDEX IF NOT EXISTS idx_chat_receiver        ON chat_messages(receiver_id);
CREATE INDEX IF NOT EXISTS idx_chat_pair            ON chat_messages(sender_id, receiver_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_chat_unread          ON chat_messages(receiver_id) WHERE is_read = FALSE;
CREATE INDEX IF NOT EXISTS idx_product_images       ON product_images(product_id, id);
CREATE INDEX IF NOT EXISTS idx_products_university  ON products(university_id);
CREATE INDEX IF NOT EXISTS idx_wishlists_user       ON wishlists(user_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_notifications_unread ON notifications(user_id) WHERE is_read = FALSE;
CREATE INDEX IF NOT EXISTS idx_fee_tiers_active     ON platform_fee_tiers(active, priority DESC);
CREATE INDEX IF NOT EXISTS idx_moderation_product   ON moderation_logs(product_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_moderation_admin     ON moderation_logs(admin_id, created_at DESC);

-- =================================================================================
-- 11. VIEW BÁO CÁO DOANH THU PHÍ SÀN (theo tháng)
-- =================================================================================

CREATE OR REPLACE VIEW v_platform_revenue AS
SELECT
    DATE_TRUNC('month', t.created_at)          AS month,
    COUNT(*)                                   AS completed_orders,
    SUM(t.transaction_amount)                  AS gmv,
    SUM(t.platform_fee_amount)                 AS platform_revenue,
    SUM(t.seller_receive_amount)               AS seller_payout,
    ROUND(AVG(t.platform_fee_rate) * 100, 2)   AS avg_fee_percent
FROM transactions t
WHERE t.refunded = FALSE                       -- dữ liệu cũ: đơn đã hoàn tiền không tính doanh thu
GROUP BY DATE_TRUNC('month', t.created_at)
ORDER BY month DESC;


-- =================================================================================
-- 12. VÍ TIỀN & NẠP TIỀN VIETQR (MB 8603042005 HOANG LONG NGU)
--     Sàn KHÔNG giữ tiền hộ giữa người mua và người bán: đơn chỉ thanh toán trực tiếp (CASH).
--     Ví chỉ để nạp tiền, đủ số dư tối thiểu để đăng bài bán và trả phí sàn của người bán:
--       tiền vào: TOPUP (nạp VietQR) | ADMIN_CREDIT;  tiền ra: PLATFORM_FEE | ADMIN_DEBIT;
--       giữ / trả phí sàn khi chấp nhận / hủy đơn: FEE_HOLD | FEE_RELEASE. Không có rút tiền.
-- =================================================================================

ALTER TABLE order_requests ADD COLUMN IF NOT EXISTS payment_method VARCHAR(20) NOT NULL DEFAULT 'CASH';
ALTER TABLE order_requests DROP CONSTRAINT IF EXISTS chk_orders_payment_method;
ALTER TABLE order_requests ADD CONSTRAINT chk_orders_payment_method
    CHECK (payment_method = 'CASH');

CREATE TABLE IF NOT EXISTS wallets (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL UNIQUE REFERENCES users(id) ON DELETE CASCADE,
    balance NUMERIC(15, 0) NOT NULL DEFAULT 0 CHECK (balance >= 0),
    locked_balance NUMERIC(15, 0) NOT NULL DEFAULT 0 CHECK (locked_balance >= 0),
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS wallet_deposit_requests (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    deposit_code VARCHAR(40) NOT NULL UNIQUE,
    amount NUMERIC(15, 0) NOT NULL CHECK (amount > 0),
    bank_code VARCHAR(20) NOT NULL DEFAULT 'MB',
    account_no VARCHAR(40) NOT NULL DEFAULT '8603042005',
    account_name VARCHAR(120) NOT NULL DEFAULT 'HOANG LONG NGU',
    transfer_content VARCHAR(120) NOT NULL,
    qr_url VARCHAR(1000) NOT NULL,
    proof_image_url VARCHAR(1000),
    status VARCHAR(30) NOT NULL DEFAULT 'PENDING',
    user_confirmed_at TIMESTAMP,
    admin_note VARCHAR(500),
    approved_by BIGINT REFERENCES users(id) ON DELETE SET NULL,
    approved_at TIMESTAMP,
    provider_ref VARCHAR(120),
    credited_amount NUMERIC(15, 0),                 -- Số tiền THỰC cộng ví (có thể khác số yêu cầu)
    expires_at TIMESTAMP,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_deposit_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED'))
);

ALTER TABLE wallet_deposit_requests ADD COLUMN IF NOT EXISTS credited_amount NUMERIC(15, 0);
ALTER TABLE wallet_deposit_requests DROP CONSTRAINT IF EXISTS chk_deposit_credited_amount;
ALTER TABLE wallet_deposit_requests ADD CONSTRAINT chk_deposit_credited_amount
    CHECK (credited_amount IS NULL OR credited_amount > 0);

-- Sổ cái: amount = thay đổi số dư KHẢ DỤNG; locked_before/after = số dư BỊ GIỮ (phí sàn đang giữ);
-- actor_id = admin thao tác; idempotency_key chống ghi trùng khi admin bấm 2 lần
CREATE TABLE IF NOT EXISTS wallet_transactions (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    type VARCHAR(30) NOT NULL,
    amount NUMERIC(15, 0) NOT NULL,
    balance_before NUMERIC(15, 0) NOT NULL,
    balance_after NUMERIC(15, 0) NOT NULL,
    locked_before NUMERIC(15, 0),
    locked_after NUMERIC(15, 0),
    reference_type VARCHAR(30),                     -- DEPOSIT | ORDER | ADMIN
    reference_id BIGINT,
    description VARCHAR(500),
    actor_id BIGINT REFERENCES users(id) ON DELETE SET NULL,
    idempotency_key VARCHAR(64),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE wallet_transactions ADD COLUMN IF NOT EXISTS locked_before NUMERIC(15, 0);
ALTER TABLE wallet_transactions ADD COLUMN IF NOT EXISTS locked_after NUMERIC(15, 0);
ALTER TABLE wallet_transactions ADD COLUMN IF NOT EXISTS actor_id BIGINT REFERENCES users(id) ON DELETE SET NULL;
ALTER TABLE wallet_transactions ADD COLUMN IF NOT EXISTS idempotency_key VARCHAR(64);
-- 6 loại giao dịch ví (xem WalletTxType.java). Nội dung giống hệt wallet_v3_direct_payment_migration.sql.
ALTER TABLE wallet_transactions DROP CONSTRAINT IF EXISTS chk_wallet_tx_type;
ALTER TABLE wallet_transactions ADD CONSTRAINT chk_wallet_tx_type CHECK (type IN (
    'TOPUP', 'FEE_HOLD', 'FEE_RELEASE', 'PLATFORM_FEE', 'ADMIN_CREDIT', 'ADMIN_DEBIT'
));

CREATE INDEX IF NOT EXISTS idx_wallets_user    ON wallets(user_id);
CREATE INDEX IF NOT EXISTS idx_deposits_user   ON wallet_deposit_requests(user_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_deposits_status ON wallet_deposit_requests(status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_deposits_code   ON wallet_deposit_requests(deposit_code);
CREATE INDEX IF NOT EXISTS idx_wallet_tx_user  ON wallet_transactions(user_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_wallet_tx_ref   ON wallet_transactions(reference_type, reference_id);

CREATE UNIQUE INDEX IF NOT EXISTS uq_wallet_tx_idempotency
    ON wallet_transactions(idempotency_key) WHERE idempotency_key IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_wallet_tx_actor
    ON wallet_transactions(actor_id) WHERE actor_id IS NOT NULL;
-- Mỗi giao dịch ngân hàng chỉ được cộng ví một lần
CREATE UNIQUE INDEX IF NOT EXISTS uq_deposits_provider_ref
    ON wallet_deposit_requests(provider_ref) WHERE provider_ref IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_deposits_expiry
    ON wallet_deposit_requests(expires_at) WHERE status = 'PENDING' AND user_confirmed_at IS NULL;

-- =================================================================================
-- 13. VÍ DOANH THU SÀN (thu nhập admin / nền tảng) — tách riêng khỏi ví cá nhân của admin
--     Đơn hoàn tất: ví người bán -phí (PLATFORM_FEE), ví sàn +phí (FEE_INCOME) trong cùng 1 transaction.
--     Ví sàn chỉ thu phí sàn, không hoàn phí đơn đã hoàn tất.
--     Bảo toàn: tổng tiền vào (TOPUP + ADMIN_CREDIT) - tổng tiền ra (ADMIN_DEBIT)
--               = tổng ví người dùng (khả dụng + phí đang giữ) + ví sàn.
-- =================================================================================

CREATE TABLE IF NOT EXISTS platform_wallet (
    id INTEGER PRIMARY KEY,
    balance NUMERIC(15, 0) NOT NULL DEFAULT 0,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_platform_wallet_singleton CHECK (id = 1),
    CONSTRAINT chk_platform_wallet_balance CHECK (balance >= 0)
);
INSERT INTO platform_wallet (id, balance) VALUES (1, 0) ON CONFLICT (id) DO NOTHING;

CREATE TABLE IF NOT EXISTS platform_wallet_transactions (
    id BIGSERIAL PRIMARY KEY,
    type VARCHAR(30) NOT NULL,                      -- FEE_INCOME (thu phí sàn khi đơn hoàn tất)
    amount NUMERIC(15, 0) NOT NULL,                 -- Luôn dương: số phí sàn thu vào
    balance_before NUMERIC(15, 0) NOT NULL,
    balance_after NUMERIC(15, 0) NOT NULL,
    order_id BIGINT REFERENCES order_requests(id) ON DELETE SET NULL,
    order_code VARCHAR(20),
    user_id BIGINT REFERENCES users(id) ON DELETE SET NULL,     -- Người bán bị trừ phí
    actor_id BIGINT REFERENCES users(id) ON DELETE SET NULL,    -- Admin thao tác (nếu có)
    description VARCHAR(500),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_platform_tx_type CHECK (type = 'FEE_INCOME'),
    CONSTRAINT chk_platform_tx_amount CHECK (amount > 0),
    CONSTRAINT chk_platform_tx_balance CHECK (balance_after = balance_before + amount AND balance_after >= 0)
);
-- DB tạo bằng bản cũ (còn FEE_REFUND): cập nhật ràng buộc, giống hệt wallet_v3_direct_payment_migration.sql
ALTER TABLE platform_wallet_transactions DROP CONSTRAINT IF EXISTS chk_platform_tx_type;
ALTER TABLE platform_wallet_transactions ADD CONSTRAINT chk_platform_tx_type
    CHECK (type = 'FEE_INCOME');
ALTER TABLE platform_wallet_transactions DROP CONSTRAINT IF EXISTS chk_platform_tx_amount;
ALTER TABLE platform_wallet_transactions ADD CONSTRAINT chk_platform_tx_amount
    CHECK (amount > 0);
-- Mỗi đơn chỉ thu phí sàn 1 lần
CREATE UNIQUE INDEX IF NOT EXISTS uq_platform_tx_order_type
    ON platform_wallet_transactions(order_id, type) WHERE order_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_platform_tx_created ON platform_wallet_transactions(created_at DESC);

-- =================================================================================
-- 14. BẢO MẬT DỮ LIỆU TIỀN: chỉ backend (role postgres) đọc/ghi.
--     Khóa publishable (anon/authenticated) của Supabase không được chạm vào các bảng này.
--     Bỏ qua trên Postgres thường (không có role anon/authenticated).
-- =================================================================================

ALTER TABLE wallets                      ENABLE ROW LEVEL SECURITY;
ALTER TABLE wallet_deposit_requests      ENABLE ROW LEVEL SECURITY;
ALTER TABLE wallet_transactions          ENABLE ROW LEVEL SECURITY;
ALTER TABLE transactions                 ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform_wallet              ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform_wallet_transactions ENABLE ROW LEVEL SECURITY;

DO $$
DECLARE
    r TEXT;
    t TEXT;
    k "char";
BEGIN
    FOREACH r IN ARRAY ARRAY['anon', 'authenticated'] LOOP
        CONTINUE WHEN NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = r);
        FOREACH t IN ARRAY ARRAY[
            'wallets', 'wallet_deposit_requests', 'wallet_transactions',
            'transactions', 'device_tokens', 'v_platform_revenue',
            'platform_wallet', 'platform_wallet_transactions',
            'wallets_id_seq', 'wallet_deposit_requests_id_seq', 'wallet_transactions_id_seq',
            'platform_wallet_transactions_id_seq'
        ] LOOP
            SELECT c.relkind INTO k
            FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
            WHERE n.nspname = 'public' AND c.relname = t;
            IF k = 'S' THEN
                EXECUTE format('REVOKE ALL ON SEQUENCE public.%I FROM %I', t, r);
            ELSIF k IS NOT NULL THEN
                EXECUTE format('REVOKE ALL ON TABLE public.%I FROM %I', t, r);
            END IF;
        END LOOP;
    END LOOP;
END $$;
