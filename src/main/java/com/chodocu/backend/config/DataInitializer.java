package com.chodocu.backend.config;

import com.chodocu.backend.entity.*;
import com.chodocu.backend.enums.OrderStatus;
import com.chodocu.backend.enums.ProductCondition;
import com.chodocu.backend.enums.ProductStatus;
import com.chodocu.backend.enums.Role;
import com.chodocu.backend.repository.*;
import com.chodocu.backend.service.PlatformSettingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

@Component
@RequiredArgsConstructor
@Slf4j
public class DataInitializer implements CommandLineRunner {

    private final ProvinceRepository provinceRepository;
    private final WardRepository wardRepository;
    private final CategoryRepository categoryRepository;
    private final UserRepository userRepository;
    private final ProductRepository productRepository;
    private final OrderRequestRepository orderRepository;
    private final ChatMessageRepository chatMessageRepository;
    private final WishlistRepository wishlistRepository;
    private final PlatformSettingRepository platformSettingRepository;
    private final PlatformFeeTierRepository platformFeeTierRepository;
    private final TransactionRepository transactionRepository;
    private final PlatformSettingService platformSettingService;
    private final PasswordEncoder passwordEncoder;
    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(String... args) {
        ensureDeviceTokensTable();
        seedPlatformConfig();
        clearGeneratedAvatars();

        if (categoryRepository.count() > 0) {
            log.info("Database đã có dữ liệu mẫu. Bỏ qua bước khởi tạo.");
            return;
        }

        log.info("Đang khởi tạo dữ liệu mẫu Chợ Đồ Cũ...");

        // 1. Khu vực mẫu: lấy từ bảng tỉnh / phường xã đã nạp sẵn (location_migration.sql).
        // Bảng còn trống thì người dùng / tin đăng mẫu để trống khu vực (không tạo dữ liệu hành chính ở đây).
        SampleLocation locA = sampleLocation("TP. Hồ Chí Minh", 0);
        SampleLocation locB = sampleLocation("TP. Hồ Chí Minh", 1);
        SampleLocation locC = sampleLocation("Hà Nội", 0);

        // 2. Tạo Danh mục sản phẩm
        Category catBooks = categoryRepository.save(Category.builder()
                .name("Giáo trình & Sách")
                .slug("giao-trinh-sach")
                .icon("menu_book")
                .description("Giáo trình đại cương, sách chuyên ngành, tài liệu ôn thi")
                .build());

        Category catElectronics = categoryRepository.save(Category.builder()
                .name("Đồ điện & Quạt")
                .slug("do-dien-quat")
                .icon("mode_fan")
                .description("Quạt đứng, nồi lẩu mini, ấm siêu tốc, đèn bàn học")
                .build());

        Category catFurniture = categoryRepository.save(Category.builder()
                .name("Đồ dùng & Bàn")
                .slug("do-dung-ban")
                .icon("desk")
                .description("Bàn học gấp gọn, ghế xoay, kệ sách, tủ nhựa")
                .build());

        Category catFashion = categoryRepository.save(Category.builder()
                .name("Quần áo & Giày")
                .slug("quan-ao-giay")
                .icon("checkroom")
                .description("Đồng phục thể dục, áo khoác, giày thể thao, balo laptop")
                .build());

        Category catVehicle = categoryRepository.save(Category.builder()
                .name("Xe đạp & Xe máy")
                .slug("xe-dap-xe-may")
                .icon("pedal_bike")
                .description("Xe đạp, xe máy, mũ bảo hiểm, phụ kiện")
                .build());

        Category catDecor = categoryRepository.save(Category.builder()
                .name("Decor phòng trọ")
                .slug("decor-phong-tro")
                .icon("potted_plant")
                .description("Cây để bàn, thảm trải sàn, gương soi, giá đỡ sách")
                .build());

        // 3. Tạo Tài khoản người dùng & Admin
        User admin = userRepository.save(User.builder()
                .email("admin@chodocu.edu.vn")
                .password(passwordEncoder.encode("admin123"))
                .fullName("Ban Quản Trị Chợ Đồ Cũ")
                .phone("0901234567")
                .province(locA.province())
                .ward(locA.ward())
                .avatarUrl("https://images.unsplash.com/photo-1534528741775-53994a69daeb?w=200&auto=format&fit=crop&q=80")
                .role(Role.ADMIN)
                .active(true)
                .rating(5.0)
                .completedDeals(99)
                .build());

        User minhThu = userRepository.save(User.builder()
                .email("minhthu@student.vnuhcm.edu.vn")
                .password(passwordEncoder.encode("123456"))
                .fullName("Nguyễn Minh Thư")
                .phone("0912345678")
                .province(locA.province())
                .ward(locA.ward())
                .avatarUrl("https://images.unsplash.com/photo-1517841905240-472988babdf9?w=200&auto=format&fit=crop&q=80")
                .role(Role.STUDENT)
                .active(true)
                .rating(4.9)
                .completedDeals(12)
                .build());

        User hoangYen = userRepository.save(User.builder()
                .email("hoangyen@hcmut.edu.vn")
                .password(passwordEncoder.encode("123456"))
                .fullName("Lê Hoàng Yến")
                .phone("0987654321")
                .province(locB.province())
                .ward(locB.ward())
                .avatarUrl("https://images.unsplash.com/photo-1544005313-94ddf0286df2?w=200&auto=format&fit=crop&q=80")
                .role(Role.STUDENT)
                .active(true)
                .rating(4.9)
                .completedDeals(24)
                .build());

        User hoangPhuc = userRepository.save(User.builder()
                .email("hoangphuc@uit.edu.vn")
                .password(passwordEncoder.encode("123456"))
                .fullName("Trần Hoàng Phúc")
                .phone("0938112233")
                .province(locA.province())
                .ward(locA.ward())
                .avatarUrl("https://images.unsplash.com/photo-1539571696357-5a69c17a67c6?w=200&auto=format&fit=crop&q=80")
                .role(Role.STUDENT)
                .active(true)
                .rating(4.8)
                .completedDeals(9)
                .build());

        User ngocAnh = userRepository.save(User.builder()
                .email("ngocanh@hcmus.edu.vn")
                .password(passwordEncoder.encode("123456"))
                .fullName("Phạm Ngọc Ánh")
                .phone("0977889900")
                .province(locC.province())
                .ward(locC.ward())
                .avatarUrl("https://images.unsplash.com/photo-1524504388940-b1c1722653e1?w=200&auto=format&fit=crop&q=80")
                .role(Role.STUDENT)
                .active(true)
                .rating(5.0)
                .completedDeals(15)
                .build());

        // 4. Tạo Sản phẩm mẫu (khu vực của tin = khu vực của người bán)
        Product p1 = productRepository.save(Product.builder()
                .title("Bộ Bàn Ghế Học Gấp Gọn Kèm Giá Đỡ Sách Thông Minh")
                .description("Dùng được đúng 1 học kỳ, giữ rất kỹ nên hầu như không trầy xước. Khung chân kim loại sơn tĩnh điện chịu lực tốt không rung lắc. Giá đỡ sách tích hợp đọc sách dày cộp vẫn vô tư. Gấp gọn siêu nhanh chỉ 5cm nhét gầm giường.")
                .price(new BigDecimal("110000"))
                .originalPrice(new BigDecimal("280000"))
                .isFree(false)
                .isUrgent(true)
                .itemCondition(ProductCondition.LIKE_NEW_95)
                .conditionNote("Mới 95% • Dọn phòng về quê")
                .passReason("Dọn phòng / Chuyển trọ")
                .pickupSpot("Quán cà phê đầu ngõ hoặc sảnh tòa nhà")
                .status(ProductStatus.APPROVED)
                .viewCount(142)
                .favoriteCount(19)
                .category(catFurniture)
                .province(locB.province())
                .ward(locB.ward())
                .seller(hoangYen)
                .imageUrls(List.of(
                        "https://images.unsplash.com/photo-1518455027359-f3f8164ba6bd?w=800&auto=format&fit=crop&q=80",
                        "https://images.unsplash.com/photo-1524758631624-e2822e304c36?w=800&auto=format&fit=crop&q=80"
                ))
                .build());

        Product p2 = productRepository.save(Product.builder()
                .title("Quạt đứng Senko lồng sắt 3 tốc độ chạy êm")
                .description("Quạt Senko chính hãng mua đầu năm tại Điện Máy Xanh, lồng sắt chắc chắn, motor đồng chạy cực êm không kêu rè rè khi ngủ trưa. Mình chuyển nhà nên pass nhanh trong chiều nay.")
                .price(new BigDecimal("120000"))
                .originalPrice(new BigDecimal("290000"))
                .isFree(false)
                .isUrgent(true)
                .itemCondition(ProductCondition.GOOD_85)
                .conditionNote("Mới 90% • Pass gấp trong chiều")
                .passReason("Chuyển nhà / Đổi chỗ ở")
                .pickupSpot("Cổng khu dân cư")
                .status(ProductStatus.APPROVED)
                .viewCount(98)
                .favoriteCount(14)
                .category(catElectronics)
                .province(locB.province())
                .ward(locB.ward())
                .seller(hoangYen)
                .imageUrls(List.of(
                        "https://images.unsplash.com/photo-1618941716939-553df3c6c278?w=800&auto=format&fit=crop&q=80"
                ))
                .build());

        Product p3 = productRepository.save(Product.builder()
                .title("Combo Giáo trình Giải tích 1 & 2 + Đại số Tuyến tính (Tặng đề thi)")
                .description("Trọn bộ giáo trình Giải tích 1, Giải tích 2 và Bài tập Đại số tuyến tính bản mới. Sách bọc bìa kỹ, có highlight nhẹ các công thức trọng tâm hay ra thi giữa kỳ & cuối kỳ. Tặng kèm tập đề thi mẫu 3 năm gần nhất!")
                .price(new BigDecimal("35000"))
                .originalPrice(new BigDecimal("95000"))
                .isFree(false)
                .isUrgent(true)
                .itemCondition(ProductCondition.LIKE_NEW_95)
                .conditionNote("Sách đẹp • Tặng kèm đề thi")
                .passReason("Học xong môn / Qua môn")
                .pickupSpot("Nhà sách đầu đường")
                .status(ProductStatus.APPROVED)
                .viewCount(215)
                .favoriteCount(32)
                .category(catBooks)
                .province(locC.province())
                .ward(locC.ward())
                .seller(ngocAnh)
                .imageUrls(List.of(
                        "https://images.unsplash.com/photo-1544716278-ca5e3f4abd8c?w=800&auto=format&fit=crop&q=80",
                        "https://images.unsplash.com/photo-1497633762265-9d179a990aa6?w=800&auto=format&fit=crop&q=80"
                ))
                .build());

        Product p4 = productRepository.save(Product.builder()
                .title("Nồi lẩu mini Bear 1.2L đa năng kèm xửng hấp inox")
                .description("Nồi lẩu điện mini Bear màu xanh mint siêu xinh, dung tích 1.2L vừa vặn nấu mì, luộc trứng, hấp bánh bao ăn đêm ôn thi. Lòng nồi chống dính vân đá chưa một vết xước.")
                .price(new BigDecimal("110000"))
                .originalPrice(new BigDecimal("250000"))
                .isFree(false)
                .isUrgent(false)
                .itemCondition(ProductCondition.LIKE_NEW_95)
                .conditionNote("Mới 98% • Đủ hộp & dây nguồn")
                .passReason("Lên đời đồ mới")
                .pickupSpot("Sảnh tòa nhà C")
                .status(ProductStatus.APPROVED)
                .viewCount(87)
                .favoriteCount(11)
                .category(catElectronics)
                .province(locA.province())
                .ward(locA.ward())
                .seller(hoangPhuc)
                .imageUrls(List.of(
                        "https://images.unsplash.com/photo-1584269600464-37b1b58a9fe7?w=800&auto=format&fit=crop&q=80"
                ))
                .build());

        Product p5 = productRepository.save(Product.builder()
                .title("Đèn học chống cận Điện Quang LED 3 chế độ ánh sáng")
                .description("Đèn bàn học cảm ứng 3 mức sáng Trắng - Vàng - Trung tính, cổ ngỗng uốn dẻo 360 độ, kẹp trực tiếp vào thành giường tầng hoặc để bàn đều được. Bảo vệ mắt cực tốt khi code đêm.")
                .price(new BigDecimal("60000"))
                .originalPrice(new BigDecimal("150000"))
                .isFree(false)
                .isUrgent(false)
                .itemCondition(ProductCondition.LIKE_NEW_95)
                .conditionNote("Like new • Ánh sáng dịu mắt")
                .passReason("Dọn phòng / Chuyển trọ")
                .pickupSpot("Sảnh tòa nhà D")
                .status(ProductStatus.APPROVED)
                .viewCount(64)
                .favoriteCount(8)
                .category(catElectronics)
                .province(locC.province())
                .ward(locC.ward())
                .seller(ngocAnh)
                .imageUrls(List.of(
                        "https://images.unsplash.com/photo-1507473885765-e6ed057f782c?w=800&auto=format&fit=crop&q=80"
                ))
                .build());

        Product p6 = productRepository.save(Product.builder()
                .title("Giày Biti's Hunter X trắng size 40 mang đúng 2 lần")
                .description("Mua đi sự kiện nhưng hơi kích chân nên chỉ mới mang đúng 2 buổi. Đế LiteFlex còn nguyên gai trắng tinh, đã giặt sạch thơm tho, full box Biti's.")
                .price(new BigDecimal("195000"))
                .originalPrice(new BigDecimal("520000"))
                .isFree(false)
                .isUrgent(false)
                .itemCondition(ProductCondition.LIKE_NEW_95)
                .conditionNote("Mới 95% • Size 40")
                .passReason("Ít dùng để phí")
                .pickupSpot("Cổng chính trung tâm thương mại")
                .status(ProductStatus.APPROVED)
                .viewCount(112)
                .favoriteCount(16)
                .category(catFashion)
                .province(locA.province())
                .ward(locA.ward())
                .seller(hoangPhuc)
                .imageUrls(List.of(
                        "https://images.unsplash.com/photo-1542291026-7eec264c27ff?w=800&auto=format&fit=crop&q=80"
                ))
                .build());

        Product p7 = productRepository.save(Product.builder()
                .title("Kệ nhựa đầu giường 3 tầng có bánh xe đẩy")
                .description("Kệ nhựa PP dày dặn màu kem Hàn Quốc, 3 tầng đựng mỹ phẩm, sách vở, đồ ăn vặt cực gọn. Có 4 bánh xe xoay 360 độ dễ dàng kéo ra kéo vào vệ sinh.")
                .price(new BigDecimal("75000"))
                .originalPrice(new BigDecimal("165000"))
                .isFree(false)
                .isUrgent(false)
                .itemCondition(ProductCondition.GOOD_85)
                .conditionNote("Mới 90% • Nhựa dày chắc chắn")
                .passReason("Dọn phòng / Chuyển trọ")
                .pickupSpot("Sảnh tòa nhà A")
                .status(ProductStatus.APPROVED)
                .viewCount(53)
                .favoriteCount(7)
                .category(catDecor)
                .province(locA.province())
                .ward(locA.ward())
                .seller(minhThu)
                .imageUrls(List.of(
                        "https://images.unsplash.com/photo-1594620302200-9a762244a156?w=800&auto=format&fit=crop&q=80"
                ))
                .build());

        Product p8 = productRepository.save(Product.builder()
                .title("Xe đạp thể thao Martin 107 đi lại trong khu dân cư")
                .description("Xe đạp sườn nhôm nhẹ, thắng đĩa ăn, lốp mới thay. Đi quanh khu nhà hay ra chợ chỉ mất vài phút, tiết kiệm tiền xăng. Tặng kèm khóa dây chống trộm.")
                .price(new BigDecimal("450000"))
                .originalPrice(new BigDecimal("1200000"))
                .isFree(false)
                .isUrgent(true)
                .itemCondition(ProductCondition.GOOD_85)
                .conditionNote("Chạy êm • Tặng khóa số")
                .passReason("Lên đời xe máy")
                .pickupSpot("Nhà xe tòa nhà A")
                .status(ProductStatus.APPROVED)
                .viewCount(180)
                .favoriteCount(27)
                .category(catVehicle)
                .province(locA.province())
                .ward(locA.ward())
                .seller(hoangPhuc)
                .imageUrls(List.of(
                        "https://images.unsplash.com/photo-1485965120184-e220f721d03e?w=800&auto=format&fit=crop&q=80"
                ))
                .build());

        // Tạo 2 tin đăng ở trạng thái PENDING để Admin kiểm duyệt trên Web Admin
        productRepository.save(Product.builder()
                .title("Máy tính bỏ túi Casio fx-580VN X chính hãng Bitex")
                .description("Máy tính quốc dân cho học sinh, kỹ sư giải hệ phương trình, ma trận, tích phân siêu nhanh. Nút bấm nhạy, màn hình LCD rõ nét, còn tem chống giả Bitex.")
                .price(new BigDecimal("280000"))
                .originalPrice(new BigDecimal("650000"))
                .isFree(false)
                .isUrgent(false)
                .itemCondition(ProductCondition.LIKE_NEW_95)
                .conditionNote("Mới 96% • Còn tem Bitex")
                .passReason("Học xong môn / Qua môn")
                .pickupSpot("Sảnh thư viện thành phố")
                .status(ProductStatus.PENDING)
                .viewCount(12)
                .favoriteCount(2)
                .category(catBooks)
                .province(locB.province())
                .ward(locB.ward())
                .seller(hoangYen)
                .imageUrls(List.of(
                        "https://images.unsplash.com/photo-1587145820266-a5951ee6f620?w=800&auto=format&fit=crop&q=80"
                ))
                .build());

        productRepository.save(Product.builder()
                .title("Bàn phím cơ không dây Keychron K6 Red Switch (Pass nhanh)")
                .description("Bàn phím cơ nhỏ gọn 65% kết nối Bluetooth 3 thiết bị, gõ code cực sướng không gây ồn cho bạn cùng phòng. Đủ cáp Type-C và keycap puller.")
                .price(new BigDecimal("550000"))
                .originalPrice(new BigDecimal("1450000"))
                .isFree(false)
                .isUrgent(true)
                .itemCondition(ProductCondition.LIKE_NEW_95)
                .conditionNote("Mới 95% • Pin trâu 2 tuần")
                .passReason("Lên đời đồ mới")
                .pickupSpot("Sảnh tòa nhà A")
                .status(ProductStatus.PENDING)
                .viewCount(25)
                .favoriteCount(5)
                .category(catElectronics)
                .province(locA.province())
                .ward(locA.ward())
                .seller(hoangPhuc)
                .imageUrls(List.of(
                        "https://images.unsplash.com/photo-1587829741301-dc798b83add3?w=800&auto=format&fit=crop&q=80"
                ))
                .build());

        // 5. Tạo dữ liệu Yêu thích, Đơn đặt mua & Tin nhắn Chat mẫu cho Minh Thư
        wishlistRepository.save(Wishlist.builder().user(minhThu).product(p1).build());
        wishlistRepository.save(Wishlist.builder().user(minhThu).product(p3).build());

        // Đơn 1: đang chờ người bán duyệt — đã chốt phí sàn tại thời điểm tạo
        com.chodocu.backend.dto.admin.FeeCalculationResponse fee1 =
                platformSettingService.calculate(new BigDecimal("110000"));
        OrderRequest order1 = orderRepository.save(OrderRequest.builder()
                .product(p1)
                .buyer(minhThu)
                .seller(hoangYen)
                .offeredPrice(new BigDecimal("110000"))
                .meetupLocation("Sảnh tầng 1 tòa nhà A")
                .meetupTime("17:00 Hôm nay")
                .buyerNote("Chiều 17h mình xuống sảnh nhận bàn nhé Yến ơi!")
                .status(OrderStatus.PENDING)
                .platformFeeRate(fee1.getFeeRate())
                .platformFeeAmount(fee1.getPlatformFeeAmount())
                .finalSellerAmount(fee1.getSellerReceiveAmount())
                .finalBuyerAmount(fee1.getBuyerPayAmount())
                .feePayer(fee1.getFeePayer())
                .build());
        order1.setOrderCode(String.format("PD%06d", order1.getId()));
        orderRepository.save(order1);

        // Đơn 2: đã hoàn tất — dùng để demo báo cáo phí sàn của admin
        com.chodocu.backend.dto.admin.FeeCalculationResponse fee2 =
                platformSettingService.calculate(new BigDecimal("120000"));
        OrderRequest order2 = orderRepository.save(OrderRequest.builder()
                .product(p2)
                .buyer(ngocAnh)
                .seller(hoangYen)
                .offeredPrice(new BigDecimal("120000"))
                .meetupLocation("Cổng khu dân cư")
                .meetupTime("Hôm qua")
                .status(OrderStatus.COMPLETED)
                .paymentStatus("COMPLETED")
                .platformFeeRate(fee2.getFeeRate())
                .platformFeeAmount(fee2.getPlatformFeeAmount())
                .finalSellerAmount(fee2.getSellerReceiveAmount())
                .finalBuyerAmount(fee2.getBuyerPayAmount())
                .feePayer(fee2.getFeePayer())
                .completedAt(java.time.LocalDateTime.now())
                .build());
        order2.setOrderCode(String.format("PD%06d", order2.getId()));
        orderRepository.save(order2);

        p2.setStatus(ProductStatus.SOLD);
        productRepository.save(p2);

        transactionRepository.save(Transaction.builder()
                .order(order2)
                .buyer(ngocAnh)
                .seller(hoangYen)
                .product(p2)
                .transactionAmount(new BigDecimal("120000"))
                .platformFeeRate(fee2.getFeeRate())
                .platformFeeAmount(fee2.getPlatformFeeAmount())
                .sellerReceiveAmount(fee2.getSellerReceiveAmount())
                .build());

        chatMessageRepository.save(ChatMessage.builder()
                .sender(minhThu)
                .receiver(hoangYen)
                .product(p1)
                .content("Chào bạn Yến ơi, bàn này bạn còn pass không ạ? Chiều nay mình qua xem đồ được không?")
                .messageType("TEXT")
                .isRead(true)
                .build());

        chatMessageRepository.save(ChatMessage.builder()
                .sender(hoangYen)
                .receiver(minhThu)
                .product(p1)
                .content("Chào bạn! Bàn vẫn còn nha, gỗ còn rất chắc chắn không trầy mép đâu. Chiều tầm 17h mình tan làm về, hẹn bạn ở sảnh tầng 1 tòa nhà A nha!")
                .messageType("TEXT")
                .isRead(true)
                .build());

        chatMessageRepository.save(ChatMessage.builder()
                .sender(minhThu)
                .receiver(hoangYen)
                .product(p1)
                .content("Phiếu Hẹn Giao Dịch: Sảnh tầng 1 tòa nhà A lúc 17:00 Hôm nay")
                .messageType("MEETUP")
                .offeredPrice(new BigDecimal("110000"))
                .meetupLocation("Sảnh tầng 1 tòa nhà A")
                .meetupTime("17:00 Hôm nay")
                .isRead(false)
                .build());

        log.info("Hoàn tất khởi tạo dữ liệu mẫu Chợ Đồ Cũ!");
    }

    /** Khu vực mẫu (có thể thiếu cả tỉnh lẫn phường / xã khi bảng chưa có dữ liệu). */
    private record SampleLocation(Province province, Ward ward) {
    }

    /**
     * Chọn khu vực mẫu từ dữ liệu đã nạp: tỉnh theo tên (không có thì lấy tỉnh đầu tiên),
     * phường / xã thứ wardIndex của tỉnh đó (xếp theo id để kết quả ổn định). Bảng trống -> không có khu vực.
     */
    private SampleLocation sampleLocation(String provinceName, int wardIndex) {
        List<Province> provinces = provinceRepository.findAllByOrderByNameAsc();
        if (provinces.isEmpty()) {
            return new SampleLocation(null, null);
        }
        Province province = provinces.stream()
                .filter(p -> provinceName.equals(p.getName()))
                .findFirst()
                .orElse(provinces.get(0));
        List<Ward> wards = wardRepository.findByProvinceId(province.getId()).stream()
                .sorted(java.util.Comparator.comparing(Ward::getId))
                .toList();
        Ward ward = wards.isEmpty() ? null : wards.get(wardIndex % wards.size());
        return new SampleLocation(province, ward);
    }

    /** Xóa avatar tự sinh (dicebear / pravatar) còn sót từ dữ liệu cũ -> app hiện chữ cái đầu tên. */
    private void clearGeneratedAvatars() {
        int cleared = userRepository.clearGeneratedAvatars();
        if (cleared > 0) {
            log.info("Đã xóa {} avatar tự sinh khỏi tài khoản người dùng.", cleared);
        }
    }

    /**
     * Cấu hình phí sàn & vận hành mặc định.
     * Chạy mỗi lần khởi động nhưng chỉ chèn khi key chưa tồn tại (admin đã sửa thì giữ nguyên).
     */
    private void seedPlatformConfig() {
        java.util.Set<String> existingKeys = platformSettingRepository.findAll().stream()
                .map(PlatformSetting::getKey)
                .collect(java.util.stream.Collectors.toSet());
        java.util.List<PlatformSetting> toInsert = new java.util.ArrayList<>();

        addSettingIfMissing(existingKeys, toInsert, "platform_fee_rate", "0.05", "Tỷ lệ phí sàn cơ bản (0.05 = 5%)");
        addSettingIfMissing(existingKeys, toInsert, "min_platform_fee", "2000", "Phí sàn tối thiểu (VNĐ)");
        addSettingIfMissing(existingKeys, toInsert, "max_platform_fee", "50000", "Phí sàn tối đa (VNĐ). 0 = không giới hạn");
        addSettingIfMissing(existingKeys, toInsert, "fee_enabled", "true", "Bật/tắt thu phí sàn");
        addSettingIfMissing(existingKeys, toInsert, "fee_round_step", "1000", "Làm tròn phí theo bước (VNĐ)");
        addSettingIfMissing(existingKeys, toInsert, "post_require_approval", "true", "Bài đăng phải chờ admin duyệt");
        addSettingIfMissing(existingKeys, toInsert, "max_images_per_post", "5", "Số ảnh tối đa mỗi bài đăng");
        addSettingIfMissing(existingKeys, toInsert, "order_auto_cancel_hours", "72", "Tự hủy đơn PENDING sau N giờ. 0 = tắt");
        addSettingIfMissing(existingKeys, toInsert, "min_wallet_balance_to_post", "50000",
                "Số dư ví khả dụng tối thiểu để đăng bài bán (VNĐ). 0 = tắt");
        addSettingIfMissing(existingKeys, toInsert, "app_name", "Chợ Đồ Cũ", "Tên ứng dụng hiển thị");
        // fee_payer (phí luôn do người bán chịu) và min_withdraw_amount (ví không rút tiền) đã bỏ: không tạo nữa.

        if (!toInsert.isEmpty()) {
            platformSettingRepository.saveAll(toInsert);
            platformSettingService.invalidateCache();
        }

        if (platformFeeTierRepository.count() == 0) {
            platformFeeTierRepository.saveAll(List.of(
                    PlatformFeeTier.builder()
                            .name("Đơn nhỏ (< 100.000đ)")
                            .minAmount(BigDecimal.ZERO)
                            .maxAmount(new BigDecimal("100000"))
                            .feeRate(new BigDecimal("0.03"))
                            .priority(10)
                            .active(true)
                            .build(),
                    PlatformFeeTier.builder()
                            .name("Đơn vừa (100k - 1 triệu)")
                            .minAmount(new BigDecimal("100000"))
                            .maxAmount(new BigDecimal("1000000"))
                            .feeRate(new BigDecimal("0.04"))
                            .priority(20)
                            .active(true)
                            .build(),
                    PlatformFeeTier.builder()
                            .name("Đơn lớn (> 1 triệu)")
                            .minAmount(new BigDecimal("1000000"))
                            .maxAmount(null)
                            .feeRate(new BigDecimal("0.05"))
                            .priority(30)
                            .active(true)
                            .build()
            ));
            platformSettingService.invalidateCache();
            log.info("Đã tạo 3 bậc phí sàn mặc định.");
        }
    }

    private void ensureDeviceTokensTable() {
        try {
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS device_tokens (
                        id BIGSERIAL PRIMARY KEY,
                        user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                        token VARCHAR(500) NOT NULL UNIQUE,
                        platform VARCHAR(30) NOT NULL DEFAULT 'ANDROID',
                        package_name VARCHAR(120),
                        created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                        updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                    )
                    """);
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_device_tokens_user ON device_tokens(user_id)");
        } catch (Exception e) {
            log.warn("Không thể tự tạo bảng device_tokens: {}", e.getMessage());
        }
    }

    private void addSettingIfMissing(java.util.Set<String> existingKeys, java.util.List<PlatformSetting> toInsert,
                                     String key, String value, String description) {
        if (!existingKeys.contains(key)) {
            toInsert.add(PlatformSetting.builder()
                    .key(key)
                    .value(value)
                    .description(description)
                    .build());
        }
    }
}
