// M3: Session-protected and CSRF-protected room & seat booking API endpoints.
package com.example.springboot.controller;

import com.example.springboot.common.Result;
import com.example.springboot.dto.booking.AdjustCreditRequest;
import com.example.springboot.dto.booking.AdminCancelBookingRequest;
import com.example.springboot.dto.booking.CreateBookingRequest;
import com.example.springboot.dto.booking.CreateRoomRequest;
import com.example.springboot.dto.booking.CreateSeatRequest;
import com.example.springboot.dto.booking.ReportSeatFaultRequest;
import com.example.springboot.dto.booking.ResolveSeatFaultRequest;
import com.example.springboot.dto.booking.UpdateRoomRequest;
import com.example.springboot.dto.booking.UpdateRuleConfigRequest;
import com.example.springboot.dto.booking.UpdateSeatRequest;
import com.example.springboot.dto.booking.WaitlistRequest;
import com.example.springboot.security.SessionSecurity;
import com.example.springboot.service.BookingAdminService;
import com.example.springboot.service.BookingException;
import com.example.springboot.service.BookingRuleCreditService;
import com.example.springboot.service.BookingService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpSession;
import javax.validation.Valid;
import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/bookings")
public class BookingController {
    @Resource
    private BookingService bookingService;

    @Autowired(required = false)
    private BookingAdminService bookingAdminService;

    @Autowired(required = false)
    private BookingRuleCreditService ruleCreditService;

    @GetMapping("/session")
    public Result<?> session(HttpSession session) {
        String accountId = requireAccountId(session);
        int separator = accountId.indexOf(':');
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("accountId", accountId);
        info.put("role", accountId.substring(0, separator));
        info.put("username", accountId.substring(separator + 1));
        info.put("csrfToken", SessionSecurity.token(session));
        info.put("dailyLimit", bookingService.getDailyLimit());
        info.put("maxActiveBookings", bookingService.getMaxActiveBookings());
        info.put("rules", bookingService.getRulesSnapshot());
        if (ruleCreditService != null) {
            info.put("credit", ruleCreditService.getAccountCredit(accountId));
        }
        return Result.success(info);
    }

    @GetMapping("/credit")
    public Result<?> credit(HttpSession session) {
        String accountId = requireAccountId(session);
        if (ruleCreditService == null) {
            Map<String, Object> fallback = new LinkedHashMap<>();
            fallback.put("accountId", accountId);
            fallback.put("score", 100);
            fallback.put("violationCount", 0);
            fallback.put("isBanned", false);
            return Result.success(fallback);
        }
        return Result.success(ruleCreditService.getAccountCredit(accountId));
    }

    @GetMapping("/rooms")
    public Result<?> rooms(HttpSession session) {
        requireAccountId(session);
        return Result.success(bookingService.listRooms());
    }

    @GetMapping("/availability")
    public Result<?> availability(
            @RequestParam Long roomId,
            @RequestParam String date,
            HttpSession session) {
        String accountId = requireAccountId(session);
        return Result.success(bookingService.getAvailability(roomId, LocalDate.parse(date), accountId));
    }

    @GetMapping("/mine")
    public Result<?> mine(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int pageSize,
            HttpSession session) {
        String accountId = requireAccountId(session);
        return Result.success(bookingService.listMinePage(accountId, status, page, pageSize));
    }

    @PostMapping("/mine/clear-history")
    public Result<?> clearHistory(HttpSession session, HttpServletRequest httpRequest) {
        String accountId = requireAccountId(session);
        requireCsrf(session, httpRequest);
        int cleared = bookingService.clearMyHistory(accountId);
        return Result.success(Collections.singletonMap("cleared", cleared));
    }

    @PostMapping
    public Result<?> create(
            @Valid @RequestBody CreateBookingRequest request,
            HttpSession session,
            HttpServletRequest httpRequest) {
        String accountId = requireAccountId(session);
        requireCsrf(session, httpRequest);
        LocalDate date = LocalDate.parse(request.getDate());
        if (request.getSeatId() == null) {
            return Result.success(bookingService.create(accountId, request.getRoomId(), date, request.getTimeSlot()));
        }
        return Result.success(bookingService.create(
                accountId, request.getRoomId(), request.getSeatId(), date, request.getTimeSlot()));
    }

    @PostMapping("/{bookingId}/cancel")
    public Result<?> cancel(
            @PathVariable Long bookingId,
            HttpSession session,
            HttpServletRequest httpRequest) {
        String accountId = requireAccountId(session);
        requireCsrf(session, httpRequest);
        bookingService.cancel(accountId, bookingId);
        return Result.success();
    }

    @PostMapping("/{bookingId}/check-in")
    public Result<?> checkIn(
            @PathVariable Long bookingId,
            HttpSession session,
            HttpServletRequest httpRequest) {
        String accountId = requireAccountId(session);
        requireCsrf(session, httpRequest);
        return Result.success(bookingService.checkIn(accountId, bookingId));
    }

    @PostMapping("/{bookingId}/temp-leave")
    public Result<?> tempLeave(
            @PathVariable Long bookingId,
            HttpSession session,
            HttpServletRequest httpRequest) {
        String accountId = requireAccountId(session);
        requireCsrf(session, httpRequest);
        return Result.success(bookingService.tempLeave(accountId, bookingId));
    }

    @PostMapping("/{bookingId}/check-out")
    public Result<?> checkOut(
            @PathVariable Long bookingId,
            HttpSession session,
            HttpServletRequest httpRequest) {
        String accountId = requireAccountId(session);
        requireCsrf(session, httpRequest);
        return Result.success(bookingService.checkOut(accountId, bookingId));
    }

    @PostMapping("/seats/{seatId}/report-fault")
    public Result<?> reportSeatFault(
            @PathVariable Long seatId,
            @Valid @RequestBody ReportSeatFaultRequest request,
            HttpSession session,
            HttpServletRequest httpRequest) {
        String accountId = requireAccountId(session);
        requireCsrf(session, httpRequest);
        if (request.getSeverity() == null || request.getSeverity().trim().isEmpty()) {
            return Result.success(bookingService.reportSeatFault(
                    accountId, seatId, request.getTitle(), request.getDescription()));
        }
        return Result.success(bookingService.reportSeatFault(
                accountId, seatId, request.getSeverity(), request.getTitle(), request.getDescription()));
    }

    @GetMapping("/waitlist/mine")
    public Result<?> myWaitlist(HttpSession session) {
        String accountId = requireAccountId(session);
        return Result.success(bookingService.listMyWaitlist(accountId));
    }

    @PostMapping("/waitlist")
    public Result<?> joinWaitlist(
            @Valid @RequestBody WaitlistRequest request,
            HttpSession session,
            HttpServletRequest httpRequest) {
        String accountId = requireAccountId(session);
        requireCsrf(session, httpRequest);
        return Result.success(bookingService.joinWaitlist(
                accountId, request.getRoomId(), LocalDate.parse(request.getDate()), request.getTimeSlot()));
    }

    @DeleteMapping("/waitlist/{waitlistId}")
    public Result<?> leaveWaitlist(
            @PathVariable Long waitlistId,
            HttpSession session,
            HttpServletRequest httpRequest) {
        String accountId = requireAccountId(session);
        requireCsrf(session, httpRequest);
        bookingService.leaveWaitlist(accountId, waitlistId);
        return Result.success();
    }

    @GetMapping("/admin/analytics")
    public Result<?> adminAnalytics(HttpSession session) {
        requireAdmin(session);
        return Result.success(requireAdminService().getAnalyticsDashboard());
    }

    @GetMapping("/admin/bookings")
    public Result<?> adminBookings(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long roomId,
            @RequestParam(required = false) String date,
            @RequestParam(defaultValue = "") String search,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int pageSize,
            HttpSession session) {
        requireAdmin(session);
        LocalDate parsedDate = (date == null || date.trim().isEmpty()) ? null : LocalDate.parse(date.trim());
        return Result.success(bookingService.listAllBookingsForAdmin(status, roomId, parsedDate, search, page, pageSize));
    }

    @PostMapping("/admin/bookings/{bookingId}/cancel")
    public Result<?> adminCancelBooking(
            @PathVariable Long bookingId,
            @Valid @RequestBody(required = false) AdminCancelBookingRequest request,
            HttpSession session,
            HttpServletRequest httpRequest) {
        String adminAccountId = requireAdmin(session);
        requireCsrf(session, httpRequest);
        String reason = request == null ? null : request.getReason();
        bookingService.adminCancelBooking(adminAccountId, bookingId, reason);
        return Result.success();
    }

    @PostMapping("/admin/bookings/{bookingId}/violation")
    public Result<?> adminMarkViolation(
            @PathVariable Long bookingId,
            @Valid @RequestBody(required = false) AdminCancelBookingRequest request,
            HttpSession session,
            HttpServletRequest httpRequest) {
        String adminAccountId = requireAdmin(session);
        requireCsrf(session, httpRequest);
        String reason = request == null ? null : request.getReason();
        bookingService.adminMarkViolation(adminAccountId, bookingId, reason);
        return Result.success();
    }

    @GetMapping("/admin/rooms")
    public Result<?> adminRooms(HttpSession session) {
        requireAdmin(session);
        if (bookingAdminService != null) {
            return Result.success(bookingAdminService.listAllRoomsWithSeats());
        }
        return Result.success(bookingService.listAllRoomsForAdmin());
    }

    @PostMapping("/admin/rooms")
    public Result<?> adminCreateRoom(
            @Valid @RequestBody CreateRoomRequest request,
            HttpSession session,
            HttpServletRequest httpRequest) {
        String adminAccountId = requireAdmin(session);
        requireCsrf(session, httpRequest);
        if (bookingAdminService != null) {
            return Result.success(bookingAdminService.createRoomWithSeats(
                    adminAccountId, request.getRoomCode(), request.getRoomName(), request.getCapacity()));
        }
        return Result.success(bookingService.createRoomForAdmin(
                request.getRoomCode(), request.getRoomName(), request.getCapacity()));
    }

    @PutMapping("/admin/rooms/{roomId}")
    public Result<?> adminUpdateRoom(
            @PathVariable Long roomId,
            @Valid @RequestBody UpdateRoomRequest request,
            HttpSession session,
            HttpServletRequest httpRequest) {
        String adminAccountId = requireAdmin(session);
        requireCsrf(session, httpRequest);
        if (bookingAdminService != null) {
            return Result.success(bookingAdminService.updateRoomAndSyncSeats(
                    adminAccountId, roomId, request.getRoomName(), request.getCapacity(), request.getActive()));
        }
        return Result.success(bookingService.updateRoomForAdmin(
                roomId, request.getRoomName(), request.getCapacity(), request.getActive()));
    }

    @GetMapping("/admin/rooms/{roomId}/seats")
    public Result<?> adminRoomSeats(@PathVariable Long roomId, HttpSession session) {
        requireAdmin(session);
        return Result.success(requireAdminService().listSeatsForRoom(roomId));
    }

    @PostMapping("/admin/rooms/{roomId}/seats")
    public Result<?> adminAddSeat(
            @PathVariable Long roomId,
            @RequestBody(required = false) CreateSeatRequest request,
            HttpSession session,
            HttpServletRequest httpRequest) {
        String adminAccountId = requireAdmin(session);
        requireCsrf(session, httpRequest);
        Boolean hasPower = request == null ? null : request.getHasPower();
        Boolean nearWindow = request == null ? null : request.getNearWindow();
        return Result.success(requireAdminService().addSeatToRoom(adminAccountId, roomId, hasPower, nearWindow));
    }

    @PutMapping("/admin/seats/{seatId}")
    public Result<?> adminUpdateSeat(
            @PathVariable Long seatId,
            @Valid @RequestBody UpdateSeatRequest request,
            HttpSession session,
            HttpServletRequest httpRequest) {
        String adminAccountId = requireAdmin(session);
        requireCsrf(session, httpRequest);
        return Result.success(requireAdminService().updateSeatForAdmin(
                adminAccountId, seatId, request.getStatus(), request.getHasPower(), request.getNearWindow()));
    }

    @DeleteMapping("/admin/seats/{seatId}")
    public Result<?> adminRemoveSeat(
            @PathVariable Long seatId,
            HttpSession session,
            HttpServletRequest httpRequest) {
        String adminAccountId = requireAdmin(session);
        requireCsrf(session, httpRequest);
        requireAdminService().removeSeatFromRoom(adminAccountId, seatId);
        return Result.success();
    }

    @GetMapping("/admin/rules")
    public Result<?> adminRules(HttpSession session) {
        requireAdmin(session);
        return Result.success(requireRuleService().getRuleConfig());
    }

    @PutMapping("/admin/rules")
    public Result<?> adminUpdateRules(
            @Valid @RequestBody UpdateRuleConfigRequest request,
            HttpSession session,
            HttpServletRequest httpRequest) {
        String adminAccountId = requireAdmin(session);
        requireCsrf(session, httpRequest);
        return Result.success(requireRuleService().updateRuleConfig(adminAccountId, request));
    }

    @GetMapping("/admin/credits")
    public Result<?> adminCredits(HttpSession session) {
        requireAdmin(session);
        return Result.success(requireRuleService().listCreditsForAdmin());
    }

    @PostMapping("/admin/credits/adjust")
    public Result<?> adminAdjustCredit(
            @Valid @RequestBody AdjustCreditRequest request,
            HttpSession session,
            HttpServletRequest httpRequest) {
        String adminAccountId = requireAdmin(session);
        requireCsrf(session, httpRequest);
        boolean liftBan = request.getLiftBan() != null && request.getLiftBan();
        return Result.success(requireRuleService().adjustCreditForAdmin(
                adminAccountId, request.getAccountId(), request.getTargetScore(), liftBan, request.getReason()));
    }

    @GetMapping("/admin/faults")
    public Result<?> adminFaults(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String severity,
            HttpSession session) {
        requireAdmin(session);
        return Result.success(requireAdminService().listFaultReportsForAdmin(status, severity));
    }

    @PostMapping("/admin/faults/{faultId}/start")
    public Result<?> adminStartFaultRepair(
            @PathVariable Long faultId,
            @RequestParam(defaultValue = "false") boolean lockSeat,
            HttpSession session,
            HttpServletRequest httpRequest) {
        String adminAccountId = requireAdmin(session);
        requireCsrf(session, httpRequest);
        return Result.success(requireAdminService().startFaultRepairForAdmin(adminAccountId, faultId, lockSeat));
    }

    @PostMapping("/admin/faults/{faultId}/resolve")
    public Result<?> adminResolveFault(
            @PathVariable Long faultId,
            @Valid @RequestBody(required = false) ResolveSeatFaultRequest request,
            HttpSession session,
            HttpServletRequest httpRequest) {
        String adminAccountId = requireAdmin(session);
        requireCsrf(session, httpRequest);
        String note = request == null ? null : request.getResolutionNote();
        boolean reopen = request == null || request.getReopenSeat() == null || request.getReopenSeat();
        return Result.success(requireAdminService().resolveFaultForAdmin(adminAccountId, faultId, note, reopen));
    }

    private BookingAdminService requireAdminService() {
        if (bookingAdminService == null) {
            throw new IllegalStateException("BookingAdminService is unavailable.");
        }
        return bookingAdminService;
    }

    private BookingRuleCreditService requireRuleService() {
        if (ruleCreditService == null) {
            throw new IllegalStateException("BookingRuleCreditService is unavailable.");
        }
        return ruleCreditService;
    }

    private String requireAccountId(HttpSession session) {
        // Each role has its own username primary key. The pair identifies an account;
        // the shared resolver also rejects a Session role/User-type mismatch.
        String accountId = SessionSecurity.owner(session);
        if (accountId == null) {
            throw BookingException.unauthorized("Please sign in to access room bookings.");
        }
        return accountId;
    }

    private String requireAdmin(HttpSession session) {
        String accountId = requireAccountId(session);
        if (!accountId.startsWith("admin:")) {
            throw BookingException.forbidden("Administrator permission is required.");
        }
        return accountId;
    }

    private void requireCsrf(HttpSession session, HttpServletRequest request) {
        String supplied = request == null ? null : request.getHeader("X-CSRF-Token");
        if (!SessionSecurity.validToken(session, supplied)) {
            throw BookingException.forbidden("Your session token expired. Refresh and try again.");
        }
    }
}
