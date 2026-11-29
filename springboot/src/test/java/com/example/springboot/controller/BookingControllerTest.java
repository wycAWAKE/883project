package com.example.springboot.controller;

import com.example.springboot.common.Result;
import com.example.springboot.entity.Admin;
import com.example.springboot.entity.DormManager;
import com.example.springboot.entity.Student;
import com.example.springboot.service.BookingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class BookingControllerTest {
    private BookingController controller;
    private BookingService service;

    @BeforeEach
    void setUp() {
        controller = new BookingController();
        service = mock(BookingService.class);
        ReflectionTestUtils.setField(controller, "bookingService", service);
    }

    @Test
    void sameUsernameInDifferentRolesHasDifferentServerDerivedOwners() {
        Student student = new Student();
        student.setUsername("shared");
        Admin admin = new Admin();
        admin.setUsername("shared");
        DormManager manager = new DormManager();
        manager.setUsername("shared");

        controller.mine(session("stu", student));
        controller.mine(session("admin", admin));
        controller.mine(session("dormManager", manager));

        verify(service).listMine("stu:shared");
        verify(service).listMine("admin:shared");
        verify(service).listMine("dormManager:shared");
    }

    @Test
    void bookingAndCancellationIgnoreClientSuppliedOwner() {
        Student student = new Student();
        student.setUsername("shared");
        MockHttpSession session = session("stu", student);
        Map<String, Object> request = new HashMap<>();
        request.put("roomId", 1L);
        request.put("date", "2026-12-01");
        request.put("timeSlot", "09:00-10:00");
        request.put("username", "another");
        request.put("accountId", "admin:shared");

        controller.create(request, session);
        controller.cancel(42L, session);

        verify(service).create("stu:shared", 1L, LocalDate.of(2026, 12, 1), "09:00-10:00");
        verify(service).cancel("stu:shared", 42L);
    }

    @Test
    void missingOrMismatchedSessionIdentityCannotAccessBookings() {
        Student student = new Student();
        student.setUsername("shared");
        Result<?> mismatch = controller.mine(session("admin", student));
        Result<?> missing = controller.mine(new MockHttpSession());
        Result<?> absent = controller.mine(null);

        assertEquals("-1", mismatch.getCode());
        assertEquals("-1", missing.getCode());
        assertEquals("-1", absent.getCode());
        verifyNoInteractions(service);
    }

    private MockHttpSession session(String identity, Object user) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("Identity", identity);
        session.setAttribute("User", user);
        return session;
    }
}
