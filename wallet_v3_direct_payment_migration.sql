-- =================================================================================
-- PASSUNI / CHỢ ĐỒ CŨ — MIGRATION VÍ v3: THANH TOÁN TRỰC TIẾP, SÀN KHÔNG GIỮ TIỀN HỘ
--
-- Mô hình sau migration:
--   * Người mua thanh toán TRỰC TIẾP cho người bán (tiền mặt / chuyển khoản giữa hai bên). Sàn chỉ là trung gian
--     thu phí: không giữ tiền hộ, không còn thanh toán bằng ví (WALLET / Escrow), không còn rút tiền về ngân hàng.
--   * Người mua không cần ví và không trả gì cho sàn.
--   * Ví chỉ để nạp tiền (VietQR, hoặc admin cộng tiền), đủ số dư tối thiểu để đăng bài bán
--     (min_wallet_balance_to_post, mặc định 50.000 đ) và bị trừ dần phí sàn.
--   * Phí sàn luôn do NGƯỜI BÁN chịu: giữ khi chấp nhận đơn (FEE_HOLD), trừ hẳn khi hoàn tất (PLATFORM_FEE, cộng vào
--     ví doanh thu sàn FEE_INCOME), trả lại khi đơn đã chấp nhận bị hủy / từ chối (FEE_RELEASE).
--   * Tiền chỉ vào ví qua TOPUP / ADMIN_CREDIT và chỉ ra qua PLATFORM_FEE / ADMIN_DEBIT.
--
-- File này làm theo thứ tự:
--   0. Kiểm tra an toàn. Gặp một trong các trường hợp sau thì DỪNG và không đổi gì cả:
--        còn đơn thanh toán bằng ví; sổ cái ví còn loại giao dịch đã bỏ (escrow / hoàn tiền / rút tiền);
--        còn lệnh rút tiền; còn đơn có trạng thái thanh toán đã bỏ (ESCROW_LOCKED, REFUNDED...);
--        ví doanh thu sàn có giao dịch khác "thu phí sàn" (FEE_REFUND).
--   1. Xóa hàm cũ ở schema public còn dùng tới rút tiền / thanh toán ví / escrow / hoàn tiền, để không RPC nào tạo
--      được đơn ví hay lệnh rút tiền. Làm TRƯỚC bước 2 vì hàm viết kiểu SQL chuẩn (RETURN / BEGIN ATOMIC) phụ thuộc
--      trực tiếp vào bảng rút tiền. API gọi thẳng bản mới (supabase_direct_setup.sql) không dùng tới các thứ này.
--   2. Xóa bảng wallet_withdrawal_requests (chỉ mục, sequence, quyền, chính sách RLS của bảng đi theo bảng).
--   3. Siết ràng buộc: payment_method chỉ 'CASH'; payment_status còn 7 giá trị; sổ cái ví còn 6 loại giao dịch;
--      ví doanh thu sàn chỉ ghi FEE_INCOME với số tiền dương.
--   4. Xóa cấu hình đã bỏ: fee_payer (phí luôn do người bán chịu), min_withdraw_amount (không còn rút tiền).
--
-- Chạy SAU wallet_migration.sql và wallet_v2_migration.sql. DB cài mới từ database_schema.sql đã ở đúng trạng thái
-- này nên chạy file này không đổi gì. Idempotent: chạy lại nhiều lần không lỗi, không đổi thêm gì.
-- Cả file là MỘT transaction (BEGIN ... COMMIT): lỗi ở bất kỳ bước nào thì không thay đổi nào được ghi.
--   Supabase SQL Editor: dán và chạy cả file.
--   psql: psql -v ON_ERROR_STOP=1 -f wallet_v3_direct_payment_migration.sql
--         (KHÔNG thêm --single-transaction vì file đã tự mở / đóng transaction).
--
-- Thứ tự triển khai: (1) file này -> (2) chạy lại supabase_direct_setup.sql -> (3) backend -> (4) web admin -> (5) app.
-- Nếu bước kiểm tra báo còn đơn thanh toán bằng ví: để backend đang chạy hoàn tất / hủy hết các đơn đó trước
-- (đơn ví đang dở vẫn hoàn tất bình thường), rồi mới chạy lại file này và triển khai backend mới.
-- Sau file này KHÔNG chạy lại wallet_migration.sql / wallet_v2_migration.sql (chúng nới lại ràng buộc cũ).
-- Không tạo hàm nào ở schema public (hàm public tự động gọi được qua /rest/v1/rpc bằng khóa publishable).
-- =================================================================================

BEGIN;

-- ---------------------------------------------------------------------------------
-- 0. Kiểm tra an toàn: dừng toàn bộ nếu còn dữ liệu của tính năng đã bỏ
-- ---------------------------------------------------------------------------------
DO $$
DECLARE
    v_count BIGINT;
    v_list  TEXT;
BEGIN
    IF to_regclass('public.wallet_transactions') IS NULL
       OR to_regclass('public.platform_wallet_transactions') IS NULL
       OR NOT EXISTS (SELECT 1 FROM information_schema.columns
                      WHERE table_schema = 'public' AND table_name = 'order_requests'
                        AND column_name = 'payment_method') THEN
        RAISE EXCEPTION 'Dừng migration v3: chưa có cấu trúc ví v2. Hãy chạy wallet_migration.sql và wallet_v2_migration.sql trước rồi chạy lại file này. Chưa có thay đổi nào được ghi.';
    END IF;

    -- Đơn thanh toán bằng ví (người mua đang bị tạm giữ tiền)
    SELECT count(*) INTO v_count FROM order_requests WHERE payment_method <> 'CASH';
    IF v_count > 0 THEN
        SELECT string_agg(s.code, ', ') INTO v_list
        FROM (SELECT coalesce(o.order_code, '#' || o.id) AS code
              FROM order_requests o
              WHERE o.payment_method <> 'CASH'
              ORDER BY o.id
              LIMIT 10) s;
        RAISE EXCEPTION 'Dừng migration v3: còn % đơn thanh toán bằng ví (payment_method = WALLET), ví dụ: %. Hãy để backend đang chạy hoàn tất hoặc hủy hết các đơn này (đơn ví đang dở vẫn hoàn tất bình thường) rồi chạy lại file này. Chưa có thay đổi nào được ghi.',
            v_count, v_list;
    END IF;

    -- Sổ cái ví: chỉ còn 6 loại giao dịch. Không xóa lịch sử tiền, phải đối soát trước.
    SELECT count(*), string_agg(DISTINCT t.type, ', ' ORDER BY t.type) INTO v_count, v_list
    FROM wallet_transactions t
    WHERE t.type NOT IN ('TOPUP', 'FEE_HOLD', 'FEE_RELEASE', 'PLATFORM_FEE', 'ADMIN_CREDIT', 'ADMIN_DEBIT');
    IF v_count > 0 THEN
        RAISE EXCEPTION 'Dừng migration v3: sổ cái ví còn % giao dịch thuộc loại đã bỏ (%). Hãy đối soát và xử lý các giao dịch này trước rồi chạy lại file này. Chưa có thay đổi nào được ghi.',
            v_count, v_list;
    END IF;

    -- Lệnh rút tiền về ngân hàng
    IF to_regclass('public.wallet_withdrawal_requests') IS NOT NULL THEN
        EXECUTE 'SELECT count(*) FROM public.wallet_withdrawal_requests' INTO v_count;
        IF v_count > 0 THEN
            RAISE EXCEPTION 'Dừng migration v3: bảng wallet_withdrawal_requests còn % lệnh rút tiền. Hãy xử lý xong và lưu trữ các lệnh này trước rồi chạy lại file này. Chưa có thay đổi nào được ghi.',
                v_count;
        END IF;
    END IF;

    -- Trạng thái thanh toán của đơn: chỉ còn 7 giá trị
    SELECT count(*), string_agg(DISTINCT o.payment_status, ', ' ORDER BY o.payment_status) INTO v_count, v_list
    FROM order_requests o
    WHERE o.payment_status IS NOT NULL
      AND o.payment_status NOT IN ('PENDING', 'PENDING_PAYMENT', 'FEE_HELD', 'COMPLETED', 'WAIVED',
                                   'FEE_RELEASED', 'CANCELLED');
    IF v_count > 0 THEN
        RAISE EXCEPTION 'Dừng migration v3: còn % đơn có trạng thái thanh toán đã bỏ (%). Hãy để backend đang chạy xử lý xong các đơn này rồi chạy lại file này. Chưa có thay đổi nào được ghi.',
            v_count, v_list;
    END IF;

    -- Ví doanh thu sàn: chỉ còn giao dịch thu phí sàn
    SELECT count(*) INTO v_count
    FROM platform_wallet_transactions
    WHERE type <> 'FEE_INCOME' OR amount <= 0;
    IF v_count > 0 THEN
        RAISE EXCEPTION 'Dừng migration v3: ví doanh thu sàn còn % giao dịch không phải thu phí sàn (FEE_REFUND / số tiền không dương). Hãy đối soát các giao dịch này trước rồi chạy lại file này. Chưa có thay đổi nào được ghi.',
            v_count;
    END IF;
END $$;

-- ---------------------------------------------------------------------------------
-- 1. Hàm cũ ở schema public còn dùng tới rút tiền / thanh toán ví / escrow / hoàn tiền -> xóa
--    (không đụng hàm của extension). Chạy lại supabase_direct_setup.sql để tạo lại API gọi thẳng.
--    Loại giao dịch / trạng thái đã bỏ chỉ khớp khi đứng nguyên trong dấu nháy ('ORDER_PAY', 'WALLET'...), để
--    không xóa nhầm hàm đang dùng loại thông báo hợp lệ như 'ORDER_RECEIVED' / 'ORDER_COMPLETED'.
-- ---------------------------------------------------------------------------------
DO $$
DECLARE
    f         RECORD;
    v_dropped TEXT[] := '{}';
BEGIN
    FOR f IN
        SELECT p.oid::regprocedure AS signature
        FROM pg_proc p
        JOIN pg_namespace n ON n.oid = p.pronamespace
        WHERE n.nspname = 'public'
          AND p.prokind IN ('f', 'p')
          AND NOT EXISTS (SELECT 1 FROM pg_depend d WHERE d.objid = p.oid AND d.deptype = 'e')
          AND (pg_get_functiondef(p.oid) ~ '(wallet_withdrawal_requests|WITHDRAW|ESCROW)'
               OR pg_get_functiondef(p.oid)
                   ~ '''(WALLET|REFUNDED|FEE_REFUND|ORDER_LOCK|ORDER_UNLOCK|ORDER_PAY|ORDER_RECEIVE)''')
        ORDER BY 1
    LOOP
        EXECUTE format('DROP ROUTINE %s', f.signature);
        v_dropped := v_dropped || f.signature::text;
    END LOOP;
    IF cardinality(v_dropped) > 0 THEN
        RAISE NOTICE 'Migration v3: đã xóa % hàm cũ còn dùng thanh toán ví / rút tiền: %. Chạy lại supabase_direct_setup.sql để tạo lại API gọi thẳng.',
            cardinality(v_dropped), array_to_string(v_dropped, ', ');
    END IF;
END $$;

-- ---------------------------------------------------------------------------------
-- 2. Bỏ rút tiền về ngân hàng: xóa bảng lệnh rút. Chỉ mục (idx_withdrawals_user, idx_withdrawals_status,
--    uq_withdrawals_one_pending), ràng buộc, sequence id, quyền và RLS của bảng bị xóa theo bảng.
--    Không dùng CASCADE: nếu còn đối tượng khác phụ thuộc bảng này (vd. view tự tạo) thì cả file dừng, không đổi gì.
-- ---------------------------------------------------------------------------------
DROP TABLE IF EXISTS wallet_withdrawal_requests;
DROP SEQUENCE IF EXISTS wallet_withdrawal_requests_id_seq;

-- ---------------------------------------------------------------------------------
-- 3. Siết ràng buộc. Nội dung GIỐNG HỆT database_schema.sql để DB nâng cấp trùng khớp DB cài mới.
-- ---------------------------------------------------------------------------------
-- Đơn chỉ thanh toán trực tiếp giữa hai bên (tiền mặt / chuyển khoản)
ALTER TABLE order_requests DROP CONSTRAINT IF EXISTS chk_orders_payment_method;
ALTER TABLE order_requests ADD CONSTRAINT chk_orders_payment_method
    CHECK (payment_method = 'CASH');

-- Trạng thái tiền của đơn: PENDING (dữ liệu cũ) | PENDING_PAYMENT | FEE_HELD | COMPLETED | WAIVED
-- | FEE_RELEASED | CANCELLED (xem PaymentStatuses.java)
ALTER TABLE order_requests DROP CONSTRAINT IF EXISTS chk_orders_payment_status;
ALTER TABLE order_requests ADD CONSTRAINT chk_orders_payment_status CHECK (
    payment_status IS NULL OR payment_status IN (
        'PENDING', 'PENDING_PAYMENT', 'FEE_HELD', 'COMPLETED', 'WAIVED', 'FEE_RELEASED', 'CANCELLED'
    )
);

-- Sổ cái ví: tiền vào TOPUP / ADMIN_CREDIT, tiền ra PLATFORM_FEE / ADMIN_DEBIT, giữ / trả phí sàn FEE_HOLD / FEE_RELEASE
ALTER TABLE wallet_transactions DROP CONSTRAINT IF EXISTS chk_wallet_tx_type;
ALTER TABLE wallet_transactions ADD CONSTRAINT chk_wallet_tx_type CHECK (type IN (
    'TOPUP', 'FEE_HOLD', 'FEE_RELEASE', 'PLATFORM_FEE', 'ADMIN_CREDIT', 'ADMIN_DEBIT'
));

-- Ví doanh thu sàn chỉ thu phí sàn khi đơn hoàn tất (không còn hoàn phí FEE_REFUND)
ALTER TABLE platform_wallet_transactions DROP CONSTRAINT IF EXISTS chk_platform_tx_type;
ALTER TABLE platform_wallet_transactions ADD CONSTRAINT chk_platform_tx_type
    CHECK (type = 'FEE_INCOME');
ALTER TABLE platform_wallet_transactions DROP CONSTRAINT IF EXISTS chk_platform_tx_amount;
ALTER TABLE platform_wallet_transactions ADD CONSTRAINT chk_platform_tx_amount
    CHECK (amount > 0);

-- ---------------------------------------------------------------------------------
-- 4. Cấu hình đã bỏ (backend từ chối sửa 2 khóa này)
-- ---------------------------------------------------------------------------------
DELETE FROM platform_settings WHERE setting_key IN ('fee_payer', 'min_withdraw_amount');

DO $$
BEGIN
    RAISE NOTICE 'Migration v3 xong. Bước tiếp theo: chạy lại supabase_direct_setup.sql rồi triển khai backend mới.';
END $$;

COMMIT;
