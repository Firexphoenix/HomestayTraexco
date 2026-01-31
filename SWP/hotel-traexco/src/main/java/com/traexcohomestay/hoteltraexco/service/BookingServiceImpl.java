package com.traexcohomestay.hoteltraexco.service;


import com.traexcohomestay.hoteltraexco.dto.BookingDTO;
import com.traexcohomestay.hoteltraexco.dto.NotificationDTO;
import com.traexcohomestay.hoteltraexco.dto.ServiceDTO;
import com.traexcohomestay.hoteltraexco.dto.ServiceTypeDTO;
import com.traexcohomestay.hoteltraexco.exception.ResourceNotFoundException;
import com.traexcohomestay.hoteltraexco.model.*;
import com.traexcohomestay.hoteltraexco.repository.*;
import com.traexcohomestay.hoteltraexco.repository.PaymentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;


@Service
@Transactional
public class BookingServiceImpl implements BookingService {
    private static final Logger logger = LoggerFactory.getLogger(BookingServiceImpl.class);
    private final PaymentRepository paymentRepository;
    private final BookingRepository bookingRepository;
    private final UserRepository userRepository;
    private final RoomRepository roomRepository;
    private final BookingServiceService bookingServiceService;
    private final NotificationRepository notificationRepository;
    private final CancellationPolicyRepository cancellationPolicyRepository;
    private final HomestayRepository homestayRepository;
    private final ServiceRepository serviceRepository;
    private final SimpMessagingTemplate messagingTemplate;
    private final NotificationService notificationService;


    @Autowired
    public BookingServiceImpl(BookingRepository bookingRepository, UserRepository userRepository, RoomRepository roomRepository, BookingServiceService bookingServiceService, NotificationRepository notificationRepository, CancellationPolicyRepository cancellationPolicyRepository, HomestayRepository homestayRepository, ServiceRepository serviceRepository, PaymentRepository paymentRepository, SimpMessagingTemplate messagingTemplate, NotificationService notificationService) {
        this.bookingRepository = bookingRepository;
        this.userRepository = userRepository;
        this.roomRepository = roomRepository;
        this.bookingServiceService = bookingServiceService;
        this.notificationRepository = notificationRepository;
        this.cancellationPolicyRepository = cancellationPolicyRepository;
        this.homestayRepository = homestayRepository;
        this.paymentRepository = paymentRepository;
        this.serviceRepository = serviceRepository;
        this.messagingTemplate = messagingTemplate;
        this.notificationService = notificationService;
    }

    @Override
    public BookingDTO createBooking(BookingDTO bookingDTO) {
        logger.info("Received booking request: {}", bookingDTO);
        if (bookingDTO == null) {
            logger.error("BookingDTO là null");
            throw new IllegalArgumentException("Thông tin đặt phòng không được để trống");
        }
        if (bookingDTO.getUserId() == null || bookingDTO.getHomestayId() == null || bookingDTO.getRoomNumber() == null || bookingDTO.getCheckInDate() == null || bookingDTO.getCheckOutDate() == null || bookingDTO.getAdults() == null || bookingDTO.getChildren() == null || bookingDTO.getTotalPeople() == null || bookingDTO.getTotalAmount() == null) {
            logger.error("Thiếu các trường bắt buộc trong bookingDTO: {}", bookingDTO);
            throw new IllegalArgumentException("Vui lòng điền đầy đủ thông tin bắt buộc");
        }
        LocalDate today = LocalDate.now();
        if (!bookingDTO.getCheckInDate().isAfter(today.plusDays(1))) {
            logger.error("Ngày nhận phòng {} không đủ 2 ngày kể từ hôm nay", bookingDTO.getCheckInDate());
            throw new IllegalArgumentException("Ngày nhận phòng phải cách thời điểm hiện tại ít nhất 2 ngày.");
        }
        User user = userRepository.findById(bookingDTO.getUserId()).orElseThrow(() -> {
            logger.error("Không tìm thấy người dùng với id: {}", bookingDTO.getUserId());
            return new ResourceNotFoundException("Không tìm thấy người dùng với id: " + bookingDTO.getUserId());
        });
        logger.info("Đã tìm thấy người dùng: {}", user);
        RoomId roomId = new RoomId(bookingDTO.getHomestayId(), bookingDTO.getRoomNumber());
        Room room = roomRepository.findById(roomId).orElseThrow(() -> {
            logger.error("Không tìm thấy phòng với homestayId: {} và roomNumber: {}", bookingDTO.getHomestayId(), bookingDTO.getRoomNumber());
            return new ResourceNotFoundException("Không tìm thấy phòng với homestayId: " + bookingDTO.getHomestayId() + " và số phòng: " + bookingDTO.getRoomNumber());
        });
        logger.info("Đã tìm thấy phòng: {}", room);
        // Check for overlapping bookings
        List<Booking> conflictingBookings = bookingRepository.findByRooms_Id_HomestayIdAndRooms_Id_RoomNumber(bookingDTO.getHomestayId(), bookingDTO.getRoomNumber()).stream().filter(b -> b.getStatus().equals("CONFIRMED") && !(bookingDTO.getCheckOutDate().isBefore(b.getCheckInDate()) || bookingDTO.getCheckInDate().isAfter(b.getCheckOutDate()))).collect(Collectors.toList());
        if (!conflictingBookings.isEmpty()) {
            logger.error("Phòng không khả dụng trong khoảng thời gian yêu cầu: checkIn={}, checkOut={}", bookingDTO.getCheckInDate(), bookingDTO.getCheckOutDate());
            throw new IllegalStateException("Phòng không khả dụng trong khoảng thời gian yêu cầu");
        }
        Booking booking = new Booking();
        booking.setUser(user);
        booking.setRooms(room);
        booking.setCheckInDate(bookingDTO.getCheckInDate());
        booking.setCheckOutDate(bookingDTO.getCheckOutDate());
        booking.setAdults(bookingDTO.getAdults());
        booking.setChildren(bookingDTO.getChildren());
        booking.setTotalPeople(bookingDTO.getTotalPeople());
        booking.setTotalAmount(bookingDTO.getTotalAmount());
        booking.setStatus("PENDING");
        BigDecimal serviceTotal = BigDecimal.ZERO;
        List<String> serviceIds = bookingDTO.getServices() != null ? bookingDTO.getServices() : new ArrayList<>();
        if (!serviceIds.isEmpty()) {
            List<com.traexcohomestay.hoteltraexco.model.Service> services = serviceIds.stream().map(id -> serviceRepository.findById(Integer.valueOf(id)).orElseThrow(() -> new ResourceNotFoundException("Service not found with id: " + id))).collect(Collectors.toList());
            serviceTotal = services.stream().map(com.traexcohomestay.hoteltraexco.model.Service::getPrice).reduce(BigDecimal.ZERO, BigDecimal::add);
        }
        booking.setTotalAmount(bookingDTO.getTotalAmount().add(serviceTotal));
        try {
            Booking savedBooking = bookingRepository.save(booking);
            logger.info("Saved booking ID: {}", savedBooking.getId());
            Homestay homestay = homestayRepository.findById(bookingDTO.getHomestayId()).orElseThrow(() -> new ResourceNotFoundException("Homestay not found with id: " + bookingDTO.getHomestayId()));
            User host = userRepository.findHostById(homestay.getHostId()).orElseThrow(() -> new ResourceNotFoundException("Host not found for homestay: " + homestay.getHomestayId()));
            Notification notification = new Notification();
            notification.setUser(host);
            notification.setMessage("Đặt phòng mới: Booking #" + savedBooking.getId() + " cho phòng " + bookingDTO.getRoomNumber());
            notification.setType("BOOKING_CREATED");
            notification.setStatus(false);
            notification.setCreatedAt(Instant.now());
            notificationRepository.save(notification);
            logger.info("Created notification for host: {}", host.getId());
            NotificationDTO notificationDTO = new NotificationDTO();
            notificationDTO.setId(notification.getId());
            notificationDTO.setUserId(host.getId());
            notificationDTO.setMessage(notification.getMessage());
            notificationDTO.setType(notification.getType());
            notificationDTO.setStatus(notification.getStatus());
            notificationDTO.setCreatedAt(notification.getCreatedAt());
            messagingTemplate.convertAndSend("/topic/notifications/" + host.getId(), notificationDTO);
            notificationService.sendEmail(host, notification);
            BookingDTO result = convertToDTO(savedBooking);
            bookingServiceService.processServices(savedBooking, serviceIds, result);
            logger.info("Returning BookingDTO: {}", result);
            return result;
        } catch (Exception e) {
            logger.error("Error saving booking: {}", e.getMessage(), e);
            throw e;
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<BookingDTO> getBookingsByHomestay(Integer homestayId) {
        logger.info("Fetching bookings for homestayId: {}", homestayId);
        List<Booking> bookings = bookingRepository.findByRooms_Id_HomestayId(homestayId);
        return bookings.stream().map(this::convertToDTO).collect(Collectors.toList());
    }

    @Override
    @Transactional(readOnly = true)
    public List<BookingDTO> getBookingsByHost(Integer hostId) {
        logger.info("Fetching bookings for hostId: {}", hostId);
        List<Booking> bookings = bookingRepository.findByRoomsHomestayHostId(hostId);
        return bookings.stream().map(this::convertToDTO).collect(Collectors.toList());
    }

    @Override
    public BookingDTO updateBookingStatus(Integer bookingId, String status) {
        logger.info("Cập nhật trạng thái đặt phòng ID: {} thành: {}", bookingId, status);
        Booking booking = bookingRepository.findById(bookingId).orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy đơn đặt phòng với id: " + bookingId));
        if (!List.of("PENDING", "CONFIRMED", "CANCELLED").contains(status)) {
            throw new IllegalArgumentException("Trạng thái không hợp lệ: " + status);
        }
        booking.setStatus(status);
        Booking updatedBooking = bookingRepository.save(booking);
        User customer = updatedBooking.getUser();
        Notification notification = new Notification();
        notification.setUser(customer);
        if (status.equals("CONFIRMED")) {
            notification.setMessage("Đặt phòng #" + bookingId + " của bạn đã được chấp nhận");
            notification.setType("BOOKING_CONFIRMED");
        } else if (status.equals("CANCELLED")) {
            notification.setMessage("Đặt phòng #" + bookingId + " của bạn đã bị từ chối");
            notification.setType("BOOKING_REJECTED");
        }
        notification.setStatus(false);
        notification.setCreatedAt(Instant.now());
        notificationRepository.save(notification);
        logger.info("Created notification for customer: {}", customer.getId());
        NotificationDTO notificationDTO = buildNotificationDTO(notification);
        messagingTemplate.convertAndSend("/topic/notifications/" + customer.getId(), notificationDTO);
        notificationService.sendEmail(customer, notification);
        return convertToDTO(updatedBooking);
    }
    @Override
    public BookingDTO cancelBooking(Integer bookingId) {
        logger.info("Hủy đơn đặt phòng ID: {}", bookingId);
        Booking booking = bookingRepository.findById(bookingId).orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy đơn đặt phòng với id: " + bookingId));
        if (booking.getStatus().equals("CANCELLED")) {
            throw new IllegalStateException("Đơn đặt phòng đã bị hủy trước đó");
        }
        if (booking.getRooms() == null || booking.getRooms().getId() == null) {
            throw new IllegalStateException("Phòng không hợp lệ trong đặt phòng.");
        }
        if (booking.getCheckInDate() == null) {
            throw new IllegalStateException("Ngày nhận phòng không hợp lệ.");
        }
        // Tính số ngày trước ngày check-in
        long daysUntilCheckIn = ChronoUnit.DAYS.between(Instant.now(), booking.getCheckInDate().atStartOfDay(ZoneId.systemDefault()).toInstant());
        Integer homestayId = booking.getRooms().getId().getHomestayId();
        List<CancellationPolicy> policies = cancellationPolicyRepository.findByHomestayId(homestayId);
        BigDecimal refundPercentage = BigDecimal.ZERO;
        for (CancellationPolicy policy : policies) {
            if (daysUntilCheckIn >= policy.getDaysBeforeCheckin()) {
                refundPercentage = policy.getRefundPercentage();
                break;
            }
        }
        booking.setStatus("CANCELLED");
        Booking updatedBooking = bookingRepository.save(booking);
        // Thông báo host
        Homestay homestay = homestayRepository.findById(homestayId).orElseThrow(() -> new ResourceNotFoundException("Homestay not found with id: " + homestayId));
        User host = userRepository.findHostById(homestay.getHostId()).orElseThrow(() -> new ResourceNotFoundException("Host not found for homestay: " + homestayId));
        Notification hostNotification = new Notification();
        hostNotification.setUser(host);
        hostNotification.setMessage("Đặt phòng #" + bookingId + " đã bị hủy, hoàn tiền " + refundPercentage + "%");
        hostNotification.setType("BOOKING_CANCELLED");
        hostNotification.setStatus(false);
        hostNotification.setCreatedAt(Instant.now());
        notificationRepository.save(hostNotification);
        messagingTemplate.convertAndSend("/topic/notifications/" + host.getId(), buildNotificationDTO(hostNotification));
        notificationService.sendEmail(host, hostNotification);

        // Thông báo khách
        User customer = updatedBooking.getUser();
        Notification customerNotification = new Notification();
        customerNotification.setUser(customer);
        customerNotification.setMessage("Bạn đã hủy đặt phòng #" + bookingId + ", hoàn tiền " + refundPercentage + "%");
        customerNotification.setType("BOOKING_CANCELLED_BY_USER");
        customerNotification.setStatus(false);
        customerNotification.setCreatedAt(Instant.now());
        notificationRepository.save(customerNotification);


        messagingTemplate.convertAndSend("/topic/notifications/" + customer.getId(), buildNotificationDTO(customerNotification));
        notificationService.sendEmail(customer, customerNotification);


        return convertToDTO(updatedBooking);
    }

    // Hàm tái sử dụng để tạo NotificationDTO
    private NotificationDTO buildNotificationDTO(Notification notification) {
        NotificationDTO dto = new NotificationDTO();
        dto.setId(notification.getId());
        dto.setUserId(notification.getUser().getId());
        dto.setMessage(notification.getMessage());
        dto.setType(notification.getType());
        dto.setStatus(notification.getStatus());
        dto.setCreatedAt(notification.getCreatedAt());
        return dto;
    }

    @Override
    public List<Booking> getBookingsWithServicesByUserId(int userId) {
        List<Booking> bookings = bookingRepository.findByUserId(userId);
        bookings.forEach(booking -> booking.getBookingServices().size());
        return bookings;
    }


    @Override
    public BookingDTO convertToDTO(Booking booking) {
        BookingDTO dto = new BookingDTO();
        dto.setId(booking.getId());
        dto.setUserId(booking.getUser().getId());
        dto.setUserName(booking.getUser().getFullName());
        dto.setEmail(booking.getUser().getEmail());


        // Room & Homestay
        Room room = booking.getRooms();
        Homestay homestay = room.getHomestay();
        dto.setHomestayName(homestay != null ? homestay.getHomestayName() : null);
        dto.setHomestayId(room.getId().getHomestayId());
        dto.setRoomNumber(room.getId().getRoomNumber());
        dto.setRoomType(room.getType());
        dto.setRoomPrice(room.getPrice());
        dto.setCheckInDate(booking.getCheckInDate());
        dto.setCheckOutDate(booking.getCheckOutDate());
        dto.setAdults(booking.getAdults());
        dto.setChildren(booking.getChildren());
        dto.setTotalPeople(booking.getTotalPeople());
        dto.setTotalAmount(booking.getTotalAmount());
        dto.setStatus(booking.getStatus());


        // Room Images
        if (room.getRoomImages() != null) {
            List<String> roomImgUrls = room.getRoomImages().stream().map(RoomImage::getImageUrl).collect(Collectors.toList());
            dto.setRoomImages(roomImgUrls);
        }


        // Homestay Images
        if (homestay.getImages() != null) {
            List<String> homestayImgUrls = homestay.getImages().stream().map(HomestayImage::getImageUrl).collect(Collectors.toList());
            dto.setHomestayImages(homestayImgUrls);
        }


        // Dịch vụ
        if (booking.getBookingServices() != null && !booking.getBookingServices().isEmpty()) {
            List<ServiceDTO> serviceDTOs = booking.getBookingServices().stream().map(bs -> {
                ServiceDTO serviceDTO = new ServiceDTO();
                serviceDTO.setId(bs.getService().getId());
                serviceDTO.setPrice(bs.getService().getPrice());
                serviceDTO.setSpecialNotes(bs.getService().getSpecialNotes());


                if (bs.getService().getServiceType() != null) {
                    ServiceTypeDTO typeDTO = new ServiceTypeDTO();
                    typeDTO.setServiceName(bs.getService().getServiceType().getServiceName());
                    serviceDTO.setServiceType(typeDTO);
                }
                return serviceDTO;
            }).collect(Collectors.toList());
            dto.setServiceDetails(serviceDTOs);
            List<String> serviceIds = serviceDTOs.stream().map(s -> String.valueOf(s.getId())).collect(Collectors.toList());
            dto.setServices(serviceIds);
        }
// Tính depositAmount
        Payment payment = paymentRepository.findByBookingId(booking.getId()).orElse(null);
        if (payment != null && payment.getPaymentMethod().startsWith("DEPOSIT_")) {
            dto.setDepositAmount(booking.getTotalAmount().multiply(BigDecimal.valueOf(0.3)));
        } else {
            dto.setDepositAmount(BigDecimal.ZERO);
        }


        return dto;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Object> getHostMetrics(Integer hostId) {
        Map<String, Object> metrics = new HashMap<>();
        metrics.put("totalBookings", bookingRepository.countByRoomsHomestayHostId(hostId));
        metrics.put("availableRooms", roomRepository.countByHomestayHostIdAndStatus(hostId, true));
        metrics.put("revenue", bookingRepository.sumRevenueByHostId(hostId));
        return metrics;
    }

    @Override
    public List<BookingDTO> getBookingsByUser(Integer userId) {
        List<Booking> bookings = bookingRepository.findByUserId(userId);
        return bookings.stream().map(this::convertToDTO).collect(Collectors.toList());
    }
}