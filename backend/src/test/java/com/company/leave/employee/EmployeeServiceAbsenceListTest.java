package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.absence.AbsenceFixtures;
import com.company.leave.absence.domain.AbsenceStatus;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.absence.repository.LeaveOfAbsenceRepository;
import com.company.leave.absence.AbsenceStatusLookup;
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
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 사용자 관리 목록의 "휴직" 표시에 쓰는 값({@link EmployeeResponse#absence()}, {@link EmployeeService#search},
 * {@link EmployeeService#get}). 직원 상태는 DB 에서 재직·퇴사 둘뿐이고, 휴직 중 = 오늘(한국 날짜)이 확정(승인)된 휴직의
 * 시작일 ~ 종료일(양 끝 포함) 안이다. 퇴사자는 휴직 기록이 있어도 퇴사로 보인다.
 * <p>근거: docs/decisions/2026-11-17-leave-of-absence.md 결정 1·9. 사용자 엑셀의 상태 칸(EmployeeExcelService.statusLabel)과
 * 같은 판단({@link AbsenceStatusLookup})을 쓴다. 오늘은 2026-10-21({@link TestClock}).
 */
@DisplayName("사용자 목록의 휴직 표시")
class EmployeeServiceAbsenceListTest {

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
        UserPrincipal principal = UserPrincipal.from(employee(1L, EmployeeStatus.ACTIVE, Role.HR_ADMIN));
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }

    /** 다른 테스트에 로그인 상태가 남지 않게 지운다. */
    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    // 고친 버그: 오늘 확정된 휴직 기간 안인 직원도 목록에서 "재직"으로만 보였다. 그 기간이 응답에 실려야 화면이 "휴직"을 그린다.
    @Test
    @DisplayName("재직 중이고 오늘이 확정된 휴직 기간 안이면 그 기간이 실린다")
    void fillsAbsenceForActiveEmployeeOnApprovedAbsenceToday() {
        // given: 10-01 ~ 12-31 확정된 육아휴직
        Employee onAbsence = employee(10L, EmployeeStatus.ACTIVE, Role.EMPLOYEE);
        absences.add(AbsenceFixtures.approved(onAbsence, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31)));
        listReturns(onAbsence);

        // when: 사용자 목록 조회
        EmployeeResponse row = onlyRow();

        // then: 휴직 기간이 실린다(상태는 재직 그대로)
        assertThat(row.status()).isEqualTo(EmployeeStatus.ACTIVE);
        assertThat(row.absence()).isEqualTo(
                new EmployeeResponse.Absence(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31)));
    }

    // 양 끝이 기간에 든다: 오늘 시작·오늘 끝나는 휴직은 휴직 중이다(하루 차이로 틀리기 쉬운 경계).
    @Test
    @DisplayName("오늘 시작하거나 오늘 끝나는 확정된 휴직도 휴직 중이다")
    void includesAbsenceStartingOrEndingToday() {
        // given: 오늘 시작하는 휴직과 오늘 끝나는 휴직
        Employee startsToday = employee(10L, EmployeeStatus.ACTIVE, Role.EMPLOYEE);
        Employee endsToday = employee(11L, EmployeeStatus.ACTIVE, Role.EMPLOYEE);
        absences.add(AbsenceFixtures.approved(startsToday, TODAY, LocalDate.of(2026, 11, 30)));
        absences.add(AbsenceFixtures.approved(endsToday, LocalDate.of(2026, 9, 1), TODAY));
        listReturns(startsToday, endsToday);

        // when: 사용자 목록 조회
        List<EmployeeResponse> rows = rows();

        // then: 두 사람 모두 휴직 기간이 실린다
        assertThat(rows).allSatisfy(r -> assertThat(r.absence()).isNotNull());
    }

    // 어제 끝난 휴직(복직함)·내일 시작하는 휴직·결재 대기 휴직은 오늘 휴직 중이 아니다(결정 1).
    @Test
    @DisplayName("어제 끝났거나 내일 시작하거나 결재 대기인 휴직은 싣지 않는다")
    void leavesAbsenceEmptyWhenNotOnApprovedAbsenceToday() {
        // given: 어제 끝난 확정 휴직, 내일 시작하는 확정 휴직, 오늘을 덮는 결재 대기 휴직
        Employee returned = employee(10L, EmployeeStatus.ACTIVE, Role.EMPLOYEE);
        Employee startsTomorrow = employee(11L, EmployeeStatus.ACTIVE, Role.EMPLOYEE);
        Employee pending = employee(12L, EmployeeStatus.ACTIVE, Role.EMPLOYEE);
        absences.add(AbsenceFixtures.approved(returned, LocalDate.of(2026, 9, 1), TODAY.minusDays(1)));
        absences.add(AbsenceFixtures.approved(startsTomorrow, TODAY.plusDays(1), LocalDate.of(2026, 12, 31)));
        absences.add(AbsenceFixtures.absence(pending, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31),
                AbsenceStatus.PENDING));
        listReturns(returned, startsTomorrow, pending);

        // when: 사용자 목록 조회
        List<EmployeeResponse> rows = rows();

        // then: 셋 다 휴직 기간이 비어 있다(재직으로 보인다)
        assertThat(rows).allSatisfy(r -> assertThat(r.absence()).isNull());
    }

    // 결정 9: 퇴사자는 휴직 기록이 남아 있어도 퇴사로 보인다. 화면이 상태를 먼저 보더라도 응답부터 휴직이 아니어야 한다.
    @Test
    @DisplayName("퇴사자는 오늘을 덮는 확정된 휴직이 있어도 휴직 기간을 싣지 않는다")
    void leavesAbsenceEmptyForResignedEmployee() {
        // given: 퇴사 처리된 직원에게 오늘을 덮는 확정된 휴직 기록이 남아 있다
        Employee resigned = employee(10L, EmployeeStatus.RESIGNED, Role.EMPLOYEE);
        absences.add(AbsenceFixtures.approved(resigned, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31)));
        listReturns(resigned);

        // when: 사용자 목록 조회
        EmployeeResponse row = onlyRow();

        // then: 상태는 퇴사, 휴직 기간은 없다
        assertThat(row.status()).isEqualTo(EmployeeStatus.RESIGNED);
        assertThat(row.absence()).isNull();
    }

    // 목록 한 페이지(최대 1000명, 사용자 엑셀은 1만 명)에 사람마다 휴직을 묻지 않는다: 휴직 조회는 페이지당 한 번이다.
    @Test
    @DisplayName("휴직 조회는 목록 한 번에 한 번만 한다")
    void queriesAbsencesOncePerPage() {
        // given: 세 사람, 그중 한 사람만 휴직 중
        Employee first = employee(10L, EmployeeStatus.ACTIVE, Role.EMPLOYEE);
        Employee second = employee(11L, EmployeeStatus.ACTIVE, Role.EMPLOYEE);
        Employee third = employee(12L, EmployeeStatus.ACTIVE, Role.EMPLOYEE);
        absences.add(AbsenceFixtures.approved(second, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31)));
        listReturns(first, second, third);

        // when: 사용자 목록 조회
        List<EmployeeResponse> rows = rows();

        // then: 휴직 조회 한 번, 사람별 조회는 없다. 휴직 중인 사람에게만 기간이 붙는다
        verify(absenceRepository, times(1)).findApprovedSpansOn(TODAY);
        verify(absenceRepository, never()).findApprovedCovering(any(), any());
        assertThat(rows).extracting(r -> r.absence() != null).containsExactly(false, true, false);
    }

    // 수정 창 등에서 쓰는 단건 조회도 목록과 같은 값을 준다.
    @Test
    @DisplayName("단건 조회에도 오늘 들어 있는 확정된 휴직 기간이 실린다")
    void fillsAbsenceOnSingleRead() {
        // given: 오늘을 덮는 확정된 휴직
        Employee onAbsence = employee(10L, EmployeeStatus.ACTIVE, Role.EMPLOYEE);
        absences.add(AbsenceFixtures.approved(onAbsence, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31)));
        when(employees.findById(10L)).thenReturn(Optional.of(onAbsence));

        // when: 단건 조회
        EmployeeResponse response = service.get(10L);

        // then: 같은 휴직 기간
        assertThat(response.absence()).isEqualTo(
                new EmployeeResponse.Absence(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31)));
    }

    private void listReturns(Employee... people) {
        Page<Employee> page = new PageImpl<>(List.of(people), PageRequest.of(0, 15), people.length);
        when(employees.search(any(), any())).thenReturn(page);
    }

    private List<EmployeeResponse> rows() {
        return service.search(new EmployeeSearchCondition(null, null, null), PageRequest.of(0, 15)).getContent();
    }

    private EmployeeResponse onlyRow() {
        List<EmployeeResponse> rows = rows();
        assertThat(rows).hasSize(1);
        return rows.get(0);
    }

    private static Employee employee(Long id, EmployeeStatus status, Role role) {
        Employee e = Employee.builder().email("e" + id + "@company.com").passwordHash("h").name("직원" + id)
                .role(role).status(status).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
