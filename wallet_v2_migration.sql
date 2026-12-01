-- =================================================================================
-- PASSUNI / CHỢ ĐỒ CŨ — MIGRATION VÍ v2
--   * Sổ cái đầy đủ: số dư bị giữ trước/sau, người thao tác (admin), khóa chống ghi trùng
--   * Rút tiền về ngân hàng (wallet_withdrawal_requests)
--   * Nạp/trừ tiền thủ công bởi admin (ADMIN_CREDIT / ADMIN_DEBIT), giữ/trả phí sàn đơn tiền mặt
--   * Hoàn tiền đơn đã hoàn tất (transactions.refunded), doanh thu bỏ đơn đã hoàn
--   * Ví doanh thu sàn (thu nhập admin): phí sàn trừ ví người bán khi đơn hoàn tất được cộng vào đây
--   * Cấu hình: số dư tối thiểu để đăng bài bán, số tiền rút tối thiểu
--
-- Chạy SAU wallet_migration.sql. Idempotent: chạy lại nhiều lần không lỗi, không mất dữ liệu.
-- Chạy trọn file trong MỘT transaction (SQL Editor của Supabase chạy cả file một lần;
-- với psql dùng: psql -v ON_ERROR_STOP=1 --single-transaction -f wallet_v2_migration.sql).
--
-- Thứ tự triển khai: (1) file này -> (2) supabase_direct_setup.sql -> (3) backend -> (4) web admin -> (5) app.
-- Không tạo hàm nào ở schema public (hàm public tự động gọi được qua /rest/v1/rpc bằng khóa publishable).
--
-- LƯU Ý: rút tiền về ngân hàng, thanh toán bằng ví (escrow), hoàn tiền đơn và cấu hình min_withdraw_amount
-- trong file này ĐÃ BỎ ở wallet_v3_direct_payment_migration.sql (sàn không giữ tiền hộ, ví không rút tiền).
-- Luôn chạy v3 ngay sau file này; không chạy lại file này sau v3 (nó tạo lại bảng rút tiền, nới lại ràng buộc).
-- =================================================================================

-- ---------------------------------------------------------------------------------
-- 1. Sổ cái biến động ví
--    amount        = thay đổi số dư KHẢ DỤNG (dương = cộng, âm = trừ)
--    locked_before/after = số dư BỊ GIỮ trước/sau (escrow, phí sàn tạm giữ, tiền đang rút)
--    actor_id      = admin thực hiện (NULL = người dùng / hệ thống)
--    idempotency_key = mã yêu cầu của admin, chống bấm 2 lần cộng 2 lần
-- ---------------------------------------------------------------------------------
ALTER TABLE wallet_transactions ADD COLUMN IF NOT EXISTS locked_before NUMERIC(15, 0);
ALTER TABLE wallet_transactions ADD COLUMN IF NOT EXISTS locked_after NUMERIC(15, 0);
ALTER TABLE wallet_transactions ADD COLUMN IF NOT EXISTS actor_id BIGINT REFERENCES users(id) ON DELETE SET NULL;
ALTER TABLE wallet_transactions ADD COLUMN IF NOT EXISTS idempotency_key VARCHAR(64);

ALTER TABLE wallet_transactions DROP CONSTRAINT IF EXISTS chk_wallet_tx_type;
ALTER TABLE wallet_transactions ADD CONSTRAINT chk_wallet_tx_type CHECK (type IN (
    'TOPUP', 'ORDER_LOCK', 'ORDER_UNLOCK', 'ORDER_PAY', 'ORDER_RECEIVE', 'PLATFORM_FEE', 'REFUND',
    'FEE_HOLD', 'FEE_RELEASE', 'WITHDRAW_HOLD', 'WITHDRAW', 'WITHDRAW_RELEASE', 'ADMIN_CREDIT', 'ADMIN_DEBIT'
));

CREATE UNIQUE INDEX IF NOT EXISTS uq_wallet_tx_idempotency
    ON wallet_transactions(idempotency_key) WHERE idempotency_key IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_wallet_tx_actor
    ON wallet_transactions(actor_id) WHERE actor_id IS NOT NULL;

-- ---------------------------------------------------------------------------------
-- 2. Lệnh nạp VietQR
--    credited_amount = số tiền THỰC cộng vào ví (theo sao kê / webhook), có thể khác số yêu cầu
--    provider_ref    = mã giao dịch ngân hàng: mỗi giao dịch chỉ được cộng ví MỘT lần
-- ---------------------------------------------------------------------------------
ALTER TABLE wallet_deposit_requests ADD COLUMN IF NOT EXISTS credited_amount NUMERIC(15, 0);
ALTER TABLE wallet_deposit_requests DROP CONSTRAINT IF EXISTS chk_deposit_credited_amount;
ALTER TABLE wallet_deposit_requests ADD CONSTRAINT chk_deposit_credited_amount
    CHECK (credited_amount IS NULL OR credited_amount > 0);

UPDATE wallet_deposit_requests
SET credited_amount = amount
WHERE status = 'APPROVED' AND credited_amount IS NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_deposits_provider_ref
    ON wallet_deposit_requests(provider_ref) WHERE provider_ref IS NOT NULL;
-- Job hết hạn lệnh nạp: chỉ quét lệnh PENDING người dùng chưa báo đã chuyển
CREATE INDEX IF NOT EXISTS idx_deposits_expiry
    ON wallet_deposit_requests(expires_at) WHERE status = 'PENDING' AND user_confirmed_at IS NULL;

-- ---------------------------------------------------------------------------------
-- 3. Lệnh rút tiền về ngân hàng
--    Tạo lệnh: tiền chuyển từ số dư khả dụng sang số dư bị giữ (WITHDRAW_HOLD).
--    Admin chuyển khoản xong: APPROVED, trừ hẳn khỏi số dư bị giữ (WITHDRAW).
--    Admin từ chối / người dùng hủy: REJECTED / CANCELLED, trả lại số dư khả dụng (WITHDRAW_RELEASE).
-- ---------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS wallet_withdrawal_requests (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    amount NUMERIC(15, 0) NOT NULL,
    bank_code VARCHAR(20),
    bank_name VARCHAR(120) NOT NULL,
    account_no VARCHAR(40) NOT NULL,
    account_name VARCHAR(120) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    user_note VARCHAR(500),
    admin_note VARCHAR(500),
    provider_ref VARCHAR(120),                      -- Mã giao dịch chuyển khoản của admin
    processed_by BIGINT REFERENCES users(id) ON DELETE SET NULL,
    processed_at TIMESTAMP,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_withdrawal_amount CHECK (amount > 0),
    CONSTRAINT chk_withdrawal_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED'))
);

CREATE INDEX IF NOT EXISTS idx_withdrawals_user   ON wallet_withdrawal_requests(user_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_withdrawals_status ON wallet_withdrawal_requests(status, created_at DESC);
-- Mỗi người dùng chỉ có tối đa 1 lệnh rút đang chờ xử lý
CREATE UNIQUE INDEX IF NOT EXISTS uq_withdrawals_one_pending
    ON wallet_withdrawal_requests(user_id) WHERE status = 'PENDING';

-- ---------------------------------------------------------------------------------
-- 4. Trạng thái tiền của đơn hàng (order_requests.payment_status)
--    PENDING (dữ liệu cũ) | PENDING_PAYMENT | ESCROW_LOCKED | FEE_HELD | COMPLETED | WAIVED
--    | REFUNDED | FEE_RELEASED | CANCELLED
-- ---------------------------------------------------------------------------------
ALTER TABLE order_requests DROP CONSTRAINT IF EXISTS chk_orders_payment_status;
ALTER TABLE order_requests ADD CONSTRAINT chk_orders_payment_status CHECK (
    payment_status IS NULL OR payment_status IN (
        'PENDING', 'PENDING_PAYMENT', 'ESCROW_LOCKED', 'FEE_HELD', 'COMPLETED', 'WAIVED',
        'REFUNDED', 'FEE_RELEASED', 'CANCELLED'
    )
);

-- ---------------------------------------------------------------------------------
-- 5. Giao dịch hoàn tất (nguồn doanh thu): đánh dấu đơn đã hoàn tiền, mỗi đơn chỉ 1 dòng
-- ---------------------------------------------------------------------------------
ALTER TABLE transactions ADD COLUMN IF NOT EXISTS refunded BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE transactions ADD COLUMN IF NOT EXISTS refunded_at TIMESTAMP;
CREATE UNIQUE INDEX IF NOT EXISTS uq_transactions_order ON transactions(order_id);

-- Doanh thu phí sàn theo tháng: không tính đơn đã hoàn tiền (giữ nguyên tên/thứ tự cột)
CREATE OR REPLACE VIEW v_platform_revenue AS
SELECT
    DATE_TRUNC('month', t.created_at)          AS month,
    COUNT(*)                                   AS completed_orders,
    SUM(t.transaction_amount)                  AS gmv,
    SUM(t.platform_fee_amount)                 AS platform_revenue,
    SUM(t.seller_receive_amount)               AS seller_payout,
    ROUND(AVG(t.platform_fee_rate) * 100, 2)   AS avg_fee_percent
FROM transactions t
WHERE t.refunded = FALSE
GROUP BY DATE_TRUNC('month', t.created_at)
ORDER BY month DESC;

-- ---------------------------------------------------------------------------------
-- 6. Ví doanh thu sàn (thu nhập admin / nền tảng) — tách riêng khỏi ví cá nhân của admin
--    Đơn hoàn tất: ví người bán -phí (PLATFORM_FEE) và ví sàn +phí (FEE_INCOME) trong cùng 1 transaction.
--    Admin hoàn tiền đơn: ví sàn -phí (FEE_REFUND), ví người bán được hoàn phí.
--    Bảo toàn: tổng nạp - tổng rút = tổng ví người dùng (khả dụng + tạm giữ) + ví sàn.
-- ---------------------------------------------------------------------------------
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
    type VARCHAR(30) NOT NULL,                      -- FEE_INCOME | FEE_REFUND
    amount NUMERIC(15, 0) NOT NULL,                 -- Dương = sàn thu vào, âm = sàn trả ra
    balance_before NUMERIC(15, 0) NOT NULL,
    balance_after NUMERIC(15, 0) NOT NULL,
    order_id BIGINT REFERENCES order_requests(id) ON DELETE SET NULL,
    order_code VARCHAR(20),
    user_id BIGINT REFERENCES users(id) ON DELETE SET NULL,     -- Người bán bị trừ / được hoàn phí
    actor_id BIGINT REFERENCES users(id) ON DELETE SET NULL,    -- Admin thao tác (nếu có)
    description VARCHAR(500),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_platform_tx_type CHECK (type IN ('FEE_INCOME', 'FEE_REFUND')),
    CONSTRAINT chk_platform_tx_amount CHECK (
        (type = 'FEE_INCOME' AND amount > 0) OR (type = 'FEE_REFUND' AND amount < 0)
    ),
    CONSTRAINT chk_platform_tx_balance CHECK (balance_after = balance_before + amount AND balance_after >= 0)
);
-- Mỗi đơn chỉ thu phí 1 lần và hoàn phí tối đa 1 lần
CREATE UNIQUE INDEX IF NOT EXISTS uq_platform_tx_order_type
    ON platform_wallet_transactions(order_id, type) WHERE order_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_platform_tx_created ON platform_wallet_transactions(created_at DESC);

-- ---------------------------------------------------------------------------------
-- 7. Cấu hình hệ thống (admin sửa được trong trang Cài đặt)
-- ---------------------------------------------------------------------------------
INSERT INTO platform_settings (setting_key, value, description) VALUES
('min_wallet_balance_to_post', '50000', 'Số dư ví khả dụng tối thiểu để đăng bài bán (VNĐ). 0 = tắt'),
('min_withdraw_amount',        '50000', 'Số tiền rút tối thiểu mỗi lệnh (VNĐ)')
ON CONFLICT (setting_key) DO NOTHING;

-- ---------------------------------------------------------------------------------
-- 8. Bảo mật: chỉ backend (role postgres) đọc/ghi dữ liệu tiền.
--    Khóa publishable (anon/authenticated) trên Supabase không được chạm vào các bảng này.
--    (Bỏ qua trên Postgres thường không có role anon/authenticated.)
-- ---------------------------------------------------------------------------------
ALTER TABLE wallets                      ENABLE ROW LEVEL SECURITY;
ALTER TABLE wallet_deposit_requests      ENABLE ROW LEVEL SECURITY;
ALTER TABLE wallet_transactions          ENABLE ROW LEVEL SECURITY;
ALTER TABLE wallet_withdrawal_requests   ENABLE ROW LEVEL SECURITY;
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
            'wallets', 'wallet_deposit_requests', 'wallet_transactions', 'wallet_withdrawal_requests',
            'transactions', 'device_tokens', 'v_platform_revenue',
            'platform_wallet', 'platform_wallet_transactions',
            'wallets_id_seq', 'wallet_deposit_requests_id_seq', 'wallet_transactions_id_seq',
            'wallet_withdrawal_requests_id_seq', 'platform_wallet_transactions_id_seq'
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
