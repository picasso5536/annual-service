package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.absence.AbsenceFixtures;
import com.company.leave.absence.AbsenceStatusLookup;
import com.company.leave.absence.domain.AbsenceStatus;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.absence.repository.LeaveOfAbsenceRepository;
import com.company.leave.audit.AuditService;
import com.company.leave.auth.SessionTerminator;
import com.company.leave.auth.password.PasswordResetService;
import com.company.leave.auth.password.TemporaryPasswordGenerator;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.dto.EmployeeResponse;
import com.company.leave.employee.dto.EmployeeSearchCondition;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.TestClock;
import com.company.leave.license.LicenseService;
import com.company.leave.notification.NotificationService;
import com.company.leave.position.PositionRepository;
import com.company.leave.security.UserPrincipal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 사용자 검색({@link EmployeeService#search})이 화면 상태 "휴직"을 다루는 방식. 검색어가 있으면 오늘 휴직 중인 사람을 검색 전에
 * 한 번 읽어 검색 조건({@link EmployeeSearchCondition#onAbsenceIds()})에 넘기고, 같은 결과로 각 줄의 휴직 기간을 채운다.
 * 저장소는 이 집합으로 검색어 "휴직"(휴직 중인 재직자)과 "재직"(휴직 중이 아닌 재직자)을 가른다(EmployeeRepositoryImpl).
 * 리포트 › 연차현황표·포상 지급의 직원 고르기 표는 검색어 없이 같은 목록(1000명)을 받아 화면에서 상태를 그린다.
 * <p>근거: docs/decisions/2026-11-17-leave-of-absence.md 결정 1·9(휴직 = 재직 중 오늘이 확정된 휴직 기간 안, 결재 대기는 재직,
 * 퇴사자는 퇴사). 오늘은 2026-10-21({@link TestClock}).
 */
@DisplayName("사용자 검색의 휴직 상태")
class EmployeeServiceAbsenceSearchTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 10, 21);

    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final DepartmentRepository departments = mock(DepartmentRepository.class);
    private final List<LeaveOfAbsence> absences = new ArrayList<>();
    private LeaveOfAbsenceRepository absenceRepository;
    private EmployeeService service;

    /** 인사관리자로 로그인한 상태(조회 범위 제한 없음)에서, 메모리 휴직 기록을 읽는 조회로 서비스를 만든다. */
    @BeforeEach
    void setUp() {
        absenceRepository = AbsenceFixtures.repository(absences);
        service = new EmployeeService(employees, departments, new BCryptPasswordEncoder(4),
                mock(ApplicationEventPublisher.class), mock(LicenseService.class), mock(SessionTerminator.class),
                new TemporaryPasswordGenerator(), mock(PasswordResetService.class),
                new TeamLeadAssigner(mock(AuditService.class), mock(NotificationService.class), employees, departments),
                mock(PositionRepository.class), TestClock.CLOCK, new AbsenceStatusLookup(absenceRepository, TestClock.CLOCK));
        UserPrincipal principal = UserPrincipal.from(employee(1L, EmployeeStatus.ACTIVE));
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }

    /** 다른 테스트에 로그인 상태가 남지 않게 지운다. */
    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    // 고친 버그: 검색어 "휴직"으로 휴직자가 걸리지 않고 "재직"으로 걸렸다. 저장소가 가를 수 있게 확정 휴직자만 조건에 실려야 한다.
    @Test
    @DisplayName("검색어가 있으면 오늘 확정된 휴직 기간 안인 직원만 검색 조건의 휴직자로 넘긴다")
    void passesOnlyApprovedAbsenceTodayToSearchCondition() {
        // given: 확정 휴직 중인 직원, 오늘을 덮는 결재 대기 휴직만 있는 직원, 어제 복직한 직원
        Employee onAbsence = employee(10L, EmployeeStatus.ACTIVE);
        Employee pending = employee(11L, EmployeeStatus.ACTIVE);
        Employee returned = employee(12L, EmployeeStatus.ACTIVE);
        absences.add(AbsenceFixtures.approved(onAbsence, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31)));
        absences.add(AbsenceFixtures.absence(pending, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31),
                AbsenceStatus.PENDING));
        absences.add(AbsenceFixtures.approved(returned, LocalDate.of(2026, 9, 1), TODAY.minusDays(1)));
        listReturns(onAbsence);

        // when: 검색어 "휴직"으로 사용자 목록 조회
        EmployeeSearchCondition sent = searchAndCapture("휴직");

        // then: 저장소에 넘긴 휴직자는 확정 휴직 중인 직원 한 명뿐이다(결재 대기·복직은 재직)
        assertThat(sent.onAbsenceIds()).containsExactly(10L);
    }

    // 검색어가 있어도 휴직 조회는 한 번이다: 검색 조건과 각 줄의 휴직 기간을 같은 결과로 채운다(사람마다 묻지 않음).
    @Test
    @DisplayName("검색어가 있어도 휴직 조회는 한 번이고 찾은 줄에 휴직 기간이 실린다")
    void queriesAbsencesOnceWithKeywordAndFillsRows() {
        // given: 저장소가 "휴직"으로 휴직 중인 직원 한 명을 찾았다
        Employee onAbsence = employee(10L, EmployeeStatus.ACTIVE);
        absences.add(AbsenceFixtures.approved(onAbsence, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31)));
        listReturns(onAbsence);

        // when: 검색어 "휴직"으로 사용자 목록 조회
        List<EmployeeResponse> rows = service.search(new EmployeeSearchCondition("휴직", null, null),
                PageRequest.of(0, 15)).getContent();

        // then: 휴직 조회 한 번, 사람별 조회 없음, 그 줄에 휴직 기간이 실린다
        verify(absenceRepository, times(1)).findApprovedSpansOn(TODAY);
        verify(absenceRepository, never()).findApprovedCovering(any(), any());
        assertThat(rows).singleElement().satisfies(r -> assertThat(r.absence()).isEqualTo(
                new EmployeeResponse.Absence(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31))));
    }

    // 검색어가 없으면 상태로 가를 일이 없어 조건에 휴직자를 싣지 않는다(검색 결과가 비면 휴직 조회도 하지 않는다).
    @Test
    @DisplayName("검색어가 없으면 검색 조건에 휴직자를 싣지 않는다")
    void leavesOnAbsenceEmptyWithoutKeyword() {
        // given: 확정 휴직 중인 직원이 있지만 목록 결과는 비어 있다
        Employee onAbsence = employee(10L, EmployeeStatus.ACTIVE);
        absences.add(AbsenceFixtures.approved(onAbsence, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31)));
        listReturns();

        // when: 검색어 없이 사용자 목록 조회
        EmployeeSearchCondition sent = searchAndCapture(null);

        // then: 조건에 휴직자 없음, 휴직 조회도 하지 않음
        assertThat(sent.onAbsenceIds()).isNull();
        verify(absenceRepository, never()).findApprovedSpansOn(any());
    }

    // 리포트 › 연차현황표의 직원 고르기 표는 이 목록(검색어 없이 1000명)으로 상태를 그린다: 휴직자만 기간이 있고,
    // 결재 대기 휴직은 재직, 퇴사자는 오늘을 덮는 휴직 기록이 남아 있어도 퇴사(기간 없음)여야 한다.
    @Test
    @DisplayName("직원 고르기 표가 받는 목록에서 휴직자만 휴직 기간이 있고 결재 대기는 재직, 퇴사자는 퇴사다")
    void pickerListMarksOnlyApprovedAbsenceOfActiveEmployee() {
        // given: 확정 휴직 중인 재직자, 결재 대기 휴직만 있는 재직자, 오늘을 덮는 확정 휴직 기록이 남은 퇴사자
        Employee onAbsence = employee(10L, EmployeeStatus.ACTIVE);
        Employee pending = employee(11L, EmployeeStatus.ACTIVE);
        Employee resigned = employee(12L, EmployeeStatus.RESIGNED);
        absences.add(AbsenceFixtures.approved(onAbsence, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31)));
        absences.add(AbsenceFixtures.absence(pending, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31),
                AbsenceStatus.PENDING));
        absences.add(AbsenceFixtures.approved(resigned, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31)));
        listReturns(onAbsence, pending, resigned);

        // when: 고르기 표와 같은 요청(검색어 없이 한 번에 1000명)
        List<EmployeeResponse> rows = service.search(new EmployeeSearchCondition(null, null, null),
                PageRequest.of(0, 1000)).getContent();

        // then: 휴직 기간은 확정 휴직 중인 재직자에게만, 퇴사자는 상태 퇴사 그대로
        assertThat(rows).extracting(EmployeeResponse::id, r -> r.absence() != null, EmployeeResponse::status)
                .containsExactly(
                        tuple(10L, true, EmployeeStatus.ACTIVE),
                        tuple(11L, false, EmployeeStatus.ACTIVE),
                        tuple(12L, false, EmployeeStatus.RESIGNED));
    }

    private EmployeeSearchCondition searchAndCapture(String keyword) {
        service.search(new EmployeeSearchCondition(keyword, null, null), PageRequest.of(0, 15));
        ArgumentCaptor<EmployeeSearchCondition> captor = ArgumentCaptor.forClass(EmployeeSearchCondition.class);
        verify(employees).search(captor.capture(), any());
        return captor.getValue();
    }

    private void listReturns(Employee... people) {
        Page<Employee> page = new PageImpl<>(List.of(people), PageRequest.of(0, 15), people.length);
        when(employees.search(any(), any())).thenReturn(page);
    }

    private static Employee employee(Long id, EmployeeStatus status) {
        Employee e = Employee.builder().email("e" + id + "@company.com").passwordHash("h").name("직원" + id)
                .role(id == 1L ? Role.HR_ADMIN : Role.EMPLOYEE).status(status).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
