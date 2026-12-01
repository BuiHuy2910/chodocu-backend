package com.chodocu.backend.service;

import com.chodocu.backend.dto.admin.FeeCalculationResponse;
import com.chodocu.backend.dto.order.OrderCreateRequest;
import com.chodocu.backend.dto.order.OrderResponse;
import com.chodocu.backend.entity.*;
import com.chodocu.backend.enums.MessageType;
import com.chodocu.backend.enums.OrderStatus;
import com.chodocu.backend.enums.PaymentMethod;
import com.chodocu.backend.enums.PaymentStatuses;
import com.chodocu.backend.enums.ProductStatus;
import com.chodocu.backend.enums.Role;
import com.chodocu.backend.exception.BadRequestException;
import com.chodocu.backend.exception.ResourceNotFoundException;
import com.chodocu.backend.repository.*;
import com.chodocu.backend.util.DisplayFormat;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Vòng đời đơn hàng: đặt mua -> người bán chấp nhận -> gặp mặt -> hoàn tất
 * (hoặc từ chối / hủy / tranh chấp).
 * Mỗi bước đều gửi thông báo và tin nhắn hệ thống vào khung chat của 2 bên.
 *
 * Tiền của đơn: sàn chỉ là trung gian thu phí, KHÔNG giữ tiền hộ giữa hai bên. Người mua thanh toán trực tiếp
 * cho người bán (tiền mặt / chuyển khoản), không cần ví và không trả gì cho sàn. Phí sàn (chốt lúc đặt đơn)
 * luôn do NGƯỜI BÁN chịu và đi qua ví người bán:
 * - người bán chấp nhận -> giữ TOÀN BỘ phí sàn (FEE_HOLD); số dư khả dụng không đủ thì báo nạp thêm (400);
 * - hoàn tất -> trừ hẳn phí đã giữ (PLATFORM_FEE) và cộng vào ví doanh thu sàn;
 * - hủy / từ chối sau khi đã chấp nhận (hai bên hoặc admin) -> trả lại phí đã giữ (FEE_RELEASE);
 * - đơn phí 0đ (hoặc admin miễn phí khi hoàn tất) -> không giữ / không thu gì, trạng thái thanh toán WAIVED.
 * Thanh toán qua ví (WALLET / Escrow) đã bỏ: app cũ gửi "WALLET" nhận lỗi 400 kèm hướng dẫn.
 *
 * Thao tác theo trạng thái: PENDING -> người mua hủy, người bán chấp nhận / từ chối;
 * ACCEPTED -> hai bên hoàn tất, hủy hoặc báo tranh chấp; DISPUTED và trạng thái kết thúc -> chỉ admin xử lý.
 *
 * Đồng thời: mọi thao tác đổi trạng thái đơn của 1 sản phẩm lấy khóa tư vấn theo sản phẩm TRƯỚC khi đọc đơn
 * (xem {@link DbLocks}), nên bấm đúp / 2 bên thao tác cùng lúc không thể thu phí hay trả phí 2 lần.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class OrderService {

    /** Lỗi trả cho app cũ còn gửi paymentMethod = "WALLET". */
    public static final String WALLET_PAYMENT_REMOVED_MESSAGE =
            "Sàn không còn hỗ trợ thanh toán qua ví. Bạn thanh toán trực tiếp cho người bán khi nhận hàng.";

    /** Lỗi khi paymentMethod không phải giá trị được hỗ trợ. */
    public static final String INVALID_PAYMENT_METHOD_MESSAGE =
            "Phương thức thanh toán không hợp lệ. Sàn chỉ hỗ trợ thanh toán trực tiếp giữa người mua và người bán "
                    + "(tiền mặt hoặc chuyển khoản).";

    /** Đơn ở các trạng thái này coi như "đang xử lý" -> không cho đặt trùng. */
    private static final Set<OrderStatus> ACTIVE_STATUSES =
            Set.of(OrderStatus.PENDING, OrderStatus.ACCEPTED, OrderStatus.DISPUTED);

    /** Đơn đã chốt giao dịch (đang giữ sản phẩm). */
    private static final Set<OrderStatus> DEAL_STATUSES = Set.of(OrderStatus.ACCEPTED, OrderStatus.DISPUTED);

    /** Chỉ chốt giao dịch khi tin đang mở bán (hoặc người bán đang tạm ẩn tin). */
    private static final Set<ProductStatus> SELLABLE_PRODUCT_STATUSES =
            Set.of(ProductStatus.APPROVED, ProductStatus.HIDDEN);

    /** Admin chỉ được chuyển đơn theo các bước hợp lệ (trạng thái kết thúc thì không đổi được nữa). */
    private static final Map<OrderStatus, Set<OrderStatus>> ADMIN_TRANSITIONS = Map.of(
            OrderStatus.PENDING, EnumSet.of(OrderStatus.ACCEPTED, OrderStatus.REJECTED, OrderStatus.CANCELLED),
            OrderStatus.ACCEPTED, EnumSet.of(OrderStatus.COMPLETED, OrderStatus.DISPUTED,
                    OrderStatus.CANCELLED, OrderStatus.REJECTED),
            OrderStatus.DISPUTED, EnumSet.of(OrderStatus.ACCEPTED, OrderStatus.COMPLETED,
                    OrderStatus.CANCELLED, OrderStatus.REJECTED)
    );

    /** Khớp độ dài cột ghi chú / lý do trong bảng order_requests. */
    private static final int MAX_NOTE_LENGTH = 500;

    private final OrderRequestRepository orderRepository;
    private final ProductRepository productRepository;
    private final UserRepository userRepository;
    private final TransactionRepository transactionRepository;
    private final DtoMapper dtoMapper;
    private final PlatformSettingService platformSettingService;
    private final NotificationService notificationService;
    private final ChatService chatService;
    private final AdminStatsCache adminStatsCache;
    private final WalletService walletService;
    private final DbLocks dbLocks;

    // ----------------------------------------------------------------
    // Người mua đặt mua
    // ----------------------------------------------------------------

    @Transactional
    public OrderResponse createOrderRequest(OrderCreateRequest request, String buyerEmail) {
        // Kiểm tra trước tiên: app cũ gửi "WALLET" luôn nhận đúng hướng dẫn, không lẫn với lỗi khác
        PaymentMethod paymentMethod = parsePaymentMethod(request.getPaymentMethod());
        User buyer = findUserByEmail(buyerEmail);
        dbLocks.lockProductOrders(request.getProductId());
        Product product = productRepository.findWithDetailsById(request.getProductId())
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sản phẩm"));

        validateCanOrder(product, buyer);
        // Điểm hẹn do người mua tự chọn trong danh sách của trường, giờ hẹn trong 30 ngày tới
        String meetupLocation = MeetupRules.requireSpot(product.getUniversity(), request.getMeetupLocation());
        String meetupTime = MeetupRules.requireTime(request.getMeetupTime());

        BigDecimal offeredPrice = request.getOfferedPrice() != null ? request.getOfferedPrice() : product.getPrice();

        // Chốt phí sàn NGAY khi tạo đơn để tránh admin đổi cấu hình giữa chừng. Phí luôn do người bán chịu:
        // người mua trả đúng giá, người bán thực nhận = giá - phí.
        FeeCalculationResponse fee = platformSettingService.calculate(offeredPrice);
        PlatformFeeTier tier = platformSettingService.resolveTier(offeredPrice);
        boolean hasFee = fee.getPlatformFeeAmount() != null && fee.getPlatformFeeAmount().signum() > 0;

        OrderRequest order = OrderRequest.builder()
                .product(product)
                .buyer(buyer)
                .seller(product.getSeller())
                .offeredPrice(offeredPrice)
                .meetupLocation(meetupLocation)
                .meetupTime(meetupTime)
                .buyerNote(cleanNote(request.getBuyerNote()))
                .status(OrderStatus.PENDING)
                .paymentMethod(paymentMethod)
                .paymentStatus(hasFee ? PaymentStatuses.PENDING_PAYMENT : PaymentStatuses.WAIVED)
                .platformFeeRate(fee.getFeeRate())
                .platformFeeAmount(fee.getPlatformFeeAmount())
                .finalSellerAmount(fee.getSellerReceiveAmount())
                .finalBuyerAmount(fee.getBuyerPayAmount())
                .feePayer(PlatformSettingService.FEE_PAYER_SELLER)
                .feeTierId(tier != null ? tier.getId() : null)
                .build();

        OrderRequest savedOrder = orderRepository.save(order);
        savedOrder.setOrderCode(String.format("PD%06d", savedOrder.getId()));

        sendMeetupMessage(savedOrder);
        notificationService.createNotification(
                product.getSeller(),
                "ORDER_RECEIVED",
                "Bạn có yêu cầu đặt mua mới! 🛒",
                buyer.getFullName() + " muốn mua \"" + product.getTitle() + "\" với giá "
                        + DisplayFormat.money(offeredPrice) + " (mã đơn " + savedOrder.getOrderCode() + ")",
                savedOrder.getId()
        );

        OrderRequest finalSaved = orderRepository.save(savedOrder);
        adminStatsCache.invalidate();
        return dtoMapper.toOrderResponse(finalSaved);
    }

    // ----------------------------------------------------------------
    // Người bán chấp nhận / hai bên hoàn tất
    // ----------------------------------------------------------------

    @Transactional
    public OrderResponse acceptOrder(Long orderId, String sellerEmail, String sellerNote) {
        OrderRequest order = lockAndLoadOrder(orderId);
        User seller = findUserByEmail(sellerEmail);

        if (!order.getSeller().getId().equals(seller.getId())) {
            throw new BadRequestException("Chỉ người bán mới có thể duyệt yêu cầu này");
        }
        if (order.getStatus() != OrderStatus.PENDING) {
            throw new BadRequestException("Chỉ có thể duyệt đơn đang ở trạng thái Chờ duyệt");
        }
        if (!SELLABLE_PRODUCT_STATUSES.contains(order.getProduct().getStatus())) {
            throw new BadRequestException("Tin đăng đang chờ duyệt hoặc đã kết thúc, chưa thể chốt giao dịch");
        }

        String note = cleanNote(sellerNote);
        if (note != null) {
            order.setSellerNote(note);
        }
        acceptInternal(order, seller);

        Product product = order.getProduct();
        chatService.sendSystemMessage(seller, order.getBuyer(), product,
                "Người bán đã chấp nhận yêu cầu mua. Hẹn gặp tại " + order.getMeetupLocation()
                        + " lúc " + DisplayFormat.meetupTime(order.getMeetupTime()) + "."
                        + noteSuffix("Ghi chú", order.getSellerNote()));
        notificationService.createNotification(
                order.getBuyer(),
                "ORDER_ACCEPTED",
                "Người bán đã chấp nhận yêu cầu! ✅",
                seller.getFullName() + " đã chấp nhận đơn mua \"" + product.getTitle() + "\". Hãy đến gặp để hoàn tất giao dịch!",
                order.getId()
        );

        OrderRequest saved = orderRepository.save(order);
        adminStatsCache.invalidate();
        return dtoMapper.toOrderResponse(saved);
    }

    /** Người mua hoặc người bán xác nhận đã giao nhận xong -> thu phí sàn của người bán, sản phẩm chuyển Đã bán. */
    @Transactional
    public OrderResponse completeOrder(Long orderId, String userEmail) {
        OrderRequest order = lockAndLoadOrder(orderId);
        User user = findUserByEmail(userEmail);

        if (!isParticipant(order, user)) {
            throw new BadRequestException("Bạn không có quyền cập nhật giao dịch này");
        }
        if (order.getStatus() != OrderStatus.ACCEPTED) {
            throw new BadRequestException("Chỉ có thể hoàn tất đơn đang ở trạng thái Đang giao dịch");
        }

        completeInternal(order, user, false);

        chatService.sendSystemMessage(user, otherParty(order, user), order.getProduct(),
                roleLabel(order, user) + " đã xác nhận giao dịch hoàn tất. Cảm ơn bạn đã mua bán trên Chợ Đồ Cũ!");
        notifyCompleted(order);

        OrderRequest saved = orderRepository.save(order);
        adminStatsCache.invalidate();
        return dtoMapper.toOrderResponse(saved);
    }

    // ----------------------------------------------------------------
    // Tranh chấp / từ chối / hủy
    // ----------------------------------------------------------------

    @Transactional
    public OrderResponse disputeOrder(Long orderId, String userEmail, String reason) {
        OrderRequest order = lockAndLoadOrder(orderId);
        User user = findUserByEmail(userEmail);

        if (!isParticipant(order, user)) {
            throw new BadRequestException("Bạn không có quyền báo tranh chấp đơn này");
        }
        // Đơn chờ duyệt thì chỉ cần hủy / từ chối; tranh chấp chỉ xảy ra khi đã chốt giao dịch
        if (order.getStatus() != OrderStatus.ACCEPTED) {
            throw new BadRequestException("Chỉ báo tranh chấp được với đơn đang giao dịch");
        }

        String cleanReason = cleanNote(reason);
        order.setStatus(OrderStatus.DISPUTED);
        order.setDisputeReason(cleanReason);
        order.setStatusUpdatedBy(user.getId());

        chatService.sendSystemMessage(user, otherParty(order, user), order.getProduct(),
                roleLabel(order, user) + " đã báo tranh chấp cho đơn " + order.getOrderCode()
                        + ". Quản trị viên sẽ xem xét và liên hệ hai bên." + noteSuffix("Lý do", cleanReason));
        String message = "Đơn " + order.getOrderCode() + " đã được đưa vào trạng thái tranh chấp và chờ admin xử lý.";
        notificationService.createNotification(order.getBuyer(), "ORDER_DISPUTED", "Đơn hàng đang tranh chấp", message, order.getId());
        notificationService.createNotification(order.getSeller(), "ORDER_DISPUTED", "Đơn hàng đang tranh chấp", message, order.getId());

        return dtoMapper.toOrderResponse(orderRepository.save(order));
    }

    /**
     * Người bán từ chối (REJECTED) hoặc người mua hủy (CANCELLED) một đơn đang chờ duyệt / đang giao dịch.
     * Đơn đã chấp nhận thì phí sàn đang giữ được trả lại ví người bán. Đơn đang tranh chấp: chỉ admin xử lý.
     */
    @Transactional
    public OrderResponse rejectOrCancelOrder(Long orderId, String userEmail, String reason) {
        OrderRequest order = lockAndLoadOrder(orderId);
        User user = findUserByEmail(userEmail);

        if (order.getStatus().isFinal()) {
            throw new BadRequestException("Đơn đã kết thúc, không thể hủy");
        }
        if (!isParticipant(order, user)) {
            throw new BadRequestException("Bạn không có quyền thao tác trên đơn này");
        }
        if (order.getStatus() == OrderStatus.DISPUTED) {
            throw new BadRequestException("Đơn đang tranh chấp, chỉ quản trị viên mới có thể hủy hoặc hoàn tất đơn này");
        }
        boolean isSeller = order.getSeller().getId().equals(user.getId());

        String cleanReason = cleanNote(reason);
        cancelInternal(order, isSeller ? OrderStatus.REJECTED : OrderStatus.CANCELLED, cleanReason, user);

        String action = isSeller ? "Người bán đã từ chối yêu cầu mua." : "Người mua đã hủy yêu cầu mua.";
        User recipient = otherParty(order, user);
        chatService.sendSystemMessage(user, recipient, order.getProduct(),
                action + noteSuffix("Lý do", cleanReason));

        OrderRequest saved = orderRepository.save(order);
        notificationService.createNotification(
                recipient,
                isSeller ? "ORDER_REJECTED" : "ORDER_CANCELLED",
                isSeller ? "Yêu cầu mua đã bị từ chối" : "Người mua đã hủy đơn hàng",
                (isSeller ? user.getFullName() + " đã từ chối đơn " : user.getFullName() + " đã hủy đơn ")
                        + saved.getOrderCode() + " cho \"" + saved.getProduct().getTitle() + "\""
                        + noteSuffix("Lý do", cleanReason)
                        + feeReleaseNote(saved),
                saved.getId()
        );
        adminStatsCache.invalidate();
        return dtoMapper.toOrderResponse(saved);
    }

    // ----------------------------------------------------------------
    // Xem đơn
    // ----------------------------------------------------------------

    public OrderResponse getOrderById(Long orderId, String userEmail) {
        OrderRequest order = findOrder(orderId);
        User user = findUserByEmail(userEmail);
        if (!isParticipant(order, user) && user.getRole() == Role.STUDENT) {
            throw new BadRequestException("Bạn không có quyền xem đơn này");
        }
        return dtoMapper.toOrderResponse(order);
    }

    public List<OrderResponse> getMyPurchases(String buyerEmail) {
        User buyer = findUserByEmail(buyerEmail);
        return orderRepository.findByBuyerIdOrderByCreatedAtDesc(buyer.getId()).stream()
                .map(dtoMapper::toOrderResponse)
                .toList();
    }

    public List<OrderResponse> getMySales(String sellerEmail) {
        User seller = findUserByEmail(sellerEmail);
        return orderRepository.findBySellerIdOrderByCreatedAtDesc(seller.getId()).stream()
                .map(dtoMapper::toOrderResponse)
                .toList();
    }

    // ----------------------------------------------------------------
    // Admin can thiệp
    // ----------------------------------------------------------------

    /**
     * Admin chuyển trạng thái đơn theo đúng luồng (xem {@link #ADMIN_TRANSITIONS}) và cùng quy tắc phí sàn như người dùng:
     * chấp nhận thay -> giữ phí sàn của người bán; hoàn tất -> thu phí; hủy / từ chối -> trả lại phí đã giữ.
     * waiveFee: chỉ dùng khi hoàn tất, miễn phí sàn cho đơn (ví dụ xử lý tranh chấp).
     */
    @Transactional
    public OrderResponse adminUpdateStatus(Long orderId, OrderStatus target, String note, boolean waiveFee,
                                           String adminEmail) {
        if (target == null) {
            throw new BadRequestException("Trạng thái đơn không hợp lệ");
        }
        OrderRequest order = lockAndLoadOrder(orderId);
        User admin = findUserByEmail(adminEmail);
        OrderStatus current = order.getStatus();

        if (current == target) {
            throw new BadRequestException("Đơn đã ở trạng thái " + dtoMapper.getOrderStatusLabel(target));
        }
        if (!ADMIN_TRANSITIONS.getOrDefault(current, Set.of()).contains(target)) {
            throw new BadRequestException("Không thể chuyển đơn từ \"" + dtoMapper.getOrderStatusLabel(current)
                    + "\" sang \"" + dtoMapper.getOrderStatusLabel(target) + "\"");
        }

        String adminNote = cleanNote(note);
        switch (target) {
            case ACCEPTED -> {
                if (current == OrderStatus.PENDING) {
                    if (!SELLABLE_PRODUCT_STATUSES.contains(order.getProduct().getStatus())) {
                        throw new BadRequestException("Tin đăng không ở trạng thái mở bán, không thể chốt giao dịch");
                    }
                    acceptInternal(order, admin);
                } else {
                    // DISPUTED -> ACCEPTED: đóng tranh chấp, hai bên tiếp tục giao dịch (phí sàn vẫn đang giữ)
                    order.setStatus(OrderStatus.ACCEPTED);
                }
            }
            case COMPLETED -> completeInternal(order, admin, waiveFee);
            case DISPUTED -> {
                order.setStatus(OrderStatus.DISPUTED);
                order.setDisputeReason(adminNote != null ? adminNote : "Admin đánh dấu tranh chấp");
            }
            case CANCELLED, REJECTED -> cancelInternal(order, target,
                    adminNote != null ? adminNote : "Admin hủy đơn", admin);
            case PENDING -> throw new BadRequestException("Không thể đưa đơn về trạng thái Chờ duyệt");
        }
        order.setAdminNote(adminNote);
        order.setStatusUpdatedBy(admin.getId());

        OrderRequest saved = orderRepository.save(order);
        String message = "Đơn " + saved.getOrderCode() + " chuyển sang: " + dtoMapper.getOrderStatusLabel(saved.getStatus())
                + (target == OrderStatus.COMPLETED && waiveFee ? " (được miễn phí sàn)" : "")
                + noteSuffix("Ghi chú", adminNote)
                + feeReleaseNote(saved);
        notificationService.createNotification(saved.getBuyer(), "ORDER_ADMIN_UPDATED",
                "Đơn hàng được cập nhật bởi admin", message, saved.getId());
        notificationService.createNotification(saved.getSeller(), "ORDER_ADMIN_UPDATED",
                "Đơn hàng được cập nhật bởi admin", message, saved.getId());
        adminStatsCache.invalidate();

        return dtoMapper.toAdminOrderResponse(saved);
    }

    // ----------------------------------------------------------------
    // Hỗ trợ cho các luồng khác (tin đăng, job định kỳ)
    // ----------------------------------------------------------------

    /** Khóa sản phẩm trước khi đổi trạng thái tin từ luồng ngoài đơn hàng (phải gọi TRƯỚC khi đọc tin). */
    public void lockProduct(Long productId) {
        dbLocks.lockProductOrders(productId);
    }

    /** Tin đang có đơn đã chốt / đang tranh chấp (đang giữ sản phẩm và phí sàn của người bán). */
    public boolean hasActiveDeal(Long productId) {
        return !orderRepository.findByProductIdAndStatusInOrderByIdAsc(productId, DEAL_STATUSES).isEmpty();
    }

    /** Không cho đổi trạng thái tin khi tin đang có đơn đã chốt / đang tranh chấp. */
    public void assertNoActiveDeal(Long productId) {
        List<OrderRequest> deals = orderRepository.findByProductIdAndStatusInOrderByIdAsc(productId, DEAL_STATUSES);
        if (!deals.isEmpty()) {
            OrderRequest deal = deals.get(0);
            throw new BadRequestException("Tin đang có đơn " + deal.getOrderCode() + " ("
                    + dtoMapper.getOrderStatusLabel(deal.getStatus()).toLowerCase()
                    + "). Hãy hoàn tất hoặc hủy đơn này trước khi đổi trạng thái tin.");
        }
    }

    /**
     * Tin không còn bán được (đã bán / bị gỡ): tự từ chối các đơn đang chờ duyệt (chưa giữ phí nên không có tiền
     * nào phải trả lại). Phải gọi sau {@link #lockProduct(Long)} trong cùng transaction.
     */
    @Transactional
    public int closePendingOrders(Long productId, String reason, User actor) {
        List<OrderRequest> pending = orderRepository.findByProductIdAndStatusInOrderByIdAsc(
                productId, Set.of(OrderStatus.PENDING));
        for (OrderRequest other : pending) {
            cancelInternal(other, OrderStatus.REJECTED, reason, actor);
            orderRepository.save(other);
            chatService.sendSystemMessage(other.getSeller(), other.getBuyer(), other.getProduct(),
                    reason + ". Yêu cầu mua của bạn đã tự động bị từ chối.");
            notificationService.createNotification(other.getBuyer(), "ORDER_REJECTED", "Yêu cầu mua đã bị từ chối",
                    "\"" + other.getProduct().getTitle() + "\": " + reason + ".", other.getId());
        }
        if (!pending.isEmpty()) {
            adminStatsCache.invalidate();
        }
        return pending.size();
    }

    /** Job định kỳ: hủy đơn PENDING mà người bán không phản hồi sau N giờ (đơn chờ duyệt chưa giữ phí sàn). */
    @Transactional
    public boolean autoCancelStalePending(Long orderId, int hours) {
        OrderRequest order = lockAndLoadOrder(orderId);
        LocalDateTime deadline = DisplayFormat.nowUtc().minusHours(hours);
        if (order.getStatus() != OrderStatus.PENDING || order.getCreatedAt() == null
                || order.getCreatedAt().isAfter(deadline)) {
            return false;
        }
        String reason = "Tự động hủy do người bán không phản hồi sau " + hours + " giờ";
        cancelInternal(order, OrderStatus.CANCELLED, reason, null);
        OrderRequest saved = orderRepository.save(order);

        chatService.sendSystemMessage(saved.getSeller(), saved.getBuyer(), saved.getProduct(), reason + ".");
        String message = "Đơn " + saved.getOrderCode() + " cho \"" + saved.getProduct().getTitle() + "\": " + reason + ".";
        notificationService.createNotification(saved.getBuyer(), "ORDER_CANCELLED", "Đơn hàng đã tự động hủy",
                message, saved.getId());
        notificationService.createNotification(saved.getSeller(), "ORDER_CANCELLED", "Đơn hàng đã tự động hủy",
                message, saved.getId());
        adminStatsCache.invalidate();
        return true;
    }

    // ----------------------------------------------------------------
    // Các bước chuyển trạng thái dùng chung (người dùng + admin + job)
    // ----------------------------------------------------------------

    /** PENDING -> ACCEPTED: giữ phí sàn của người bán (phí 0đ -> WAIVED), giữ sản phẩm, tự từ chối các đơn chờ khác. */
    private void acceptInternal(OrderRequest order, User actor) {
        boolean held = walletService.holdCashFee(order, isStaff(actor) ? actor : null);
        order.setPaymentStatus(held ? PaymentStatuses.FEE_HELD : PaymentStatuses.WAIVED);
        order.setStatus(OrderStatus.ACCEPTED);
        order.setConfirmedAt(DisplayFormat.nowUtc());
        order.setStatusUpdatedBy(actor.getId());

        // Sản phẩm chuyển sang Đang giao dịch -> ẩn khỏi feed, các yêu cầu khác tự bị từ chối
        Product product = order.getProduct();
        product.setStatus(ProductStatus.IN_TRANSACTION);
        productRepository.save(product);
        rejectOtherPendingOrders(order, actor);
    }

    /**
     * ACCEPTED / DISPUTED -> COMPLETED: thu phí sàn của người bán (từ khoản đã giữ; đơn cũ chưa giữ phí thì trừ
     * thẳng số dư), đánh dấu đã bán, ghi doanh thu. Phí 0đ hoặc admin miễn phí -> WAIVED (trả lại phí đã giữ nếu có).
     */
    private void completeInternal(OrderRequest order, User actor, boolean waiveFee) {
        User moneyActor = isStaff(actor) ? actor : null;
        boolean held = PaymentStatuses.FEE_HELD.equals(order.getPaymentStatus());
        BigDecimal fee = feeOf(order);
        BigDecimal feeCollected;
        if (waiveFee || fee.signum() == 0) {
            if (held) {
                walletService.releaseCashFee(order, "Admin miễn phí sàn", moneyActor);
            }
            feeCollected = BigDecimal.ZERO;
        } else {
            walletService.chargeCashFee(order, held, moneyActor);
            feeCollected = fee;
        }
        order.setPaymentStatus(feeCollected.signum() > 0 ? PaymentStatuses.COMPLETED : PaymentStatuses.WAIVED);
        order.setStatus(OrderStatus.COMPLETED);
        order.setCompletedAt(DisplayFormat.nowUtc());
        order.setStatusUpdatedBy(actor.getId());

        markProductSold(order);
        saveTransactionRecord(order, feeCollected, waiveFee);
    }

    /** -> REJECTED / CANCELLED: trả lại phí sàn đã giữ (nếu có), mở bán lại sản phẩm nếu đơn đang giữ nó. */
    private void cancelInternal(OrderRequest order, OrderStatus target, String reason, User actor) {
        OrderStatus previousStatus = order.getStatus();
        order.setStatus(target);
        order.setCancelReason(reason);
        order.setStatusUpdatedBy(actor != null ? actor.getId() : null);
        releaseHolds(order, reason, actor);
        reopenProductIfReserved(order, previousStatus);
    }

    /** Phí đang giữ -> trả lại đúng 1 lần (FEE_RELEASED); chưa giữ gì -> CANCELLED. */
    private void releaseHolds(OrderRequest order, String reason, User actor) {
        if (PaymentStatuses.FEE_HELD.equals(order.getPaymentStatus())) {
            walletService.releaseCashFee(order, reason, isStaff(actor) ? actor : null);
            order.setPaymentStatus(PaymentStatuses.FEE_RELEASED);
        } else {
            order.setPaymentStatus(PaymentStatuses.CANCELLED);
        }
    }

    // ----------------------------------------------------------------
    // Hàm hỗ trợ
    // ----------------------------------------------------------------

    private void validateCanOrder(Product product, User buyer) {
        if (product.getSeller().getId().equals(buyer.getId())) {
            throw new BadRequestException("Bạn không thể tự đặt mua sản phẩm của chính mình!");
        }
        if (product.getStatus() == ProductStatus.SOLD) {
            throw new BadRequestException("Sản phẩm này đã được bán!");
        }
        if (product.getStatus() != ProductStatus.APPROVED) {
            throw new BadRequestException("Sản phẩm chưa được duyệt hoặc đang giao dịch, không thể đặt mua.");
        }
        if (orderRepository.existsByBuyerIdAndProductIdAndStatusIn(buyer.getId(), product.getId(), ACTIVE_STATUSES)) {
            throw new BadRequestException("Bạn đã gửi yêu cầu mua sản phẩm này rồi");
        }
    }

    /**
     * Tin "đề xuất hẹn gặp" tự động gửi vào chat khi người mua đặt mua.
     * Thẻ hẹn gặp trong app đã hiện điểm hẹn, giờ hẹn, giá nên nội dung chỉ là lời nhắn của người mua.
     */
    private void sendMeetupMessage(OrderRequest order) {
        String content = StringUtils.hasText(order.getBuyerNote())
                ? order.getBuyerNote()
                : "Mình muốn mua món này. Hẹn gặp bạn theo lịch bên dưới nhé.";

        chatService.sendAutomaticMessage(ChatMessage.builder()
                .sender(order.getBuyer())
                .receiver(order.getSeller())
                .product(order.getProduct())
                .messageType(MessageType.MEETUP.name())
                .offeredPrice(order.getOfferedPrice())
                .meetupLocation(order.getMeetupLocation())
                .meetupTime(order.getMeetupTime())
                .content(content)
                .isRead(false)
                .build());
    }

    /** Đã chốt với 1 người mua -> tự từ chối các yêu cầu đang chờ khác của cùng sản phẩm. */
    private void rejectOtherPendingOrders(OrderRequest acceptedOrder, User actor) {
        String reason = "Người bán đã chốt giao dịch với người mua khác";
        List<OrderRequest> others = orderRepository.findByProductIdAndStatusAndIdNot(
                acceptedOrder.getProduct().getId(), OrderStatus.PENDING, acceptedOrder.getId());

        for (OrderRequest other : others) {
            cancelInternal(other, OrderStatus.REJECTED, reason, actor);
            orderRepository.save(other);

            chatService.sendSystemMessage(other.getSeller(), other.getBuyer(), other.getProduct(),
                    reason + ". Yêu cầu của bạn đã tự động bị từ chối.");
            notificationService.createNotification(
                    other.getBuyer(),
                    "ORDER_REJECTED",
                    "Yêu cầu mua đã bị từ chối",
                    "\"" + other.getProduct().getTitle() + "\": " + reason + ".",
                    other.getId()
            );
        }
    }

    /** Chỉ mở bán lại sản phẩm khi chính đơn này đang giữ sản phẩm (đã chấp nhận / đang tranh chấp). */
    private void reopenProductIfReserved(OrderRequest order, OrderStatus previousStatus) {
        boolean wasHoldingProduct = DEAL_STATUSES.contains(previousStatus);
        Product product = order.getProduct();
        if (wasHoldingProduct && product.getStatus() == ProductStatus.IN_TRANSACTION) {
            product.setStatus(ProductStatus.APPROVED);
            productRepository.save(product);
        }
    }

    private void markProductSold(OrderRequest order) {
        Product product = order.getProduct();
        product.setStatus(ProductStatus.SOLD);
        productRepository.save(product);
        userRepository.incrementCompletedDeals(order.getSeller().getId());
    }

    /** Lưu bản ghi doanh thu phí sàn (mỗi đơn chỉ 1 bản ghi) theo số tiền thực thu. */
    private void saveTransactionRecord(OrderRequest order, BigDecimal feeCollected, boolean waived) {
        if (transactionRepository.existsByOrderId(order.getId())) {
            return;
        }
        transactionRepository.save(Transaction.builder()
                .order(order)
                .buyer(order.getBuyer())
                .seller(order.getSeller())
                .product(order.getProduct())
                .transactionAmount(order.getOfferedPrice())
                .platformFeeRate(waived || order.getPlatformFeeRate() == null ? BigDecimal.ZERO : order.getPlatformFeeRate())
                .platformFeeAmount(feeCollected)
                // Người mua trả đúng giá trực tiếp cho người bán; người bán thực nhận = giá - phí đã thu
                .sellerReceiveAmount(order.getOfferedPrice().subtract(feeCollected))
                .refunded(false)
                .build());
    }

    private void notifyCompleted(OrderRequest order) {
        BigDecimal price = order.getOfferedPrice();
        BigDecimal feeCollected = PaymentStatuses.COMPLETED.equals(order.getPaymentStatus()) ? feeOf(order) : BigDecimal.ZERO;
        notificationService.createNotification(
                order.getSeller(),
                "ORDER_COMPLETED",
                "Giao dịch hoàn thành! 💰",
                "Đơn " + order.getOrderCode() + " cho \"" + order.getProduct().getTitle()
                        + "\" đã hoàn thành. Người mua thanh toán trực tiếp cho bạn " + DisplayFormat.money(price)
                        + (feeCollected.signum() > 0
                        ? "; phí sàn " + DisplayFormat.money(feeCollected) + " đã trừ từ ví của bạn (thực nhận "
                        + DisplayFormat.money(price.subtract(feeCollected)) + ")."
                        : "; đơn này không mất phí sàn."),
                order.getId()
        );
        notificationService.createNotification(
                order.getBuyer(),
                "ORDER_COMPLETED",
                "Giao dịch hoàn thành! ✅",
                "Bạn đã mua thành công \"" + order.getProduct().getTitle() + "\" với giá "
                        + DisplayFormat.money(price) + " (thanh toán trực tiếp cho người bán).",
                order.getId()
        );
    }

    /** Câu bổ sung cho thông báo khi phí sàn đang giữ của người bán vừa được trả lại. */
    private String feeReleaseNote(OrderRequest order) {
        if (PaymentStatuses.FEE_RELEASED.equals(order.getPaymentStatus())) {
            return " Phí sàn đã giữ " + DisplayFormat.money(feeOf(order)) + " đã được trả lại vào ví người bán.";
        }
        return "";
    }

    /**
     * Khóa sản phẩm của đơn rồi mới đọc đơn: request song song trên cùng sản phẩm phải chờ nhau
     * và luôn thấy trạng thái mới nhất.
     */
    private OrderRequest lockAndLoadOrder(Long orderId) {
        Long productId = orderRepository.findProductIdById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy đơn hàng"));
        dbLocks.lockProductOrders(productId);
        return findOrder(orderId);
    }

    private static BigDecimal feeOf(OrderRequest order) {
        BigDecimal fee = order.getPlatformFeeAmount();
        return fee != null && fee.signum() > 0 ? fee : BigDecimal.ZERO;
    }

    private static boolean isStaff(User user) {
        return user != null && (user.getRole() == Role.ADMIN || user.getRole() == Role.MODERATOR);
    }

    private boolean isParticipant(OrderRequest order, User user) {
        return order.getSeller().getId().equals(user.getId()) || order.getBuyer().getId().equals(user.getId());
    }

    private User otherParty(OrderRequest order, User user) {
        return order.getSeller().getId().equals(user.getId()) ? order.getBuyer() : order.getSeller();
    }

    private String roleLabel(OrderRequest order, User user) {
        return order.getSeller().getId().equals(user.getId()) ? "Người bán" : "Người mua";
    }

    /** " Lý do: ..." nếu có nội dung, ngược lại chuỗi rỗng. */
    private String noteSuffix(String label, String note) {
        return StringUtils.hasText(note) ? " " + label + ": " + note.trim() : "";
    }

    /** Ghi chú / lý do: bỏ khoảng trắng thừa, rỗng thì null, quá dài thì báo lỗi rõ ràng. */
    private String cleanNote(String note) {
        if (!StringUtils.hasText(note)) {
            return null;
        }
        String trimmed = note.trim();
        if (trimmed.length() > MAX_NOTE_LENGTH) {
            throw new BadRequestException("Ghi chú / lý do tối đa " + MAX_NOTE_LENGTH + " ký tự");
        }
        return trimmed;
    }

    private OrderRequest findOrder(Long orderId) {
        return orderRepository.findWithDetailsById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy đơn hàng"));
    }

    private User findUserByEmail(String email) {
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy người dùng"));
    }

    /**
     * paymentMethod trong yêu cầu đặt mua: bỏ trống / "CASH" = thanh toán trực tiếp.
     * "WALLET" (app cũ, mọi kiểu chữ) và giá trị khác bị từ chối 400 với hướng dẫn tiếng Việt.
     */
    static PaymentMethod parsePaymentMethod(String raw) {
        if (!StringUtils.hasText(raw)) {
            return PaymentMethod.CASH;
        }
        String value = raw.trim().toUpperCase(Locale.ROOT);
        if (PaymentMethod.CASH.name().equals(value)) {
            return PaymentMethod.CASH;
        }
        if ("WALLET".equals(value)) {
            throw new BadRequestException(WALLET_PAYMENT_REMOVED_MESSAGE);
        }
        throw new BadRequestException(INVALID_PAYMENT_METHOD_MESSAGE);
    }
}
