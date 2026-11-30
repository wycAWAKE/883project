package com.example.springboot.controller;

import com.example.springboot.entity.Admin;
import com.example.springboot.entity.DormManager;
import com.example.springboot.entity.Student;
import com.example.springboot.security.SessionSecurity;
import com.example.springboot.service.BookingAdminService;
import com.example.springboot.service.BookingRuleCreditService;
import com.example.springboot.service.BookingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class BookingControllerTest {
    private BookingController controller;
    private BookingService service;
    private BookingAdminService adminService;
    private BookingRuleCreditService ruleCreditService;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        controller = new BookingController();
        service = mock(BookingService.class);
        adminService = mock(BookingAdminService.class);
        ruleCreditService = mock(BookingRuleCreditService.class);

        when(service.getDailyLimit()).thenReturn(4);
        when(service.getMaxActiveBookings()).thenReturn(10);
        when(service.getRulesSnapshot()).thenReturn(Collections.singletonMap("advanceDays", 30));
        when(ruleCreditService.getAccountCredit(any())).thenReturn(Collections.singletonMap("score", 100));

        ReflectionTestUtils.setField(controller, "bookingService", service);
        ReflectionTestUtils.setField(controller, "bookingAdminService", adminService);
        ReflectionTestUtils.setField(controller, "ruleCreditService", ruleCreditService);

        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();

        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new BookingExceptionHandler())
                .setValidator(validator)
                .build();
    }

    @Test
    void sameUsernameInDifferentRolesHasDifferentServerDerivedOwners() throws Exception {
        Student student = new Student();
        student.setUsername("shared");
        Admin admin = new Admin();
        admin.setUsername("shared");
        DormManager manager = new DormManager();
        manager.setUsername("shared");

        when(service.listMinePage(any(), any(), anyInt(), anyInt())).thenReturn(Collections.emptyMap());

        mvc.perform(get("/bookings/mine").session(session("stu", student))).andExpect(status().isOk());
        mvc.perform(get("/bookings/mine").session(session("admin", admin))).andExpect(status().isOk());
        mvc.perform(get("/bookings/mine").session(session("dormManager", manager))).andExpect(status().isOk());

        verify(service).listMinePage("stu:shared", null, 1, 10);
        verify(service).listMinePage("admin:shared", null, 1, 10);
        verify(service).listMinePage("dormManager:shared", null, 1, 10);
    }

    @Test
    void bookingAndCancellationIgnoreClientSuppliedOwnerWithValidCsrf() throws Exception {
        Student student = new Student();
        student.setUsername("shared");
        MockHttpSession session = session("stu", student);
        String csrf = SessionSecurity.token(session);

        when(service.create(eq("stu:shared"), eq(1L), eq(LocalDate.of(2026, 12, 1)), eq("09:00-10:00")))
                .thenReturn(Collections.singletonMap("bookingId", 42L));

        String payload = "{\"roomId\":1,\"date\":\"2026-12-01\",\"timeSlot\":\"09:00-10:00\","
                + "\"username\":\"another\",\"accountId\":\"admin:shared\"}";
        mvc.perform(post("/bookings")
                        .session(session)
                        .header("X-CSRF-Token", csrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"));

        mvc.perform(post("/bookings/42/cancel")
                        .session(session)
                        .header("X-CSRF-Token", csrf))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"));

        verify(service).create("stu:shared", 1L, LocalDate.of(2026, 12, 1), "09:00-10:00");
        verify(service).cancel("stu:shared", 42L);
    }

    @Test
    void seatBookingLifecycleWaitlistAndFaultEndpointsRequireCsrfAndPassOwner() throws Exception {
        Student student = new Student();
        student.setUsername("alice");
        MockHttpSession session = session("stu", student);
        String csrf = SessionSecurity.token(session);

        when(service.create("stu:alice", 1L, 8L, LocalDate.of(2026, 12, 1), "09:00-10:00"))
                .thenReturn(Collections.singletonMap("bookingId", 77L));

        mvc.perform(post("/bookings")
                        .session(session)
                        .header("X-CSRF-Token", csrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roomId\":1,\"seatId\":8,\"date\":\"2026-12-01\",\"timeSlot\":\"09:00-10:00\"}"))
                .andExpect(status().isOk());

        mvc.perform(post("/bookings/77/check-in").session(session).header("X-CSRF-Token", csrf))
                .andExpect(status().isOk());
        mvc.perform(post("/bookings/77/temp-leave").session(session).header("X-CSRF-Token", csrf))
                .andExpect(status().isOk());
        mvc.perform(post("/bookings/77/check-out").session(session).header("X-CSRF-Token", csrf))
                .andExpect(status().isOk());
        mvc.perform(post("/bookings/seats/8/report-fault")
                        .session(session)
                        .header("X-CSRF-Token", csrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Broken desk\",\"description\":\"Leg is loose\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/bookings/seats/9/report-fault")
                        .session(session)
                        .header("X-CSRF-Token", csrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"severity\":\"MINOR\",\"title\":\"Squeaky chair\",\"description\":\"Chair squeaks slightly\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/bookings/waitlist")
                        .session(session)
                        .header("X-CSRF-Token", csrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roomId\":1,\"date\":\"2026-12-01\",\"timeSlot\":\"09:00-10:00\"}"))
                .andExpect(status().isOk());
        mvc.perform(delete("/bookings/waitlist/5").session(session).header("X-CSRF-Token", csrf))
                .andExpect(status().isOk());
        when(service.clearMyHistory("stu:alice")).thenReturn(3);
        mvc.perform(post("/bookings/mine/clear-history").session(session).header("X-CSRF-Token", csrf))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.cleared").value(3));

        verify(service).create("stu:alice", 1L, 8L, LocalDate.of(2026, 12, 1), "09:00-10:00");
        verify(service).checkIn("stu:alice", 77L);
        verify(service).tempLeave("stu:alice", 77L);
        verify(service).checkOut("stu:alice", 77L);
        verify(service).reportSeatFault("stu:alice", 8L, "Broken desk", "Leg is loose");
        verify(service).reportSeatFault("stu:alice", 9L, "MINOR", "Squeaky chair", "Chair squeaks slightly");
        verify(service).joinWaitlist("stu:alice", 1L, LocalDate.of(2026, 12, 1), "09:00-10:00");
        verify(service).leaveWaitlist("stu:alice", 5L);
        verify(service).clearMyHistory("stu:alice");
    }

    @Test
    void missingOrMismatchedSessionIdentityCannotAccessBookings() throws Exception {
        Student student = new Student();
        student.setUsername("shared");

        mvc.perform(get("/bookings/mine").session(session("admin", student)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("401"));
        mvc.perform(get("/bookings/mine").session(new MockHttpSession()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("401"));
        mvc.perform(get("/bookings/mine"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("401"));

        verifyNoInteractions(service);
    }

    @Test
    void sessionEndpointReturnsRoleCreditAndCsrfToken() throws Exception {
        Student student = new Student();
        student.setUsername("alice");
        MockHttpSession session = session("stu", student);

        mvc.perform(get("/bookings/session").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andExpect(jsonPath("$.data.accountId").value("stu:alice"))
                .andExpect(jsonPath("$.data.role").value("stu"))
                .andExpect(jsonPath("$.data.csrfToken").isNotEmpty())
                .andExpect(jsonPath("$.data.credit.score").value(100));
    }

    @Test
    void writeEndpointsRequireValidCsrfToken() throws Exception {
        Student student = new Student();
        student.setUsername("alice");
        MockHttpSession session = session("stu", student);
        String validPayload = "{\"roomId\":1,\"date\":\"2026-12-01\",\"timeSlot\":\"09:00-10:00\"}";

        mvc.perform(post("/bookings")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validPayload))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("403"));

        mvc.perform(post("/bookings/1/cancel")
                        .session(session)
                        .header("X-CSRF-Token", "wrong-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("403"));

        verifyNoInteractions(service);
    }

    @Test
    void invalidDtoPayloadsReturn400WithFriendlyMessage() throws Exception {
        Student student = new Student();
        student.setUsername("alice");
        MockHttpSession session = session("stu", student);
        String csrf = SessionSecurity.token(session);

        mvc.perform(post("/bookings")
                        .session(session)
                        .header("X-CSRF-Token", csrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"date\":\"bad-date\",\"timeSlot\":\"09:00-10:00\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("400"));

        mvc.perform(post("/bookings")
                        .session(session)
                        .header("X-CSRF-Token", csrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roomId\":1,\"date\":\"2026-02-31\",\"timeSlot\":\"09:00-10:00\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("400"));

        verifyNoInteractions(service);
    }

    @Test
    void adminEndpointsRejectNonAdminRolesAndAllowAdminWithValidCsrf() throws Exception {
        Student student = new Student();
        student.setUsername("alice");
        DormManager manager = new DormManager();
        manager.setUsername("dorm1");
        Admin admin = new Admin();
        admin.setUsername("root");

        MockHttpSession stuSession = session("stu", student);
        MockHttpSession staffSession = session("dormManager", manager);
        MockHttpSession adminSession = session("admin", admin);
        String adminCsrf = SessionSecurity.token(adminSession);

        mvc.perform(get("/bookings/admin/analytics").session(stuSession)).andExpect(status().isForbidden());
        mvc.perform(get("/bookings/admin/bookings").session(stuSession)).andExpect(status().isForbidden());
        mvc.perform(get("/bookings/admin/rooms").session(staffSession)).andExpect(status().isForbidden());
        mvc.perform(get("/bookings/admin/rules").session(stuSession)).andExpect(status().isForbidden());
        mvc.perform(get("/bookings/admin/faults").session(stuSession)).andExpect(status().isForbidden());
        mvc.perform(post("/bookings/admin/faults/12/resolve")
                        .session(staffSession)
                        .header("X-CSRF-Token", SessionSecurity.token(staffSession))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reopenSeat\":true}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/bookings/admin/rooms")
                        .session(stuSession)
                        .header("X-CSRF-Token", SessionSecurity.token(stuSession))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roomCode\":\"LAB-1\",\"roomName\":\"Lab 1\",\"capacity\":10}"))
                .andExpect(status().isForbidden());

        Map<String, Object> createdRoom = new LinkedHashMap<>();
        createdRoom.put("roomId", 10L);
        createdRoom.put("roomCode", "LAB-1");
        when(adminService.createRoomWithSeats("admin:root", "LAB-1", "Lab 1", 10)).thenReturn(createdRoom);

        mvc.perform(get("/bookings/admin/analytics").session(adminSession)).andExpect(status().isOk());
        mvc.perform(post("/bookings/admin/rooms")
                        .session(adminSession)
                        .header("X-CSRF-Token", adminCsrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roomCode\":\"LAB-1\",\"roomName\":\"Lab 1\",\"capacity\":10}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.roomCode").value("LAB-1"));

        mvc.perform(put("/bookings/admin/rooms/10")
                        .session(adminSession)
                        .header("X-CSRF-Token", adminCsrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"active\":false}"))
                .andExpect(status().isOk());

        mvc.perform(post("/bookings/admin/rooms/10/seats")
                        .session(adminSession)
                        .header("X-CSRF-Token", adminCsrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"hasPower\":true,\"nearWindow\":true}"))
                .andExpect(status().isOk());

        mvc.perform(put("/bookings/admin/seats/3")
                        .session(adminSession)
                        .header("X-CSRF-Token", adminCsrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"MAINTENANCE\"}"))
                .andExpect(status().isOk());

        mvc.perform(delete("/bookings/admin/seats/3")
                        .session(adminSession)
                        .header("X-CSRF-Token", adminCsrf))
                .andExpect(status().isOk());

        mvc.perform(post("/bookings/admin/bookings/55/violation")
                        .session(adminSession)
                        .header("X-CSRF-Token", adminCsrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"No-show check\"}"))
                .andExpect(status().isOk());

        mvc.perform(post("/bookings/admin/credits/adjust")
                        .session(adminSession)
                        .header("X-CSRF-Token", adminCsrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountId\":\"stu:alice\",\"targetScore\":100,\"liftBan\":true,\"reason\":\"Appeal\"}"))
                .andExpect(status().isOk());

        mvc.perform(get("/bookings/admin/faults?status=OPEN&severity=CRITICAL")
                        .session(adminSession))
                .andExpect(status().isOk());

        mvc.perform(post("/bookings/admin/faults/12/start?lockSeat=true")
                        .session(adminSession)
                        .header("X-CSRF-Token", adminCsrf))
                .andExpect(status().isOk());

        mvc.perform(post("/bookings/admin/faults/12/resolve")
                        .session(adminSession)
                        .header("X-CSRF-Token", adminCsrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resolutionNote\":\"Fixed outlet\",\"reopenSeat\":true}"))
                .andExpect(status().isOk());

        verify(adminService).updateRoomAndSyncSeats("admin:root", 10L, null, null, false);
        verify(adminService).addSeatToRoom("admin:root", 10L, true, true);
        verify(adminService).updateSeatForAdmin("admin:root", 3L, "MAINTENANCE", null, null);
        verify(adminService).removeSeatFromRoom("admin:root", 3L);
        verify(service).adminMarkViolation("admin:root", 55L, "No-show check");
        verify(ruleCreditService).adjustCreditForAdmin("admin:root", "stu:alice", 100, true, "Appeal");
        verify(adminService).listFaultReportsForAdmin("OPEN", "CRITICAL");
        verify(adminService).startFaultRepairForAdmin("admin:root", 12L, true);
        verify(adminService).resolveFaultForAdmin("admin:root", 12L, "Fixed outlet", true);
    }

    private MockHttpSession session(String identity, Object user) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("Identity", identity);
        session.setAttribute("User", user);
        return session;
    }
}
