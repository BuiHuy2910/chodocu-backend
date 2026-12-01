-- =================================================================================
-- PASSUNI / CHỢ ĐỒ CŨ — MIGRATION VÍ TIỀN & NẠP TIỀN VIETQR (MB 8603042005)
-- Chạy trực tiếp trên Supabase SQL Editor (idempotent, chạy lại không lỗi)
--
-- LƯU Ý: thanh toán bằng ví (WALLET / Escrow) trong file này ĐÃ BỎ ở wallet_v3_direct_payment_migration.sql
-- (người mua thanh toán trực tiếp cho người bán, sàn không giữ tiền hộ). Thứ tự: file này -> v2 -> v3.
-- Không chạy lại file này sau v3 (nó nới lại ràng buộc payment_method cho phép WALLET).
-- =================================================================================

-- 1. Bổ sung phương thức thanh toán trên đơn hàng: CASH (tiền mặt) | WALLET (ví giữ tiền Escrow)
ALTER TABLE order_requests ADD COLUMN IF NOT EXISTS payment_method VARCHAR(20) NOT NULL DEFAULT 'CASH';
ALTER TABLE order_requests DROP CONSTRAINT IF EXISTS chk_orders_payment_method;
ALTER TABLE order_requests ADD CONSTRAINT chk_orders_payment_method
    CHECK (payment_method IN ('CASH', 'WALLET'));

-- 2. Bảng ví người dùng (1-1 với users, dùng optimistic locking `version` chống race condition)
CREATE TABLE IF NOT EXISTS wallets (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL UNIQUE REFERENCES users(id) ON DELETE CASCADE,
    balance NUMERIC(15, 0) NOT NULL DEFAULT 0 CHECK (balance >= 0),
    locked_balance NUMERIC(15, 0) NOT NULL DEFAULT 0 CHECK (locked_balance >= 0),
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Tự tạo ví 0đ cho tất cả user đã tồn tại
INSERT INTO wallets (user_id, balance, locked_balance)
SELECT id, 0, 0 FROM users
ON CONFLICT (user_id) DO NOTHING;

-- 3. Bảng yêu cầu nạp tiền qua VietQR (MB 8603042005 HOANG LONG NGU)
CREATE TABLE IF NOT EXISTS wallet_deposit_requests (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    deposit_code VARCHAR(40) NOT NULL UNIQUE,       -- VD: PASSUNI000123 (nội dung CK đối soát)
    amount NUMERIC(15, 0) NOT NULL CHECK (amount > 0),
    bank_code VARCHAR(20) NOT NULL DEFAULT 'MB',
    account_no VARCHAR(40) NOT NULL DEFAULT '8603042005',
    account_name VARCHAR(120) NOT NULL DEFAULT 'HOANG LONG NGU',
    transfer_content VARCHAR(120) NOT NULL,
    qr_url VARCHAR(1000) NOT NULL,
    proof_image_url VARCHAR(1000),                  -- Ảnh biên lai (tuỳ chọn)
    status VARCHAR(30) NOT NULL DEFAULT 'PENDING',  -- PENDING | APPROVED | REJECTED | EXPIRED
    user_confirmed_at TIMESTAMP,                    -- Thời điểm user bấm "Tôi đã chuyển khoản"
    admin_note VARCHAR(500),
    approved_by BIGINT REFERENCES users(id) ON DELETE SET NULL,
    approved_at TIMESTAMP,
    provider_ref VARCHAR(120),                      -- Mã giao dịch ngân hàng (khi duyệt qua webhook SePay/Casso)
    expires_at TIMESTAMP,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_deposit_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED'))
);

-- 4. Sổ cái lịch sử biến động số dư ví
CREATE TABLE IF NOT EXISTS wallet_transactions (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    type VARCHAR(30) NOT NULL,                      -- TOPUP | ORDER_LOCK | ORDER_UNLOCK | ORDER_PAY | ORDER_RECEIVE | PLATFORM_FEE | REFUND
    amount NUMERIC(15, 0) NOT NULL,                 -- Dương = cộng ví, Âm = trừ ví
    balance_before NUMERIC(15, 0) NOT NULL,
    balance_after NUMERIC(15, 0) NOT NULL,
    reference_type VARCHAR(30),                     -- DEPOSIT | ORDER
    reference_id BIGINT,
    description VARCHAR(500),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_wallet_tx_type CHECK (
        type IN ('TOPUP', 'ORDER_LOCK', 'ORDER_UNLOCK', 'ORDER_PAY', 'ORDER_RECEIVE', 'PLATFORM_FEE', 'REFUND')
    )
);

-- 5. Index tối ưu truy vấn
CREATE INDEX IF NOT EXISTS idx_wallets_user           ON wallets(user_id);
CREATE INDEX IF NOT EXISTS idx_deposits_user          ON wallet_deposit_requests(user_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_deposits_status        ON wallet_deposit_requests(status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_deposits_code          ON wallet_deposit_requests(deposit_code);
CREATE INDEX IF NOT EXISTS idx_wallet_tx_user         ON wallet_transactions(user_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_wallet_tx_ref          ON wallet_transactions(reference_type, reference_id);
