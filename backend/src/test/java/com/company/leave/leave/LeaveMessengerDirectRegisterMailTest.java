package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.mailcc.MailCcService;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.mail.AccountMailProperties;
import com.company.leave.mail.LeaveMail;
import com.company.leave.notification.NotificationService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 직접 등록 표시가 휴가 메일까지 이어지는지: 휴가 행의 "직접 등록" 표시(V40 direct_registered)를 LeaveMessenger 가 메일 정보로 넘겨,
 * 뒤이은 메일의 사유 줄이 "등록 사유"가 되는지 본다. 문구를 고르는 규칙 자체는 LeaveMailTemplatesTest 가 본다.
 *
 * <p>규칙 출처: docs/policy/policy-overview.md "인사관리자 직접(강제) 등록"(직접 등록한 휴가는 모든 메일이 "등록 사유"),
 * docs/decisions/2026-11-27-final-recheck.md B-L6.
 */
@DisplayName("직접 등록 휴가 메일 연결")
class LeaveMessengerDirectRegisterMailTest {

    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final MailCcService mailCc = mock(MailCcService.class);
    private LeaveMessenger messenger;

    private final Employee applicant = employee(1L, "신청자", Role.EMPLOYEE);
    private final Employee hrAdmin = employee(3L, "인사", Role.HR_ADMIN);
    private final LeaveType annual = new LeaveType("ANNUAL", "연차", BigDecimal.ONE, true, false, true, "#000", 1);

    // 공통 준비: 참조로 고른 사람은 없음
    @BeforeEach
    void setUp() {
        messenger = new LeaveMessenger(mock(NotificationService.class), events,
                new AccountMailProperties("noreply@company.com", "http://localhost:5173"), mailCc,
                mock(LeaveRequestRepository.class));
        lenient().when(mailCc.recipientsFor(any(), any())).thenReturn(new MailCcService.Recipients(List.of(), true));
    }

    // 문구 규칙은 따로 테스트가 있지만, 휴가 행의 표시를 메일 정보로 넘기는 연결이 끊기면 직접 등록한 휴가도 "신청 사유"로 나간다.
    @Test
    @DisplayName("직접 등록한 휴가를 강제 취소하면 메일 사유 줄이 등록 사유다")
    void forceCancelMailOfDirectRegisteredLeaveUsesRegisterReason() {
        // given: 인사관리자가 직접 등록한 휴가와 직원이 신청한 휴가
        LeaveRequest registered = leave(7L, "구두 신청분 사후 등록");
        registered.markDirectRegistered();
        LeaveRequest submitted = leave(8L, "가족 여행");

        // when: 둘 다 인사관리자가 강제 취소
        messenger.forceCancelled(registered, hrAdmin, "중복 등록", null);
        messenger.forceCancelled(submitted, hrAdmin, "중복 등록", null);

        // then: 직접 등록한 휴가의 메일은 "등록 사유", 신청한 휴가의 메일은 "신청 사유"
        List<LeaveMail> mails = leaveMails();
        assertThat(mails).hasSize(2);
        assertThat(mails.get(0).text()).contains("등록 사유: 구두 신청분 사후 등록").doesNotContain("신청 사유");
        assertThat(mails.get(1).text()).contains("신청 사유: 가족 여행").doesNotContain("등록 사유");
    }

    // 발행된 이벤트 중 휴가 메일만 순서대로
    private List<LeaveMail> leaveMails() {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events, atLeast(0)).publishEvent(captor.capture());
        return captor.getAllValues().stream().filter(LeaveMail.class::isInstance).map(LeaveMail.class::cast).toList();
    }

    // 2026-11-10 연차 하루(신청 번호·사유)
    private LeaveRequest leave(Long id, String reason) {
        LocalDate day = LocalDate.of(2026, 11, 10);
        LeaveRequest r = new LeaveRequest(applicant, annual, day, day, BigDecimal.ONE, BigDecimal.ONE, 2026, reason);
        ReflectionTestUtils.setField(r, "id", id);
        return r;
    }

    private static Employee employee(Long id, String name, Role role) {
        Employee e = Employee.builder().email("e" + id + "@company.com").passwordHash("h").name(name).role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
