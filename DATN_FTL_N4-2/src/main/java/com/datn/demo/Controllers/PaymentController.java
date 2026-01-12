package com.datn.demo.Controllers;

import com.datn.demo.Entities.*;
import com.datn.demo.Repositories.*;
import com.datn.demo.Services.TicketService;
import com.datn.demo.Services.VNPAYService;
import com.datn.demo.models.SeatInfo;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;

@Controller
public class PaymentController {

    @Autowired
    private SeatRepository seatRepository;
    @Autowired
    private VNPAYService vnPayService;
    @Autowired
    private InvoiceRepository invoiceRepository;
    @Autowired
    private ShowtimeRepository showtimeRepository;
    @Autowired
    private TicketRepository ticketRepository;
    @Autowired
    private TicketService ticketService;

    @GetMapping({"/thanhtoan"})
    public String home() {
        return "main/user/invoice";
    }

    @PostMapping("/submitOrder")
    public String submitOrder(HttpServletRequest request, Model model, HttpSession session) {
        Integer totalPaymentInt = (Integer) session.getAttribute("totalPaymentInt");
        List<SeatInfo> selectedSeats = (List<SeatInfo>) session.getAttribute("selectedSeats");
        Integer showtimeId = (Integer) session.getAttribute("showtimeId");
        AccountEntity acc = (AccountEntity) session.getAttribute("acc");

        if (selectedSeats == null || selectedSeats.isEmpty() || acc == null) {
            model.addAttribute("Message", "Lỗi");
            model.addAttribute("errorContent", "Thông tin không hợp lệ!");
            return "main/user/404";
        }

        // Check ghế trùng
        List<TicketEntity> existingTickets = ticketService.getTicketsByShowtimeId(showtimeId);
        for (SeatInfo selectedSeat : selectedSeats) {
            for (TicketEntity ticket : existingTickets) {
                if (selectedSeat.getSeatId() == ticket.getSeatId()) {
                    model.addAttribute("Message", "Lỗi");
                    model.addAttribute("errorContent", "Ghế đã bị đặt!");
                    return "main/user/404";
                }
            }
        }

        String baseUrl = request.getScheme() + "://" + request.getServerName() + ":" + request.getServerPort();

        // GỬI ID ĐI ĐỂ CHỮ KÝ AN TOÀN TUYỆT ĐỐI
        String orderInfor = "MA_KH_" + acc.getAccountId();
        String vnpayUrl = vnPayService.createOrder(request, totalPaymentInt, orderInfor, baseUrl);

        return "redirect:" + vnpayUrl;
    }

    @GetMapping("/vnpay-payment-return")
    public String paymentCompleted(HttpServletRequest request, HttpSession session, Model model) {
        // 1. Check chữ ký ngay lập tức
        int paymentStatus = vnPayService.orderReturn(request);

        if (paymentStatus == -1) {
            model.addAttribute("Message", "Lỗi Bảo Mật");
            model.addAttribute("errorContent", "Chữ ký không hợp lệ!");
            return "main/user/404";
        }

        // 2. Lấy lại Account từ Session (Cái này từ DB, có tên thật)
        AccountEntity acc = (AccountEntity) session.getAttribute("acc");

        String paymentTime = request.getParameter("vnp_PayDate");
        String transactionId = request.getParameter("vnp_TransactionNo");
        String totalPriceString = request.getParameter("vnp_Amount");

        BigDecimal totalPrice = new BigDecimal(totalPriceString).divide(BigDecimal.valueOf(100));

        // CHỖ NÀY NÈ: Thay vì in cái ID "đéo ai hiểu", mình in TÊN KHÁCH HÀNG
        if (acc != null) {
            model.addAttribute("customerName", acc.getFullName()); // Hiện tên: Nguyễn Văn A
        } else {
            model.addAttribute("customerName", "Khách hàng");
        }

        model.addAttribute("totalPrice", totalPrice);
        model.addAttribute("paymentTime", paymentTime);
        model.addAttribute("transactionId", transactionId);

        // 3. Logic thành công
        if (paymentStatus == 1) {
            List<SeatInfo> selectedSeats = (List<SeatInfo>) session.getAttribute("selectedSeats");
            Integer showtimeId = (Integer) session.getAttribute("showtimeId");

            // Check phát cuối
            List<TicketEntity> listTickets = ticketService.getTicketsByShowtimeId(showtimeId);
            for (SeatInfo selectedSeat : selectedSeats) {
                for (TicketEntity ticket : listTickets) {
                    if (selectedSeat.getSeatId() == ticket.getSeatId()) {
                        model.addAttribute("Message", "Thông báo");
                        model.addAttribute("errorContent", "Có người đã nhanh tay thanh toán trước bạn!");
                        return "main/user/404";
                    }
                }
            }

            // Lưu DB
            InvoiceEntity invoice = createInvoice(session, totalPrice, paymentTime);
            if (invoice != null) {
                invoiceRepository.save(invoice);
                createTickets(session, invoice);

                session.removeAttribute("totalPaymentInt");
                session.removeAttribute("selectedSeats");

                return "orderSuccess";
            }
        }
        return "orderFail";
    }

    private InvoiceEntity createInvoice(HttpSession session, BigDecimal totalPrice, String paymentTime) {
        InvoiceEntity invoice = new InvoiceEntity();
        AccountEntity account = (AccountEntity) session.getAttribute("acc");
        Integer showtimeId = (Integer) session.getAttribute("showtimeId");

        if (account == null || showtimeId == null) return null;

        ShowtimeEntity showtime = showtimeRepository.findByShowtimeId(showtimeId);
        if (showtime == null) return null;

        invoice.setAccount(account); // Lưu thẳng Object Account có tên đầy đủ vào DB
        invoice.setShowtime(showtime);
        invoice.setBookingDate(LocalDate.now());

        try {
            DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
            LocalTime time = LocalTime.parse(paymentTime, formatter);
            invoice.setBookingTime(time);
        } catch (Exception e) {
            invoice.setBookingTime(LocalTime.now());
        }

        invoice.setStatus("Đã thanh toán");
        invoice.setTotalAmount(totalPrice);
        return invoice;
    }

    private void createTickets(HttpSession session, InvoiceEntity invoice) {
        List<SeatInfo> selectedSeats = (List<SeatInfo>) session.getAttribute("selectedSeats");
        Integer showtimeId = (Integer) session.getAttribute("showtimeId");

        if (selectedSeats != null) {
            for (SeatInfo seat : selectedSeats) {
                TicketEntity ticket = new TicketEntity();
                ticket.setInvoiceId(invoice.getInvoiceId());
                ticket.setSeatId(seat.getSeatId());
                ticket.setShowtimeId(showtimeId);
                ticketRepository.save(ticket);
            }
        }
    }
}