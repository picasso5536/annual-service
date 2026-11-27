package com.company.leave.absence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.absence.domain.AbsenceCategory;
import com.company.leave.absence.domain.AbsenceKind;
import com.company.leave.absence.domain.AbsenceMaxUnit;
import com.company.leave.absence.domain.AbsenceStatus;
import com.company.leave.absence.domain.AbsenceType;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.absence.dto.AbsenceDtos;
import com.company.leave.absence.repository.AbsenceTypeRepository;
import com.company.leave.absence.repository.LeaveOfAbsenceRepository;
import com.company.leave.audit.AuditRequestLine;
import com.company.leave.audit.AuditService;
import com.company.leave.auth.SessionTerminator;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.leave.ApprovalRouting;
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.leave.LeaveRequestService.AbsenceConflicts;
import com.company.leave.leave.LeaveRequestService.AutoApprovalKind;
import com.company.leave.leave.LeaveRequestService.AutoApprovalScope;
import com.company.leave.leave.LeaveRequestService.PendingOutcome;
import com.company.leave.leave.LeaveRequestService.PendingResult;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.TestClock;
import com.company.leave.leave.repository.LeaveRequestRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 휴직 신청·결재·직접 등록·기간 변경(조기 복직·연장)·취소 규칙.
 * <ul>
 *   <li>최대 기간은 한 번 신청의 상한이다: 일 N 이면 달력일 N일, 개월 N 이면 시작일부터 N개월(결정 2)</li>
 *   <li>최대 기간을 비운 종류는 한 번에 10년(시작일부터 120개월)까지, 종류와 상관없이(지워진 종류도) 한 건도 10년까지:
 *       신청·등록·연장·모든 미리보기에서 계산 전에 막는다(2026-11-19 점검 H, 2026-11-20 사용자 결정(점검 L1): 모두 10년)</li>
 *   <li>시작일은 오늘부터 10년 안: 사원 신청·직접 등록·새 신청 미리보기 모두(2026-11-20 사용자 결정(점검 L1). 하루짜리 결재
 *       대기 휴직을 9999년까지 끝없이 신청해 결재자에게 알림·메일을 보내던 것)</li>
 *   <li>휴직 날짜는 9999-12-31 까지: 아주 먼 날짜로 상한 계산이 넘쳐 500 이 나지 않게 한다(2026-11-20 점검 L1)</li>
 *   <li>승인 때 기간 규칙(입사일·지금 종류의 최대 기간·한 건 상한)을 다시 보되 늦은 승인은 된다(2026-11-19 점검)</li>
 *   <li>사원은 오늘부터, 인사관리자 직접 등록은 지난 날짜도 된다. 둘 다 입사일 전은 안 된다(결정 3·4)</li>
 *   <li>사유는 종류가 "사유 필수"일 때만 필수, 공백만 있으면 없는 것으로 본다(결정 3)</li>
 *   <li>한 사람의 결재 대기·확정 휴직끼리 겹칠 수 없다. 맞닿는 것과 반려·철회·취소된 휴직은 된다(결정 6)</li>
 *   <li>결재는 연차와 똑같다: 결재 팀장·인사관리자가 결재하고, 부서 자동 승인을 따른다(결정 3, {@link ApprovalRouting})</li>
 *   <li>기간 변경은 인사관리자만, 확정된 휴직만. 연장은 횟수 제한 없이 되지만 지금 종류의 최대 기간을 넘을 수 없고(종류가
 *       지워졌으면 한 건 10년만 본다) 다른 휴직과 겹칠 수 없다. 취소는 사유 필수(결정 5, 2026-11-19 사용자 결정)</li>
 *   <li>결재자에게 보이는 같은 해 같은 종류 합계: 최대 기간이 "일"인 종류만, 이 휴직·반려·철회·취소 제외, 시작일이 속한 해
 *       안의 날만(가족돌봄휴직 연 90일, 2026-11-19 사용자 결정)</li>
 *   <li>휴직 목록은 휴가 목록과 같은 범위: 인사관리자는 전 직원, 팀장은 맡은 직원만, 맡은 부서가 없으면 빈 목록
 *       (2026-11-17 사용자 요청, LeaveRequestService.search 와 같은 판단)</li>
 *   <li>휴직 목록은 마지막으로 바뀐 때 최신순, 같으면 번호 큰 순이다(휴가 목록과 같다, 2026-11-27 사용자 요청)</li>
 *   <li>이벤트 로그: 확정 휴직 취소는 "강제 취소" 한 줄, 본인 결재는 "자가 승인" 한 줄만 남기고 같은 요청의 일반 줄은 뺀다.
 *       그 줄이 실제로 저장됐을 때만 뺀다(2026-11-27 사용자 요청, 최종 점검 S-L1)</li>
 *   <li>퇴사한 직원의 확정 휴직은 기간 변경·취소를 막는다(2026-11-19 4단계)</li>
 *   <li>오늘을 덮는 휴직이 확정되면(등록·승인·연장) 그 직원의 로그인을 끊는다. 앞날 휴직은 끊지 않는다(결정 7)</li>
 *   <li>확정되면 새로 확정된 날(확정이면 전체, 연장이면 늘어난 날만)과 겹치는 휴가를 처리하고, 조기 복직·취소는 처리하지
 *       않는다. 미리보기는 같은 범위·같은 권한이다(결정 7, 처리 규칙 자체는 LeaveRequestServiceAbsenceConflictTest)</li>
 *   <li>팀 설정에서 신청 자동 승인을 켜면 그 스위치로 결재가 가는 결재 대기 휴직만 승인한다(결정 3, 2026-11-19)</li>
 * </ul>
 * 근거: docs/decisions/2026-11-17-leave-of-absence.md.
 * <p>고정 오늘은 2026-10-21({@link TestClock}). 조직: 회사(최상위, 팀장 공석) ⊃ 개발팀(개발팀장) · 영업팀(영업팀장).
 * 직원: 개발팀원(2020-03-02 입사), 인사관리자(회사 소속). 결재 경로는 실제 {@link ApprovalRouting} 이 정한다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("휴직 신청·결재")
class LeaveOfAbsenceServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 10, 21);
    private static final LocalDate JAN_4 = LocalDate.of(2027, 1, 4);

    @Mock private LeaveOfAbsenceRepository repository;
    @Mock private AbsenceTypeRepository typeRepository;
    @Mock private EmployeeService employeeService;
    @Mock private LeaveRequestRepository requestRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private AbsenceMessenger messenger;
    @Mock private AuditService auditService;
    @Mock private SessionTerminator sessionTerminator;
    @Mock private LeaveRequestService leaveRequestService;

    private LeaveOfAbsenceService service;

    private final Map<Long, Employee> employees = new HashMap<>();
    private final Map<Long, LeaveOfAbsence> absences = new HashMap<>();

    private Department company;
    private Department devTeam;
    private Employee devLead;
    private Employee devMember;
    private Employee salesLead;
    private Employee hrAdmin;

    private AbsenceType childcare;
    private AbsenceType workInjury;
    private AbsenceType familyCare;
    private AbsenceType contractual;

    // 공통 준비: 위 조직도와 직원, 기본 휴직 종류 네 가지, 메모리에 두는 휴직 기록(저장 때 id, 겹침 조회는 실제 규칙대로)
    @BeforeEach
    void setUp() {
        service = new LeaveOfAbsenceService(repository, typeRepository, employeeService, requestRepository,
                new ApprovalRouting(employeeService, departmentRepository), messenger, auditService, sessionTerminator,
                TestClock.CLOCK, leaveRequestService);

        company = department(1L, "회사", null);
        devTeam = department(2L, "개발팀", company);
        Department salesTeam = department(3L, "영업팀", company);
        devLead = employee(10L, devTeam, Role.TEAM_LEAD);
        devMember = employee(11L, devTeam, Role.EMPLOYEE);
        salesLead = employee(20L, salesTeam, Role.TEAM_LEAD);
        hrAdmin = employee(30L, company, Role.HR_ADMIN);
        devTeam.assignLead(devLead);
        salesTeam.assignLead(salesLead);

        lenient().when(departmentRepository.findByLeadId(anyLong())).thenReturn(List.of());
        lenient().when(departmentRepository.findByLeadId(10L)).thenReturn(List.of(devTeam));
        lenient().when(departmentRepository.findByLeadId(20L)).thenReturn(List.of(salesTeam));
        lenient().when(departmentRepository.findSubtreeIds(2L)).thenReturn(List.of(2L));
        lenient().when(departmentRepository.findSubtreeIds(3L)).thenReturn(List.of(3L));
        lenient().when(employeeService.getEntity(anyLong())).thenAnswer(inv -> employees.get(inv.<Long>getArgument(0)));
        lenient().when(employeeService.activeAdminIds()).thenReturn(List.of(30L));
        lenient().when(employeeService.employeeIdsInDepartments(any())).thenAnswer(inv -> {
            Collection<Long> deptIds = inv.getArgument(0);
            return employees.values().stream().filter(e -> e.belongsToAny(deptIds)).map(Employee::getId)
                    .collect(Collectors.toSet());
        });

        childcare = type(1L, "육아휴직", AbsenceCategory.STATUTORY, true, 18, AbsenceMaxUnit.MONTHS, false);
        workInjury = type(2L, "업무상 재해 휴직", AbsenceCategory.STATUTORY, true, null, null, false);
        familyCare = type(3L, "가족돌봄휴직", AbsenceCategory.STATUTORY, false, 90, AbsenceMaxUnit.DAYS, false);
        contractual = type(4L, "약정 휴직", AbsenceCategory.CONTRACTUAL, false, null, null, true);

        lenient().when(repository.save(any(LeaveOfAbsence.class))).thenAnswer(inv -> {
            LeaveOfAbsence a = inv.getArgument(0);
            long id = 100L + absences.size();
            ReflectionTestUtils.setField(a, "id", id);
            absences.put(id, a);
            return a;
        });
        lenient().when(repository.findById(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(absences.get(inv.<Long>getArgument(0))));
        lenient().when(repository.findCurrentStatus(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(absences.get(inv.<Long>getArgument(0))).map(LeaveOfAbsence::getStatus));
        lenient().when(repository.findByStatusOrderByCreatedAtDescIdDesc(any())).thenAnswer(inv ->
                absences.values().stream().filter(a -> a.getStatus() == inv.getArgument(0)).toList());
        lenient().when(repository.findByStatusAndEmployeeIdInOrderByCreatedAtDescIdDesc(any(), anyCollection()))
                .thenAnswer(inv -> {
                    Collection<Long> ids = inv.getArgument(1);
                    return absences.values().stream()
                            .filter(a -> a.getStatus() == inv.getArgument(0) && ids.contains(a.getEmployee().getId()))
                            .toList();
                });
        lenient().when(repository.findOverlapping(anyLong(), anyCollection(), any(), any())).thenAnswer(inv -> {
            Long employeeId = inv.getArgument(0);
            Collection<AbsenceStatus> statuses = inv.getArgument(1);
            LocalDate start = inv.getArgument(2);
            LocalDate end = inv.getArgument(3);
            return absences.values().stream()
                    .filter(a -> a.getEmployee().getId().equals(employeeId) && statuses.contains(a.getStatus())
                            && a.overlaps(start, end))
                    .toList();
        });
    }

    @Nested
    @DisplayName("최대 기간")
    class MaxPeriod {

        // 개월 상한은 "시작일부터 N개월": N개월 뒤 같은 날의 전날까지다. 하루 더 가면 막아야 한다.
        @Test
        @DisplayName("육아휴직 18개월은 2027-01-15 시작이면 2028-07-14 까지 되고 2028-07-15 는 막힌다")
        void monthsLimitEndsDayBeforeSameDayAfterNMonths() {
            // given: 2027-01-15 시작
            LocalDate start = LocalDate.of(2027, 1, 15);

            // when: 마지막 날 2028-07-14 로 신청
            AbsenceDtos.Absence ok = service.apply(devMember.getId(), form(childcare, start, LocalDate.of(2028, 7, 14)));

            // then: 접수(결재 대기)
            assertThat(ok.status()).isEqualTo(AbsenceStatus.PENDING);
            // when & then: 하루 더(2028-07-15)는 최대 기간 초과, 안내에 종류 이름과 상한이 들어간다
            assertThatThrownBy(() -> service.apply(salesLead.getId(),
                    form(childcare, start, LocalDate.of(2028, 7, 15))))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("육아휴직은 한 번에 최대 18개월까지")
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_MAX_PERIOD_EXCEEDED);
        }

        // 일 상한은 시작일을 포함한 달력일 수다. 90일째까지 되고 91일째부터 막힌다(하루 어긋나기 쉬운 경계).
        @Test
        @DisplayName("가족돌봄휴직 90일은 90일째까지 되고 91일째는 막힌다")
        void daysLimitCountsCalendarDaysIncludingStart() {
            // when: 시작일 포함 90일(시작일 + 89일)
            AbsenceDtos.Absence ok = service.apply(devMember.getId(), form(familyCare, JAN_4, JAN_4.plusDays(89)));

            // then: 접수, 달력일 90일
            assertThat(ok.days()).isEqualTo(90);
            // when & then: 다른 사람이 91일(시작일 + 90일)은 최대 기간 초과
            assertThatThrownBy(() -> service.apply(salesLead.getId(), form(familyCare, JAN_4, JAN_4.plusDays(90))))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_MAX_PERIOD_EXCEEDED);
        }

        // 2026-11-20 사용자 결정: 최대 기간을 비운 종류(업무상 재해)는 한 번에 10년(시작일부터 120개월)까지다. 마지막 날까지는
        // 되고 하루 더는 종류 이름과 "정하지 않아 10년"이 든 안내로 막아야 한다. 한 건 절대 상한(10년)도 같은 날에 걸리지만
        // 종류 상한을 먼저 봐서 종류 이름과 마지막 날이 든 안내가 나간다.
        @Test
        @DisplayName("최대 기간을 비운 종류는 10년째 마지막 날까지 되고 하루 더는 막힌다")
        void noMaxTypeDefaultsToTenYears() {
            // given: 2027-01-04 시작이면 10년 마지막 날은 2037-01-03
            LocalDate lastDay = date(2037, 1, 3);

            // when: 업무상 재해 휴직(최대 기간 없음) 2027-01-04 ~ 2037-01-03 신청
            AbsenceDtos.Absence ok = service.apply(devMember.getId(), form(workInjury, JAN_4, lastDay));

            // then: 접수
            assertThat(ok.status()).isEqualTo(AbsenceStatus.PENDING);
            // when & then: 다른 사람이 하루 더(2037-01-04)는 막힘, 기본 10년 안내와 마지막 날
            assertThatThrownBy(() -> service.apply(salesLead.getId(), form(workInjury, JAN_4, lastDay.plusDays(1))))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage("업무상 재해 휴직은 최대 기간을 정하지 않아 한 번에 최대 10년까지 신청할 수 있습니다"
                            + "(2027-01-04에 시작하면 2037-01-03까지).")
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_MAX_PERIOD_EXCEEDED);
        }

        // 2026-11-20 사용자 결정(점검 L1): 모두 10년. 종류에 정할 수 있는 최대(개월 120·일 3650)와 한 건 절대 상한(10년)이
        // 경계에서 어긋나면(절대 상한이 하루 짧으면) 정한 값을 못 쓴다. 120개월은 2037-01-03, 3650일은 2036-12-31 까지다.
        @Test
        @DisplayName("최대 기간 120개월·3650일인 종류는 그 마지막 날까지 되고 하루 더는 막힌다")
        void tenYearTypesAcceptedAtBoundary() {
            // given: 120개월(10년)·3650일 종류
            AbsenceType months = type(5L, "장기 휴직(개월)", AbsenceCategory.CONTRACTUAL, false, 120,
                    AbsenceMaxUnit.MONTHS, false);
            AbsenceType days = type(6L, "장기 휴직(일)", AbsenceCategory.CONTRACTUAL, false, 3650,
                    AbsenceMaxUnit.DAYS, false);

            // when: 각 종류의 마지막 날로 신청(다른 사람)
            AbsenceDtos.Absence byMonths = service.apply(devMember.getId(), form(months, JAN_4, date(2037, 1, 3)));
            AbsenceDtos.Absence byDays = service.apply(salesLead.getId(), form(days, JAN_4, JAN_4.plusDays(3649)));

            // then: 둘 다 접수, 3650일째는 2036-12-31(윤일 세 번이라 10년보다 사흘 짧다)
            assertThat(byMonths.status()).isEqualTo(AbsenceStatus.PENDING);
            assertThat(byDays.endDate()).isEqualTo(date(2036, 12, 31));
            // when & then: 120개월 종류로 하루 더(2037-01-04)는 종류 상한 안내로 막힘
            assertThatThrownBy(() -> service.apply(devLead.getId(), form(months, JAN_4, date(2037, 1, 4))))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("장기 휴직(개월)은(는) 한 번에 최대 120개월까지")
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_MAX_PERIOD_EXCEEDED);
        }

        // 점검 H(2026-11-19), 2026-11-20 사용자 결정(점검 L1): 종류가 지워지면 따를 최대 기간이 없지만 한 건 10년은 넘을 수
        // 없다. 상한이 없으면 9999년 종료일이 통과해 연차 계산이 연도마다 돌았다.
        @Test
        @DisplayName("종류가 지워진 휴직도 10년을 넘겨 연장할 수 없다")
        void deletedTypeExtensionStopsAtTenYears() {
            // given: 종류가 지워진 2027-01-04 ~ 01-31 확정 휴직
            LeaveOfAbsence deletedType = existing(hrAdmin, familyCare, JAN_4, date(2027, 1, 31), AbsenceStatus.APPROVED);
            ReflectionTestUtils.setField(deletedType, "type", null);

            // when & then: 10년 뒤 다음 날(2037-01-04), 9999-12-31 은 막힘
            assertThatThrownBy(() -> changeEnd(hrAdmin, deletedType, date(2037, 1, 4)))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage(LeaveOfAbsenceService.MAX_SPAN_MESSAGE);
            assertThatThrownBy(() -> changeEnd(hrAdmin, deletedType, date(9999, 12, 31)))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_MAX_PERIOD_EXCEEDED);
            // when: 10년 마지막 날(2037-01-03)로 연장
            AbsenceDtos.Absence res = changeEnd(hrAdmin, deletedType, date(2037, 1, 3));

            // then: 연장됨
            assertThat(res.endDate()).isEqualTo(date(2037, 1, 3));
        }

        // 2026-11-20 점검 L1: +999999995년 시작일은 상한 계산(plusMonths)이 넘쳐 DateTimeException 으로 500 이었다. 9999년을
        // 넘는 날짜는 계산 전에 한글 안내로 막는다(신청과 미리보기 모두).
        @Test
        @DisplayName("9999년을 넘는 날짜는 신청과 미리보기에서 날짜 안내로 막는다")
        void rejectsYearsBeyond9999() {
            // given: 아주 먼 시작일과 10000년 1월 1일
            LocalDate farStart = LocalDate.parse("+999999995-01-01");
            LocalDate year10000 = date(10000, 1, 1);

            // when & then: 사원 신청 +999999995-01-01 ~ 01-02
            assertThatThrownBy(() -> service.apply(devMember.getId(), form(workInjury, farStart, farStart.plusDays(1))))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage(LeaveOfAbsenceService.MAX_DATE_MESSAGE)
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_INVALID_PERIOD);
            // when & then: 본인 미리보기도 같은 안내
            assertThatThrownBy(() -> service.myImpact(devMember.getId(), farStart, farStart.plusDays(1), null))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage(LeaveOfAbsenceService.MAX_DATE_MESSAGE);
            // when & then: 9999-12-31 ~ 10000-01-01 도 막힘
            assertThatThrownBy(() -> service.apply(devMember.getId(),
                    form(workInjury, date(9999, 12, 31), year10000)))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_INVALID_PERIOD);
            // then: 휴가 계산은 하지 않았다
            verify(leaveRequestService, never()).planAbsenceConflicts(any(), any(), any());
        }

        // N개월 뒤 달에 같은 날이 없으면(1월 31일 + 1개월) 그 달 말일까지다(민법 제160조 제3항). 2월 27일에서 끊기면 하루를 잃는다.
        @Test
        @DisplayName("1월 31일에 시작한 1개월은 2월 말일까지다")
        void monthsLimitEndsAtMonthEndWhenNoSameDay() {
            // when & then: 2027-01-31 + 1개월 → 2027-02-28, 2027-03-15 + 1개월 → 2027-04-14
            assertThat(LeaveOfAbsenceService.maxEndOf(1, AbsenceMaxUnit.MONTHS, LocalDate.of(2027, 1, 31)))
                    .isEqualTo(LocalDate.of(2027, 2, 28));
            assertThat(LeaveOfAbsenceService.maxEndOf(1, AbsenceMaxUnit.MONTHS, LocalDate.of(2027, 3, 15)))
                    .isEqualTo(LocalDate.of(2027, 4, 14));
        }
    }

    @Nested
    @DisplayName("기간과 사유")
    class PeriodAndReason {

        // 종료일이 시작일보다 앞이면 DB 제약(chk_leave_of_absences_dates) 전에 한글 안내로 막아야 한다.
        @Test
        @DisplayName("종료일이 시작일보다 앞이면 막는다")
        void rejectsEndBeforeStart() {
            // when & then: 01-04 시작, 01-03 종료
            assertThatThrownBy(() -> service.apply(devMember.getId(), form(childcare, JAN_4, JAN_4.minusDays(1))))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_INVALID_PERIOD);
        }

        // 사원은 오늘부터 신청한다. 지난 날짜는 인사관리자 직접 등록으로만 넣는다(결정 3·4).
        @Test
        @DisplayName("사원은 어제부터 신청할 수 없지만 인사관리자는 어제부터 등록할 수 있다")
        void employeeCannotStartYesterdayButHrCanRegister() {
            // given: 어제 2026-10-20
            LocalDate yesterday = TODAY.minusDays(1);

            // when & then: 사원 신청은 막힘
            assertThatThrownBy(() -> service.apply(devMember.getId(), form(childcare, yesterday, JAN_4)))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("오늘부터");
            // when: 인사관리자 직접 등록
            AbsenceDtos.Absence registered = service.register(hrAdmin.getId(),
                    new AbsenceDtos.Register(devMember.getId(), childcare.getId(), yesterday, JAN_4, null));
            // then: 바로 승인, 직접 등록 표시, 등록한 인사관리자가 결재자
            assertThat(registered.status()).isEqualTo(AbsenceStatus.APPROVED);
            assertThat(registered.kind()).isEqualTo(AbsenceKind.REGISTER);
            assertThat(registered.decidedByName()).isEqualTo(hrAdmin.getName());
        }

        // 2026-11-20 사용자 결정(점검 L1): 시작일은 오늘부터 10년 안. 상한이 없으면 사원이 겹치지 않는 하루짜리 결재 대기 휴직을
        // 9999년까지 끝없이 신청해 건마다 결재자에게 알림·메일을 보낼 수 있었다. 오늘(2026-10-21) + 10년 = 2036-10-21 은 되고
        // 하루 뒤는 막아야 한다(경계에서 하루 어긋나기 쉽다).
        @Test
        @DisplayName("사원 신청은 오늘부터 10년 되는 날 시작까지 되고 하루 뒤 시작은 막힌다")
        void employeeStartAllowedUpToTenYearsFromToday() {
            // given: 시작일 상한 2036-10-21
            LocalDate limit = date(2036, 10, 21);

            // when: 2036-10-21 하루 신청
            AbsenceDtos.Absence ok = service.apply(devMember.getId(), form(workInjury, limit, limit));

            // then: 접수(결재 대기)
            assertThat(ok.status()).isEqualTo(AbsenceStatus.PENDING);
            // when & then: 다른 사람이 2036-10-22 시작은 시작일 안내로 막힘
            assertThatThrownBy(() -> service.apply(salesLead.getId(),
                    form(workInjury, limit.plusDays(1), limit.plusDays(1))))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage("휴직 시작일은 2036-10-21까지(오늘부터 10년) 입력할 수 있습니다.")
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_INVALID_PERIOD);
        }

        // 같은 결정: 인사관리자 직접 등록(지난 날짜는 되지만 먼 앞날은 아니다)과 새 신청 미리보기도 같은 상한이다. 미리보기만
        // 통과하면 화면은 신청할 수 있는 것처럼 보이고, 등록만 통과하면 9999년 기록을 만들 수 있다.
        @Test
        @DisplayName("직접 등록과 새 신청 미리보기도 오늘부터 10년 뒤 다음 날 시작은 막는다")
        void registerAndPreviewRejectStartBeyondTenYears() {
            // given: 상한 다음 날 2036-10-22
            LocalDate tooLate = date(2036, 10, 22);
            String message = "휴직 시작일은 2036-10-21까지(오늘부터 10년) 입력할 수 있습니다.";

            // when & then: 인사관리자 직접 등록은 막힘
            assertThatThrownBy(() -> service.register(hrAdmin.getId(),
                    new AbsenceDtos.Register(devMember.getId(), workInjury.getId(), tooLate, tooLate, null)))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage(message)
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_INVALID_PERIOD);
            // when & then: 본인 미리보기, 직접 등록 미리보기도 같은 안내
            assertThatThrownBy(() -> service.myImpact(devMember.getId(), tooLate, tooLate, workInjury.getId()))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage(message);
            assertThatThrownBy(() -> service.registerImpact(hrAdmin.getId(), devMember.getId(), tooLate, tooLate,
                    null))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage(message);
            // then: 저장도 휴가 계산도 하지 않았다
            verify(repository, never()).save(any());
            verify(leaveRequestService, never()).planAbsenceConflicts(any(), any(), any());
        }

        // 입사일 전 휴직은 사원 신청·직접 등록 모두 막는다(결정 4 "입사일 전은 안 된다").
        @Test
        @DisplayName("입사일 전에 시작하는 휴직은 신청도 직접 등록도 안 된다")
        void startBeforeHireDateRejectedForBoth() {
            // given: 2026-11-02 입사 예정인 신입
            Employee newcomer = employee(12L, devTeam, Role.EMPLOYEE);
            ReflectionTestUtils.setField(newcomer, "hireDate", LocalDate.of(2026, 11, 2));
            LocalDate dayBefore = LocalDate.of(2026, 11, 1);

            // when & then: 사원 신청 막힘(입사일 안내)
            assertThatThrownBy(() -> service.apply(newcomer.getId(), form(childcare, dayBefore, JAN_4)))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("입사일(2026-11-02)");
            // when & then: 직접 등록도 막힘
            assertThatThrownBy(() -> service.register(hrAdmin.getId(),
                    new AbsenceDtos.Register(newcomer.getId(), childcare.getId(), dayBefore, JAN_4, null)))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_INVALID_PERIOD);
        }

        // "사유 필수" 종류는 빈칸·공백만·null 모두 사유 없음으로 본다. 공백만 저장되면 사유를 적은 것처럼 보인다.
        @Test
        @DisplayName("사유 필수 종류는 사유가 비었거나 공백뿐이면 막는다")
        void reasonRequiredRejectsBlankOrWhitespace() {
            for (String blank : new String[] {null, "", "   "}) {
                // when & then: 약정 휴직, 사유 없음
                assertThatThrownBy(() -> service.apply(devMember.getId(), form(contractual, JAN_4, JAN_4, blank)))
                        .isInstanceOf(BusinessException.class)
                        .hasMessage("약정 휴직은 사유를 입력해야 합니다.")
                        .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_REASON_REQUIRED);
            }
            // when: 사유를 적으면(앞뒤 공백 포함)
            AbsenceDtos.Absence ok = service.apply(devMember.getId(), form(contractual, JAN_4, JAN_4, "  개인 사정  "));
            // then: 앞뒤 공백을 뺀 사유로 접수
            assertThat(ok.reason()).isEqualTo("개인 사정");
        }

        // 퇴사자에게 휴직을 만들면 결재·메일이 나간다. 신청도 등록도 막는다(휴가·포상과 같은 규칙).
        @Test
        @DisplayName("퇴사한 직원은 휴직을 신청할 수 없다")
        void resignedEmployeeRejected() {
            // given: 개발팀원 퇴사
            devMember.resign(TODAY);

            // when & then: 막힘
            assertThatThrownBy(() -> service.apply(devMember.getId(), form(childcare, JAN_4, JAN_4)))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("퇴사한 직원");
        }
    }

    @Nested
    @DisplayName("기간 겹침")
    class Overlap {

        // 결재 대기·확정 휴직과 하루라도 겹치면 막는다(결정 6). 둘 다 같은 날이 두 번 휴직이 된다.
        @Test
        @DisplayName("결재 대기나 확정된 휴직과 겹치면 막는다")
        void rejectsOverlapWithPendingAndApproved() {
            // given: 01-04 ~ 01-31 결재 대기, 03-01 ~ 03-31 확정
            existing(devMember, JAN_4, LocalDate.of(2027, 1, 31), AbsenceStatus.PENDING);
            existing(devMember, LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 31), AbsenceStatus.APPROVED);

            // when & then: 결재 대기의 마지막 날에 시작하면 겹침
            assertThatThrownBy(() -> service.apply(devMember.getId(),
                    form(childcare, LocalDate.of(2027, 1, 31), LocalDate.of(2027, 2, 10))))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("결재 대기 중인 휴직")
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_OVERLAP);
            // when & then: 확정 휴직의 첫날에 끝나도 겹침
            assertThatThrownBy(() -> service.apply(devMember.getId(),
                    form(childcare, LocalDate.of(2027, 2, 20), LocalDate.of(2027, 3, 1))))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("확정된 휴직");
        }

        // 맞닿는 것(앞 휴직 종료일 다음 날 시작)은 겹침이 아니다. 육아휴직을 나눠 이어 쓸 때 막히면 안 된다.
        @Test
        @DisplayName("앞 휴직이 끝난 다음 날부터는 신청할 수 있다")
        void adjacentNextDayAllowed() {
            // given: 01-04 ~ 01-31 확정
            existing(devMember, JAN_4, LocalDate.of(2027, 1, 31), AbsenceStatus.APPROVED);

            // when: 02-01 시작
            AbsenceDtos.Absence res = service.apply(devMember.getId(),
                    form(childcare, LocalDate.of(2027, 2, 1), LocalDate.of(2027, 2, 28)));

            // then: 접수
            assertThat(res.status()).isEqualTo(AbsenceStatus.PENDING);
        }

        // 반려·철회·취소된 휴직은 없던 일이다. 같은 기간을 다시 신청할 수 있어야 한다.
        @Test
        @DisplayName("반려 철회 취소된 휴직과 같은 기간은 다시 신청할 수 있다")
        void closedAbsencesDoNotCountAsOverlap() {
            // given: 같은 기간 반려·철회·취소 기록
            for (AbsenceStatus closed : List.of(AbsenceStatus.REJECTED, AbsenceStatus.WITHDRAWN,
                    AbsenceStatus.CANCELLED)) {
                existing(devMember, JAN_4, LocalDate.of(2027, 1, 31), closed);
            }

            // when: 같은 기간 신청
            AbsenceDtos.Absence res = service.apply(devMember.getId(),
                    form(childcare, JAN_4, LocalDate.of(2027, 1, 31)));

            // then: 접수
            assertThat(res.status()).isEqualTo(AbsenceStatus.PENDING);
        }
    }

    @Nested
    @DisplayName("결재")
    class Decision {

        // 결재는 연차와 같다: 개발팀원 신청은 개발팀장 결재함으로 가고, 개발팀장이 승인하면 확정된다.
        @Test
        @DisplayName("팀장은 맡은 팀원의 휴직을 승인한다")
        void teamLeadApprovesOwnTeamMember() {
            // given: 개발팀원 신청(자동 승인 꺼짐) → 개발팀장에게 결재 요청
            AbsenceDtos.Absence applied = service.apply(devMember.getId(), form(childcare, JAN_4, JAN_4.plusDays(30)));
            verify(messenger).requested(any(), eq(List.of(devLead)), anyString());
            assertThat(service.pendingCount(devLead.getId())).isEqualTo(1);

            // when: 개발팀장 승인
            AbsenceDtos.Absence approved = service.approve(applied.id(), devLead.getId());

            // then: 확정, 결재자 개발팀장, 신청자에게 승인 안내
            assertThat(approved.status()).isEqualTo(AbsenceStatus.APPROVED);
            assertThat(approved.decidedByName()).isEqualTo(devLead.getName());
            assertThat(approved.autoApproved()).isFalse();
            verify(messenger).approved(any(), eq(devLead));
        }

        // 2026-11-19 점검: 결재 대기 중에 종류의 최대 기간이나 입사일이 바뀌면 신청 때 검사가 더는 맞지 않는다. 승인 때 기간 규칙을
        // 다시 보되, 늦은 승인(시작일이 이미 지남)은 막지 않는다.
        @Test
        @DisplayName("승인 때 바뀐 최대 기간과 입사일로 다시 막고 시작일이 지난 늦은 승인은 된다")
        void approvalRechecksPeriodRulesButAllowsLateApproval() {
            // given: 2027-01-04 ~ 02-03 결재 대기 육아휴직, 그 뒤 종류를 10일로 줄임
            AbsenceDtos.Absence applied = service.apply(devMember.getId(), form(childcare, JAN_4, JAN_4.plusDays(30)));
            childcare.update("육아휴직", AbsenceCategory.STATUTORY, true, 10, AbsenceMaxUnit.DAYS, false);

            // when & then: 승인하면 최대 기간 초과, 결재 대기 그대로
            assertThatThrownBy(() -> service.approve(applied.id(), devLead.getId()))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_MAX_PERIOD_EXCEEDED);
            assertThat(absences.get(applied.id()).getStatus()).isEqualTo(AbsenceStatus.PENDING);

            // given: 영업팀장의 결재 대기 휴직(어제 시작, 늦은 승인), 개발팀원의 입사일이 휴직 시작일 뒤로 고쳐짐
            LeaveOfAbsence late = existing(salesLead, workInjury, TODAY.minusDays(1), TODAY.plusDays(5),
                    AbsenceStatus.PENDING);
            LeaveOfAbsence beforeHire = existing(devMember, workInjury, date(2027, 3, 2), date(2027, 3, 5),
                    AbsenceStatus.PENDING);
            ReflectionTestUtils.setField(devMember, "hireDate", date(2027, 3, 3));

            // when: 인사관리자가 늦은 승인
            AbsenceDtos.Absence approved = service.approve(late.getId(), hrAdmin.getId());

            // then: 확정(오늘부터 규칙은 승인 때 보지 않는다)
            assertThat(approved.status()).isEqualTo(AbsenceStatus.APPROVED);
            // when & then: 입사일 전에 시작하게 된 휴직은 승인 막힘
            assertThatThrownBy(() -> service.approve(beforeHire.getId(), hrAdmin.getId()))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("입사일(2027-03-03)");
        }

        // 사용자 요청(2026-11-27): 본인 결재는 이벤트 로그에 "자가 승인" 한 줄만 남긴다(휴가·포상과 같다).
        // 같은 요청의 "휴직 승인" 줄은 빼도록 표시한다. 휴가·포상에는 같은 테스트가 있고 휴직만 없었다(최종 점검 R2).
        @Test
        @DisplayName("인사관리자가 본인 휴직을 승인하면 자가 승인 한 줄을 남기고 요청 줄은 빼도록 표시한다")
        void selfApprovalWritesOneLineAndReplacesRequestLine() {
            // given: 인사관리자 본인의 결재 대기 휴직, 본인이 보낸 승인 요청 안, 기록 저장 성공
            LeaveOfAbsence own = existing(hrAdmin, workInjury, TODAY.plusDays(10), TODAY.plusDays(20),
                    AbsenceStatus.PENDING);
            MockHttpServletRequest http = new MockHttpServletRequest("POST", "/api/absences/1/approve");
            when(auditService.record(anyString(), anyString(), anyString(), anyString(), anyBoolean())).thenReturn(true);
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(http));

            try {
                // when: 본인이 승인
                service.approve(own.getId(), hrAdmin.getId());

                // then: self_approve 줄, 요청 줄 대신 표시
                verify(auditService).record(eq("self_approve"), eq("absences"), eq(String.valueOf(own.getId())),
                        anyString(), eq(true));
                assertThat(AuditRequestLine.isReplaced(http)).isTrue();
            } finally {
                RequestContextHolder.resetRequestAttributes();
            }
        }

        // 다른 팀 팀장은 결재 권한이 없다. 결재함에도 보이지 않아야 한다.
        @Test
        @DisplayName("맡지 않은 팀장은 승인할 수 없다")
        void nonApproverCannotApprove() {
            // given: 개발팀원 신청
            AbsenceDtos.Absence applied = service.apply(devMember.getId(), form(childcare, JAN_4, JAN_4));

            // when & then: 영업팀장 승인 → 권한 없음, 결재함에도 없음
            assertThatThrownBy(() -> service.approve(applied.id(), salesLead.getId()))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_NO_APPROVAL_PERMISSION);
            assertThat(service.pending(salesLead.getId())).isEmpty();
        }

        // 연차와 같은 자동 승인: 개발팀 신청 자동 승인을 켜면 결재 없이 확정되고, 결재자에게는 결재 요청 대신 안내만 간다.
        @Test
        @DisplayName("부서 신청 자동 승인이 켜져 있으면 신청과 함께 승인된다")
        void autoApprovalFollowsDepartmentSetting() {
            // given: 개발팀 신청 자동 승인 켬
            devTeam.changeAutoApproval(true, false);

            // when: 개발팀원 신청
            AbsenceDtos.Absence res = service.apply(devMember.getId(), form(childcare, JAN_4, JAN_4));

            // then: 자동 승인, 결재자는 개발팀장, 결재 요청은 가지 않음, 이벤트 로그 auto_approve
            assertThat(res.status()).isEqualTo(AbsenceStatus.APPROVED);
            assertThat(res.autoApproved()).isTrue();
            assertThat(res.decidedByName()).isEqualTo(devLead.getName());
            verify(messenger).autoApproved(any(), anyString(), eq(List.of(devLead)));
            verify(messenger, never()).requested(any(), any(), anyString());
            verify(auditService).record(eq("auto_approve"), eq("absences"), anyString(), anyString(), eq(true));
        }

        // 철회된 신청을 늦게 승인하면 철회가 무효가 된다. 상태가 바뀐 건은 처리하지 않는다.
        @Test
        @DisplayName("철회된 신청은 승인할 수 없다")
        void cannotApproveWithdrawn() {
            // given: 신청 후 본인 철회
            AbsenceDtos.Absence applied = service.apply(devMember.getId(), form(childcare, JAN_4, JAN_4));
            service.withdraw(applied.id(), devMember.getId());

            // when & then: 인사관리자 승인 → 이미 처리됨
            assertThatThrownBy(() -> service.approve(applied.id(), hrAdmin.getId()))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_INVALID_STATE);
        }

        // 철회는 본인만 한다. 남의 신청을 철회하면 결재 흐름이 깨진다.
        @Test
        @DisplayName("다른 사람의 신청은 철회할 수 없다")
        void cannotWithdrawOthersRequest() {
            // given: 개발팀원 신청
            AbsenceDtos.Absence applied = service.apply(devMember.getId(), form(childcare, JAN_4, JAN_4));

            // when & then: 개발팀장이 철회 → 403
            assertThatThrownBy(() -> service.withdraw(applied.id(), devLead.getId()))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.FORBIDDEN);
        }
    }

    @Nested
    @DisplayName("기간 변경과 취소")
    class EndDateAndCancel {

        // 같은 날로 바꾸는 것은 변경이 아니고, 시작일 전 종료일은 기간이 없어진다(없애려면 취소). 둘 다 막고 기간은 그대로다.
        @Test
        @DisplayName("새 종료일이 지금과 같거나 시작일 전이면 막는다")
        void rejectsSameEndOrBeforeStart() {
            // given: 01-04 ~ 01-31 확정
            LeaveOfAbsence absence = existing(devMember, JAN_4, LocalDate.of(2027, 1, 31), AbsenceStatus.APPROVED);

            // when & then: 같은 날
            assertThatThrownBy(() -> changeEnd(hrAdmin, absence, LocalDate.of(2027, 1, 31)))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("같습니다");
            // when & then: 시작일 전
            assertThatThrownBy(() -> changeEnd(hrAdmin, absence, JAN_4.minusDays(1)))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("시작일(2027-01-04)");
            // then: 기간은 그대로, 안내도 없음
            assertThat(absence.getEndDate()).isEqualTo(LocalDate.of(2027, 1, 31));
            verify(messenger, never()).shortened(any(), any(), any());
            verify(messenger, never()).extended(any(), any(), any());
        }

        // 시작일 당일까지 앞당기는 것(하루 휴직)이 가장 짧은 조기 복직이다. 연장 안내가 가면 안 된다.
        @Test
        @DisplayName("종료일을 시작일까지 앞당기면 조기 복직된다")
        void shortenToStartDateWorks() {
            // given: 01-04 ~ 01-31 확정
            LeaveOfAbsence absence = existing(devMember, JAN_4, LocalDate.of(2027, 1, 31), AbsenceStatus.APPROVED);
            List<String> notes = new java.util.ArrayList<>();

            // when: 종료일을 01-04 로
            AbsenceDtos.Absence res = service.changeEndDate(hrAdmin.getId(), absence.getId(), JAN_4, notes::add);

            // then: 01-04 하루, 본인에게 조기 복직 안내(이전 종료일 01-31), 이벤트 로그에 이전 → 이후
            assertThat(res.endDate()).isEqualTo(JAN_4);
            assertThat(res.days()).isEqualTo(1);
            verify(messenger).shortened(any(), eq(hrAdmin), eq(LocalDate.of(2027, 1, 31)));
            verify(messenger, never()).extended(any(), any(), any());
            assertThat(notes).containsExactly(
                    "직원11 · 육아휴직 2027-01-04 ~ 2027-01-04 · 종료일 2027-01-31 → 2027-01-04 (조기 복직)");
        }

        // 개월 상한은 신청과 같은 계산(시작일부터 N개월, 민법 제160조)으로 연장도 막는다. 마지막 날까지는 되고 하루 더는 안 된다.
        @Test
        @DisplayName("육아휴직 18개월은 2028-07-03 까지 연장되고 2028-07-04 는 막힌다")
        void extendUpToMonthsLimit() {
            // given: 2027-01-04 ~ 2027-06-30 확정 육아휴직(18개월이면 2028-07-03 까지)
            LeaveOfAbsence absence = existing(devMember, JAN_4, LocalDate.of(2027, 6, 30), AbsenceStatus.APPROVED);
            List<String> notes = new java.util.ArrayList<>();

            // when & then: 하루 넘는 2028-07-04 는 최대 기간 초과, 기간 그대로
            assertThatThrownBy(() -> changeEnd(hrAdmin, absence, LocalDate.of(2028, 7, 4)))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("2028-07-03보다 늦게 연장할 수 없습니다")
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_MAX_PERIOD_EXCEEDED);
            assertThat(absence.getEndDate()).isEqualTo(LocalDate.of(2027, 6, 30));
            // when: 마지막 날 2028-07-03 으로 연장
            AbsenceDtos.Absence res = service.changeEndDate(hrAdmin.getId(), absence.getId(), LocalDate.of(2028, 7, 3),
                    notes::add);

            // then: 연장, 본인에게 연장 안내(이전 종료일 06-30), 이벤트 로그에 이전 → 이후
            assertThat(res.endDate()).isEqualTo(LocalDate.of(2028, 7, 3));
            verify(messenger).extended(any(), eq(hrAdmin), eq(LocalDate.of(2027, 6, 30)));
            verify(messenger, never()).shortened(any(), any(), any());
            assertThat(notes).singleElement().asString().endsWith("종료일 2027-06-30 → 2028-07-03 (연장)");
        }

        // 일 상한은 시작일 포함 달력일 수다. 연장도 90일째까지 되고 91일째는 막힌다. 횟수 제한은 없어 두 번째 연장도 된다.
        @Test
        @DisplayName("가족돌봄휴직 90일은 여러 번 나눠 연장해도 90일째까지만 된다")
        void extendUpToDaysLimitInSeveralSteps() {
            // given: 01-04 ~ 01-31 확정 가족돌봄휴직(90일이면 04-03 까지)
            LeaveOfAbsence absence = existing(devMember, familyCare, JAN_4, LocalDate.of(2027, 1, 31),
                    AbsenceStatus.APPROVED);

            // when: 두 번 나눠 연장(02-28, 04-03)
            changeEnd(hrAdmin, absence, LocalDate.of(2027, 2, 28));
            AbsenceDtos.Absence res = changeEnd(hrAdmin, absence, JAN_4.plusDays(89));

            // then: 90일
            assertThat(res.days()).isEqualTo(90);
            // when & then: 91일째(04-04)는 막힘
            assertThatThrownBy(() -> changeEnd(hrAdmin, absence, JAN_4.plusDays(90)))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_MAX_PERIOD_EXCEEDED);
        }

        // 상한은 신청 때가 아니라 지금 종류 값을 따른다: 종류의 최대 기간을 줄였으면 줄인 값으로 막는다.
        @Test
        @DisplayName("신청 뒤 종류의 최대 기간을 줄였으면 줄인 값으로 연장을 막는다")
        void extensionUsesCurrentTypeMax() {
            // given: 01-04 ~ 03-31 확정 육아휴직, 그 뒤 종류를 6개월로 줄임(07-03 까지)
            LeaveOfAbsence absence = existing(devMember, JAN_4, LocalDate.of(2027, 3, 31), AbsenceStatus.APPROVED);
            childcare.update("육아휴직", AbsenceCategory.STATUTORY, true, 6, AbsenceMaxUnit.MONTHS, false);

            // when & then: 18개월 안이지만 6개월을 넘는 07-04 는 막힘
            assertThatThrownBy(() -> changeEnd(hrAdmin, absence, LocalDate.of(2027, 7, 4)))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("최대 6개월")
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_MAX_PERIOD_EXCEEDED);
        }

        // 종류를 지우면 기록의 종류 연결이 비어(ON DELETE SET NULL) 따를 종류 상한이 없다. 이때는 한 건 10년 안에서 연장된다.
        @Test
        @DisplayName("종류가 지워진 휴직은 종류의 최대 기간 없이 연장된다")
        void extensionWithoutLimitWhenTypeDeleted() {
            // given: 01-04 ~ 01-31 확정 가족돌봄휴직, 종류가 지워짐
            LeaveOfAbsence absence = existing(devMember, familyCare, JAN_4, LocalDate.of(2027, 1, 31),
                    AbsenceStatus.APPROVED);
            ReflectionTestUtils.setField(absence, "type", null);

            // when: 90일을 훨씬 넘는 2029-12-31 로 연장
            AbsenceDtos.Absence res = changeEnd(hrAdmin, absence, LocalDate.of(2029, 12, 31));

            // then: 연장됨
            assertThat(res.endDate()).isEqualTo(LocalDate.of(2029, 12, 31));
        }

        // 늘린 기간이 다음 휴직(결재 대기도 포함)에 하루라도 닿으면 겹침이다. 바로 전날까지(맞닿음)는 된다(결정 6).
        @Test
        @DisplayName("다음 휴직과 겹치게는 연장할 수 없고 맞닿게는 된다")
        void extensionCannotOverlapNextAbsence() {
            // given: 01-04 ~ 01-31 확정, 03-01 ~ 03-31 결재 대기
            LeaveOfAbsence absence = existing(devMember, workInjury, JAN_4, LocalDate.of(2027, 1, 31),
                    AbsenceStatus.APPROVED);
            existing(devMember, contractual, LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 31), AbsenceStatus.PENDING);

            // when & then: 03-01 까지 → 겹침
            assertThatThrownBy(() -> changeEnd(hrAdmin, absence, LocalDate.of(2027, 3, 1)))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("결재 대기 중인 휴직(2027-03-01 ~ 2027-03-31)과 겹칩니다")
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_OVERLAP);
            // when: 02-28 까지(맞닿음)
            AbsenceDtos.Absence res = changeEnd(hrAdmin, absence, LocalDate.of(2027, 2, 28));
            // then: 연장됨
            assertThat(res.endDate()).isEqualTo(LocalDate.of(2027, 2, 28));
        }

        // 기간 변경은 인사관리자만 한다(결정 5). 결재 팀장이라도 막히고, 결재 대기 휴직은 결재로 처리해야 하므로 막힌다.
        @Test
        @DisplayName("팀장은 기간을 바꿀 수 없고 결재 대기 휴직은 기간을 바꿀 수 없다")
        void onlyHrChangesApprovedAbsence() {
            // given: 확정 휴직과 결재 대기 휴직
            LeaveOfAbsence approved = existing(devMember, JAN_4, LocalDate.of(2027, 1, 31), AbsenceStatus.APPROVED);
            LeaveOfAbsence pending = existing(devMember, LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 31),
                    AbsenceStatus.PENDING);

            // when & then: 개발팀장이 연장 → 403
            assertThatThrownBy(() -> changeEnd(devLead, approved, LocalDate.of(2027, 2, 15)))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.FORBIDDEN);
            // when & then: 인사관리자가 결재 대기 휴직을 연장 → 상태 오류
            assertThatThrownBy(() -> changeEnd(hrAdmin, pending, LocalDate.of(2027, 4, 15)))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_INVALID_STATE);
            // then: 둘 다 그대로
            assertThat(approved.getEndDate()).isEqualTo(LocalDate.of(2027, 1, 31));
            assertThat(pending.getEndDate()).isEqualTo(LocalDate.of(2027, 3, 31));
        }

        // 확정 휴직 취소는 사유를 남겨야 한다(공백만 있으면 없는 것). 취소되면 상태가 바뀐다.
        @Test
        @DisplayName("취소는 사유가 있어야 한다")
        void cancelRequiresReason() {
            // given: 확정 휴직
            LeaveOfAbsence absence = existing(devMember, JAN_4, LocalDate.of(2027, 1, 31), AbsenceStatus.APPROVED);

            // when & then: 공백 사유 → 막힘, 상태 그대로
            assertThatThrownBy(() -> service.cancel(hrAdmin.getId(), absence.getId(), "  "))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_REASON_REQUIRED);
            assertThat(absence.getStatus()).isEqualTo(AbsenceStatus.APPROVED);
            // when: 사유를 적어 취소
            AbsenceDtos.Absence res = service.cancel(hrAdmin.getId(), absence.getId(), "복직 일정 변경");
            // then: 취소, 사유 남음
            assertThat(res.status()).isEqualTo(AbsenceStatus.CANCELLED);
            assertThat(res.cancelReason()).isEqualTo("복직 일정 변경");
        }

        // 사용자 테스트 후속(2026-11-27): 확정 휴직 취소는 휴가 강제 취소처럼 "강제 취소: 요약 / 사유" 줄을 남긴다.
        // 그 줄이 요청의 결과를 다 적으므로 같은 요청의 일반 줄("확정된 휴직 취소")은 빼도록 표시한다(S07-10 과 같은 방식).
        @Test
        @DisplayName("확정 휴직 취소는 강제 취소 줄을 남기고 같은 요청의 일반 요청 줄은 빼도록 표시한다")
        void cancelWritesForceCancelLineAndReplacesRequestLine() {
            // given: 인사관리자가 보낸 요청 안, 확정 휴직
            MockHttpServletRequest http =
                    new MockHttpServletRequest("POST", "/api/absences/1/cancel");
            when(auditService.record(anyString(), anyString(), anyString(), anyString(), anyBoolean())).thenReturn(true);
            RequestContextHolder.setRequestAttributes(
                    new ServletRequestAttributes(http));
            LeaveOfAbsence absence = existing(devMember, JAN_4, LocalDate.of(2027, 1, 31), AbsenceStatus.APPROVED);

            try {
                // when: "복직 일정 변경" 사유로 취소
                service.cancel(hrAdmin.getId(), absence.getId(), "복직 일정 변경");

                // then: absences 대상 force_cancel 줄에 "강제 취소:" 와 사유, 요청에는 "요청 줄 대신함" 표시
                verify(auditService).record(eq("force_cancel"), eq("absences"), eq(String.valueOf(absence.getId())),
                        argThat(d -> d.startsWith("강제 취소: ")
                                && d.endsWith(" / 사유: 복직 일정 변경")), eq(true));
                assertThat(AuditRequestLine.isReplaced(http)).isTrue();
            } finally {
                RequestContextHolder.resetRequestAttributes();
            }
        }

        // 최종 점검 S-L1: 이벤트 로그 저장이 실패하면(예외 없이 경고만) 서비스 줄이 없으므로 요청 줄을 빼면 안 된다.
        // 빼면 취소는 됐는데 이벤트 로그에 아무 줄도 없게 된다.
        @Test
        @DisplayName("강제 취소 줄 저장이 실패하면 요청 줄을 빼도록 표시하지 않는다")
        void cancelKeepsRequestLineWhenServiceLineNotSaved() {
            // given: 인사관리자가 보낸 요청 안, 확정 휴직, 기록 저장 실패
            LeaveOfAbsence absence = existing(devMember, JAN_4, LocalDate.of(2027, 1, 31), AbsenceStatus.APPROVED);
            MockHttpServletRequest http = new MockHttpServletRequest("POST", "/api/absences/1/cancel");
            when(auditService.record(anyString(), anyString(), anyString(), anyString(), anyBoolean())).thenReturn(false);
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(http));

            try {
                // when: 취소
                service.cancel(hrAdmin.getId(), absence.getId(), "복직 일정 변경");

                // then: 취소는 되고, 요청 줄은 남도록 표시 없음
                assertThat(absence.getStatus()).isEqualTo(AbsenceStatus.CANCELLED);
                assertThat(AuditRequestLine.isReplaced(http)).isFalse();
            } finally {
                RequestContextHolder.resetRequestAttributes();
            }
        }

        // 퇴사자의 기록은 퇴사 때 그대로 둔다(2026-11-19 4단계). 기간을 바꾸거나 취소하면 퇴사 뒤 연차 계산·이력이 흔들린다.
        @Test
        @DisplayName("퇴사한 직원의 확정 휴직은 기간 변경도 취소도 할 수 없다")
        void resignedEmployeesAbsenceCannotBeChangedOrCancelled() {
            // given: 01-04 ~ 01-31 확정 휴직, 그 뒤 직원이 퇴사
            LeaveOfAbsence absence = existing(devMember, JAN_4, LocalDate.of(2027, 1, 31), AbsenceStatus.APPROVED);
            ReflectionTestUtils.setField(devMember, "status", EmployeeStatus.RESIGNED);

            // when & then: 조기 복직 → 막힘, 안내에 퇴사
            assertThatThrownBy(() -> changeEnd(hrAdmin, absence, LocalDate.of(2027, 1, 10)))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage("퇴사한 직원의 휴직은 기간을 바꿀 수 없습니다. 퇴사자의 기록은 퇴사 때 그대로 둡니다.")
                    .extracting("errorCode").isEqualTo(ErrorCode.CONFLICT);
            // when & then: 취소 → 막힘
            assertThatThrownBy(() -> service.cancel(hrAdmin.getId(), absence.getId(), "정리"))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage("퇴사한 직원의 휴직은 취소할 수 없습니다. 퇴사자의 기록은 퇴사 때 그대로 둡니다.");
            // then: 기간·상태 그대로, 안내 없음
            assertThat(absence.getEndDate()).isEqualTo(LocalDate.of(2027, 1, 31));
            assertThat(absence.getStatus()).isEqualTo(AbsenceStatus.APPROVED);
            verify(messenger, never()).shortened(any(), any(), any());
            verify(messenger, never()).cancelled(any(), any(), any());
        }
    }

    @Nested
    @DisplayName("오늘을 덮는 휴직이 확정되면 로그인 끊기")
    class EndSessions {

        // 결정 7 "켜져 있던 화면도 휴직 시작일부터 막힌다": 오늘부터인 휴직이 확정되는 순간 열린 화면을 바로 로그인 화면으로 보낸다.
        @Test
        @DisplayName("오늘을 덮는 휴직을 직접 등록하면 그 직원의 로그인을 모두 끊는다")
        void registeringAbsenceCoveringTodayEndsSessions() {
            // when: 인사관리자가 개발팀원 휴직을 오늘부터 30일 등록
            service.register(hrAdmin.getId(), new AbsenceDtos.Register(devMember.getId(), childcare.getId(), TODAY,
                    TODAY.plusDays(30), null));

            // then: 개발팀원의 로그인을 끊는다
            verify(sessionTerminator).terminateAll(devMember.getId());
        }

        // 앞날 휴직은 시작일이 되면 계정 상태 필터가 막는다. 확정할 때 끊으면 아직 일하는 직원이 쫓겨난다.
        @Test
        @DisplayName("앞날 휴직을 승인하면 로그인을 끊지 않는다")
        void approvingFutureAbsenceKeepsSessions() {
            // given: 개발팀원의 2027-01-04 휴직 신청
            AbsenceDtos.Absence applied = service.apply(devMember.getId(), form(childcare, JAN_4, JAN_4));

            // when: 개발팀장 승인
            service.approve(applied.id(), devLead.getId());

            // then: 로그인은 그대로
            verify(sessionTerminator, never()).terminateAll(anyLong());
        }

        // 어제 끝난 휴직을 오늘 뒤까지 연장하면 오늘부터 다시 휴직 중이다. 복직한 줄 알고 들어와 있던 화면도 끊어야 한다.
        @Test
        @DisplayName("어제 끝난 휴직을 오늘 뒤까지 연장하면 로그인을 끊는다")
        void extendingEndedAbsenceOverTodayEndsSessions() {
            // given: 어제 끝난 확정 휴직
            LeaveOfAbsence absence = existing(devMember, TODAY.minusDays(10), TODAY.minusDays(1),
                    AbsenceStatus.APPROVED);

            // when: 오늘 + 5일까지 연장
            changeEnd(hrAdmin, absence, TODAY.plusDays(5));

            // then: 개발팀원의 로그인을 끊는다
            verify(sessionTerminator).terminateAll(devMember.getId());
        }
    }

    @Nested
    @DisplayName("같은 해 같은 종류 합계")
    class SameTypeYearTotal {

        // 가족돌봄휴직은 연 90일인데 시스템 상한은 한 번 신청 기준이라 결재자가 합계를 봐야 한다. 이 신청 자신·반려·철회·취소는
        // 쓴 날이 아니므로 빼고, 결재 대기는 함께 센다. 다른 종류도 빼야 한다.
        @Test
        @DisplayName("이 휴직과 반려 철회 취소 다른 종류는 빼고 결재 대기와 확정만 센다")
        void countsOnlyOtherActiveAbsencesOfSameType() {
            // given: 같은 해 가족돌봄휴직 확정 10일·결재 대기 5일·반려 7일·철회 3일·취소 4일, 육아휴직 확정 20일
            existing(devMember, familyCare, date(2027, 2, 1), date(2027, 2, 10), AbsenceStatus.APPROVED);
            existing(devMember, familyCare, date(2027, 3, 1), date(2027, 3, 5), AbsenceStatus.PENDING);
            existing(devMember, familyCare, date(2027, 4, 1), date(2027, 4, 7), AbsenceStatus.REJECTED);
            existing(devMember, familyCare, date(2027, 5, 1), date(2027, 5, 3), AbsenceStatus.WITHDRAWN);
            existing(devMember, familyCare, date(2027, 6, 1), date(2027, 6, 4), AbsenceStatus.CANCELLED);
            existing(devMember, childcare, date(2027, 7, 1), date(2027, 7, 20), AbsenceStatus.APPROVED);
            // given: 결재할 가족돌봄휴직 30일
            LeaveOfAbsence target = existing(devMember, familyCare, date(2027, 9, 1), date(2027, 9, 30),
                    AbsenceStatus.PENDING);

            // when: 결재 대기 목록(인사관리자)
            AbsenceDtos.Absence row = service.pending(hrAdmin.getId()).stream()
                    .filter(a -> a.id().equals(target.getId())).findFirst().orElseThrow();

            // then: 확정 10일 + 결재 대기 5일 = 15일(이 신청 30일 제외)
            assertThat(row.sameTypeDaysInYear()).isEqualTo(15L);
        }

        // 해를 걸친 휴직은 그해 안의 날만 센다. 시작일이 속한 해가 기준이라 다음 해 2월 신청이면 다음 해 날만 본다.
        @Test
        @DisplayName("해를 걸친 휴직은 시작일이 속한 해 안의 날만 센다")
        void clipsToStartDateYear() {
            // given: 가족돌봄휴직 2026-12-22 ~ 2027-01-10 확정(2026년 10일 + 2027년 10일)
            existing(devMember, familyCare, date(2026, 12, 22), date(2027, 1, 10), AbsenceStatus.APPROVED);
            LeaveOfAbsence in2027 = existing(devMember, familyCare, date(2027, 2, 1), date(2027, 2, 5),
                    AbsenceStatus.PENDING);
            LeaveOfAbsence in2026 = existing(devMember, familyCare, date(2026, 11, 2), date(2026, 11, 6),
                    AbsenceStatus.PENDING);

            // when & then: 2027년에 시작하는 신청 → 2027-01-01 ~ 01-10 의 10일
            assertThat(service.sameTypeDaysInYear(in2027)).isEqualTo(10L);
            // when & then: 2026년에 시작하는 신청 → 2026-12-22 ~ 12-31 의 10일
            assertThat(service.sameTypeDaysInYear(in2026)).isEqualTo(10L);
        }

        // 최대 기간이 "일"인 종류에서만 보여 준다. 육아휴직(개월)에는 값이 없어야 화면이 숨긴다.
        @Test
        @DisplayName("최대 기간이 일이 아닌 종류는 합계를 보내지 않는다")
        void noTotalForNonDayTypes() {
            // given: 육아휴직 확정 하나와 결재 대기 하나
            existing(devMember, date(2027, 2, 1), date(2027, 2, 10), AbsenceStatus.APPROVED);
            LeaveOfAbsence target = existing(devMember, date(2027, 9, 1), date(2027, 9, 30), AbsenceStatus.PENDING);

            // when: 결재 대기 목록
            AbsenceDtos.Absence row = service.pending(hrAdmin.getId()).stream()
                    .filter(a -> a.id().equals(target.getId())).findFirst().orElseThrow();

            // then: 합계 없음
            assertThat(row.sameTypeDaysInYear()).isNull();
        }
    }

    @Nested
    @DisplayName("휴직 목록 범위")
    class ListScope {

        // 휴직 목록은 휴가 목록과 같은 범위다: 팀장은 맡은 직원만 본다. 다른 팀·인사관리자의 휴직이 보이면 안 된다.
        @Test
        @DisplayName("팀장은 맡은 직원의 휴직만 본다")
        void teamLeadSeesOnlyLedEmployees() {
            // when: 개발팀장의 목록 범위(부서 조건 없음)
            Collection<Long> scope = service.listScope(devLead, null);

            // then: 개발팀장 본인과 개발팀원만, 영업팀장·인사관리자는 없음
            assertThat(scope).containsExactlyInAnyOrder(devLead.getId(), devMember.getId());
        }

        // 팀장이 부서 필터로 맡지 않은 부서를 고르면 그 부서 사람이 보이면 안 된다(맡은 범위와 겹치는 사람만).
        @Test
        @DisplayName("팀장이 맡지 않은 부서를 골라도 그 부서 휴직은 보이지 않는다")
        void teamLeadDepartmentFilterIsIntersectedWithScope() {
            // when: 개발팀장이 영업팀(3)을 골라 찾음
            Collection<Long> scope = service.listScope(devLead, List.of(3L));

            // then: 아무도 없음
            assertThat(scope).isEmpty();
        }

        // 맡은 부서가 없는 팀장 역할자는 휴가 목록처럼 빈 목록이다. 조회 조건이 비어 전체가 나오면 안 된다.
        @Test
        @DisplayName("맡은 부서가 없는 팀장은 빈 목록을 받는다")
        @SuppressWarnings("unchecked")
        void leadWithoutDepartmentsGetsEmptyPage() {
            // given: 맡은 부서가 없는 팀장 역할자
            Employee vacantLead = employee(40L, company, Role.TEAM_LEAD);

            // when: 목록 조회
            Page<AbsenceDtos.Absence> page = service.list(vacantLead.getId(), Set.of(), null, null, List.of(), 0, 15);

            // then: 빈 페이지, 저장소는 조회하지 않음
            assertThat(page.getContent()).isEmpty();
            verify(repository, never()).findAll(any(Specification.class), any(Pageable.class));
        }

        // 사용자 요청(2026-11-27): 휴직 관리 목록도 휴가 목록처럼 가장 최근에 신청되거나 처리된 건이 맨 위에 와야 한다.
        // 전에는 시작일 최신순이라 방금 취소한 오래된 휴직이 아래로 묻혔다.
        @Test
        @DisplayName("휴직 목록은 마지막으로 바뀐 때 최신순, 같으면 id 큰 순으로 가져온다")
        @SuppressWarnings("unchecked")
        void listSortsByLatestActivity() {
            // given: 저장소는 빈 페이지를 돌려준다
            ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
            when(repository.findAll(any(Specification.class), pageable.capture())).thenReturn(Page.empty());

            // when: 인사관리자가 첫 페이지를 본다
            service.list(hrAdmin.getId(), Set.of(), null, null, List.of(), 0, 15);

            // then: updatedAt 내림차순, 그다음 id 내림차순
            assertThat(pageable.getValue().getSort()).isEqualTo(
                    Sort.by(Sort.Order.desc("updatedAt"),
                            Sort.Order.desc("id")));
        }

        // 인사관리자는 전 직원을 본다. 부서를 고르면 그 부서 소속만 남는다.
        @Test
        @DisplayName("인사관리자는 전 직원을 보고 부서를 고르면 그 부서만 본다")
        void hrSeesEveryoneOrChosenDepartment() {
            // when & then: 부서 조건 없음 → 조건 없음(전 직원)
            assertThat(service.listScope(hrAdmin, null)).isNull();
            // when & then: 영업팀(3) → 영업팀장만
            assertThat(service.listScope(hrAdmin, List.of(3L))).containsExactly(salesLead.getId());
        }
    }

    @Nested
    @DisplayName("확정되면 겹치는 휴가 처리 연결")
    class LeaveConflicts {

        // 결정 7: 휴직이 확정되면 그 기간 휴가를 정리한다. 오늘 시작하는 휴직이면 로그인도 끊는데, 휴가 정리를 먼저 같은
        // 트랜잭션에서 해야 끊긴 뒤 남은 처리가 없다. 처리자는 승인한 결재자다.
        @Test
        @DisplayName("승인하면 휴직 전체 기간의 휴가를 결재자 이름으로 처리한 뒤 로그인을 끊는다")
        void approvingResolvesWholeRangeBeforeEndingSessions() {
            // given: 개발팀원의 오늘부터 30일 휴직 신청(결재 대기)
            AbsenceDtos.Absence applied = service.apply(devMember.getId(), form(childcare, TODAY, TODAY.plusDays(30)));

            // when: 개발팀장 승인
            service.approve(applied.id(), devLead.getId());

            // then: 휴직 전체 기간으로 휴가를 처리하고, 그다음 로그인을 끊는다
            InOrder order = inOrder(leaveRequestService, sessionTerminator);
            order.verify(leaveRequestService).resolveAbsenceConflicts(devMember, TODAY, TODAY.plusDays(30), TODAY,
                    TODAY.plusDays(30), "육아휴직", devLead);
            order.verify(sessionTerminator).terminateAll(devMember.getId());
        }

        // 연장은 늘어난 날만 새로 확정된다. 원래 기간은 확정 때 이미 정리했으므로(그 뒤 인사관리자가 넣은 휴가가 있다면 그것은
        // 의도한 것이다) 다시 건드리면 안 된다.
        @Test
        @DisplayName("연장하면 늘어난 날만 처리하고 안내에는 늘어난 뒤의 휴직 기간을 쓴다")
        void extendingResolvesOnlyAddedDays() {
            // given: 2027-01-04 ~ 01-31 확정 휴직
            LeaveOfAbsence absence = existing(devMember, JAN_4, date(2027, 1, 31), AbsenceStatus.APPROVED);

            // when: 인사관리자가 02-28 까지 연장
            changeEnd(hrAdmin, absence, date(2027, 2, 28));

            // then: 02-01 ~ 02-28 만 처리, 안내 기간은 01-04 ~ 02-28, 처리자는 인사관리자
            verify(leaveRequestService).resolveAbsenceConflicts(devMember, date(2027, 2, 1), date(2027, 2, 28), JAN_4,
                    date(2027, 2, 28), "육아휴직", hrAdmin);
        }

        // 결정 7: 조기 복직·취소는 취소된 휴가를 되살리지 않는다. 휴가 처리가 불리면 안 된다.
        @Test
        @DisplayName("조기 복직과 휴직 취소는 휴가를 처리하지도 되살리지도 않는다")
        void shorteningOrCancellingResolvesNothing() {
            // given: 확정 휴직 두 건
            LeaveOfAbsence shortened = existing(devMember, JAN_4, date(2027, 1, 31), AbsenceStatus.APPROVED);
            LeaveOfAbsence cancelled = existing(salesLead, JAN_4, date(2027, 1, 31), AbsenceStatus.APPROVED);

            // when: 하나는 01-15 로 앞당기고, 하나는 취소
            changeEnd(hrAdmin, shortened, date(2027, 1, 15));
            service.cancel(hrAdmin.getId(), cancelled.getId(), "복직 일정 변경");

            // then: 휴가 처리는 한 번도 없다
            verify(leaveRequestService, never()).resolveAbsenceConflicts(any(), any(), any(), any(), any(), any(), any());
        }
    }

    @Nested
    @DisplayName("연차 다시 계산·연차 영향 미리보기 연결")
    class AccrualHooks {

        @Mock private AbsenceAccrualEffects accrualEffects;

        private LeaveOfAbsenceService withAccrual;

        // 연차 다시 계산이 붙은 서비스(겹치는 휴가 처리는 빼서 연차 연결만 본다)
        @BeforeEach
        void setUpAccrual() {
            withAccrual = new LeaveOfAbsenceService(repository, typeRepository, employeeService, requestRepository,
                    new ApprovalRouting(employeeService, departmentRepository), messenger, auditService,
                    sessionTerminator, TestClock.CLOCK, null, accrualEffects);
        }

        // 결정 8: 확정·조기 복직·연장·취소 모두 바뀐 날을 다시 계산해야 한다. 변경·취소는 바뀌기 전 기간을 넘겨야
        // 줄었던 연차가 돌아온다(취소한 휴직은 더 이상 차감 대상이 아니다).
        @Test
        @DisplayName("승인은 새 확정으로, 기간 변경과 취소는 바뀌기 전 기간과 함께 연차를 다시 계산한다")
        void recalculatesOnApproveChangeAndCancel() {
            // given: 개발팀원의 약정 휴직 신청(결재 대기)
            AbsenceDtos.Absence applied = withAccrual.apply(devMember.getId(), form(contractual, JAN_4,
                    date(2027, 1, 31), "개인 사정"));
            LeaveOfAbsence absence = absences.get(applied.id());

            // when: 승인 → 01-15 로 앞당김 → 취소
            withAccrual.approve(applied.id(), devLead.getId());
            withAccrual.changeEndDate(hrAdmin.getId(), applied.id(), date(2027, 1, 15), note -> { });
            withAccrual.cancel(hrAdmin.getId(), applied.id(), "복직 일정 변경");

            // then: 승인은 바뀌기 전 기간 없이, 앞당김은 01-04 ~ 01-31, 취소는 01-04 ~ 01-15 를 넘긴다
            InOrder order = inOrder(accrualEffects);
            order.verify(accrualEffects).recalculate(absence, null, null);
            order.verify(accrualEffects).recalculate(absence, JAN_4, date(2027, 1, 31));
            order.verify(accrualEffects).recalculate(absence, JAN_4, date(2027, 1, 15));
        }

        // 결정 8 "휴직 기록은 신청 시점의 종류 값을 남긴다": 승인 미리보기는 지금 종류가 아니라 기록의 값으로 계산한다.
        // 새 신청 미리보기는 고른 종류의 지금 값으로, 종류를 아직 고르지 않았으면 연차 영향을 계산하지 않는다.
        @Test
        @DisplayName("승인 미리보기는 기록에 남은 종류 값으로, 신청 미리보기는 고른 종류로 연차 영향을 계산한다")
        void previewUsesRecordSnapshotOrChosenType() {
            // given: 약정 휴직(비율 차감)으로 신청한 뒤 종류를 출근 인정으로 바꿈
            LeaveOfAbsence pending = existing(devMember, contractual, JAN_4, date(2027, 1, 31), AbsenceStatus.PENDING);
            contractual.update("약정 휴직", AbsenceCategory.CONTRACTUAL, true, null, null, true);
            AbsenceDtos.AccrualImpact reduced = AbsenceDtos.AccrualImpact.of(List.of());
            when(accrualEffects.preview(devMember, false, pending.getId(), JAN_4, date(2027, 1, 31)))
                    .thenReturn(reduced);
            when(accrualEffects.preview(devMember, true, null, JAN_4, date(2027, 1, 31)))
                    .thenReturn(AbsenceDtos.AccrualImpact.NOT_REDUCING);

            // when: 팀장의 승인 미리보기, 본인의 육아휴직 신청 미리보기, 종류를 고르기 전 미리보기
            AbsenceDtos.Impact approve = withAccrual.absenceImpact(devLead.getId(), pending.getId(), null);
            AbsenceDtos.Impact apply = withAccrual.myImpact(devMember.getId(), JAN_4, date(2027, 1, 31),
                    childcare.getId());
            AbsenceDtos.Impact noType = withAccrual.myImpact(devMember.getId(), JAN_4, date(2027, 1, 31), null);

            // then: 승인은 기록 값(비율 차감), 신청은 고른 종류(출근 인정), 종류 없으면 연차 영향 없음(null)
            assertThat(approve.accrual()).isSameAs(reduced);
            assertThat(apply.accrual()).isEqualTo(AbsenceDtos.AccrualImpact.NOT_REDUCING);
            assertThat(noType.accrual()).isNull();
        }

        // 앞당기기는 처리할 휴가가 없지만 줄었던 연차가 돌아오므로 연차 영향은 보여 준다(바뀌기 전 기간을 견준다).
        @Test
        @DisplayName("앞당기기 미리보기는 처리할 휴가 없이 연차 영향만 보여 준다")
        void shorteningPreviewShowsAccrualOnly() {
            // given: 약정 휴직 01-04 ~ 01-31 확정
            LeaveOfAbsence absence = existing(devMember, contractual, JAN_4, date(2027, 1, 31), AbsenceStatus.APPROVED);
            AbsenceDtos.AccrualImpact restored = AbsenceDtos.AccrualImpact.of(List.of());
            when(accrualEffects.preview(devMember, false, absence.getId(), JAN_4, date(2027, 1, 15)))
                    .thenReturn(restored);

            // when: 01-15 로 앞당기는 미리보기
            AbsenceDtos.Impact impact = withAccrual.absenceImpact(hrAdmin.getId(), absence.getId(), date(2027, 1, 15));

            // then: 처리할 휴가는 없고 연차 영향만
            assertThat(impact.affected()).isEmpty();
            assertThat(impact.kept()).isEmpty();
            assertThat(impact.accrual()).isSameAs(restored);
        }

        // 2026-11-20 점검 L1: 종류를 골랐으면 미리보기도 신청과 같이 그 종류의 상한(비었으면 10년)으로 연차 계산 전에 막고, 안내도
        // 신청과 같아야 한다(한 건 절대 상한 10년과 같은 날에 걸려도 종류 안내가 먼저). 연장 미리보기도 연장과 같은 종류 상한을
        // 계산 전에 본다.
        @Test
        @DisplayName("종류를 고른 미리보기와 연장 미리보기는 종류 상한을 넘으면 연차 계산 전에 막는다")
        void previewRejectsBeyondTypeMaxBeforeAccrual() {
            // given: 약정 휴직(최대 기간 없음 = 10년) 확정 휴직 01-04 ~ 01-31
            LeaveOfAbsence absence = existing(devMember, contractual, JAN_4, date(2027, 1, 31), AbsenceStatus.APPROVED);

            // when & then: 약정 휴직으로 50년 기간 본인 미리보기는 기본 10년 안내
            assertThatThrownBy(() -> withAccrual.myImpact(devMember.getId(), JAN_4, date(2077, 1, 3),
                    contractual.getId()))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("최대 기간을 정하지 않아 한 번에 최대 10년까지")
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_MAX_PERIOD_EXCEEDED);
            // when & then: 50년으로 늘리는 연장 미리보기도 막힘
            assertThatThrownBy(() -> withAccrual.absenceImpact(hrAdmin.getId(), absence.getId(), date(2077, 1, 3)))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("보다 늦게 연장할 수 없습니다")
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_MAX_PERIOD_EXCEEDED);
            // then: 연차 영향은 계산하지 않았다
            verify(accrualEffects, never()).preview(any(), anyBoolean(), any(), any(), any());
        }
    }

    @Nested
    @DisplayName("겹치는 휴가 미리보기")
    class Impact {

        // 결재 창의 미리보기는 승인과 같은 계산(planAbsenceConflicts)이어야 한다. 결재할 수 없는 팀장은 남의 휴가를 보면 안 된다.
        @Test
        @DisplayName("승인 미리보기는 결재할 수 있는 사람에게 휴직 전체 기간의 처리 목록을 주고 다른 팀장은 막는다")
        void approvePreviewForDecidersOnly() {
            // given: 개발팀원의 결재 대기 휴직, 그 기간의 결재 대기 연차 한 건
            LeaveOfAbsence absence = existing(devMember, JAN_4, date(2027, 1, 31), AbsenceStatus.PENDING);
            LeaveRequest pending = leave(devMember, date(2027, 1, 12));
            when(leaveRequestService.planAbsenceConflicts(devMember, JAN_4, date(2027, 1, 31)))
                    .thenReturn(new AbsenceConflicts(List.of(pending), List.of(), List.of()));

            // when: 개발팀장의 미리보기
            AbsenceDtos.Impact impact = service.absenceImpact(devLead.getId(), absence.getId(), null);

            // then: 반려될 연차 한 건
            assertThat(impact.affected()).singleElement().satisfies(item -> {
                assertThat(item.action()).isEqualTo(AbsenceDtos.ImpactAction.REJECT);
                assertThat(item.startDate()).isEqualTo(date(2027, 1, 12));
                assertThat(item.leaveTypeName()).isEqualTo("연차");
            });
            // when & then: 영업팀장은 결재할 수 없어 막힌다
            assertThatThrownBy(() -> service.absenceImpact(salesLead.getId(), absence.getId(), null))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_NO_APPROVAL_PERMISSION);
        }

        // 기간 변경 창: 연장이면 늘어난 날만 본다(실제 연장과 같은 범위). 앞당기기는 아무것도 처리하지 않으므로 계산 없이 빈 결과.
        // 오늘 전에 시작한 휴가는 그대로 두지만 인사관리자가 알 수 있게 따로 보여 준다(2026-11-19). 기간 변경은 인사관리자만
        // 하므로 팀장은 막힌다.
        @Test
        @DisplayName("기간 변경 미리보기는 연장이면 늘어난 날만 보고 그대로 두는 휴가도 보여 주며 앞당기기는 비어 있고 인사관리자만 본다")
        void endDatePreviewCoversAddedDaysOnly() {
            // given: 2027-01-04 ~ 01-31 확정 휴직, 늘어날 날에는 그대로 두는 휴가(이미 지난 휴가) 한 건만
            LeaveOfAbsence absence = existing(devMember, JAN_4, date(2027, 1, 31), AbsenceStatus.APPROVED);
            LeaveRequest kept = leave(devMember, date(2027, 2, 3));
            when(leaveRequestService.planAbsenceConflicts(devMember, date(2027, 2, 1), date(2027, 2, 28)))
                    .thenReturn(new AbsenceConflicts(List.of(), List.of(), List.of(kept)));

            // when: 02-28 연장 미리보기, 01-15 앞당기기 미리보기
            AbsenceDtos.Impact extend = service.absenceImpact(hrAdmin.getId(), absence.getId(), date(2027, 2, 28));
            AbsenceDtos.Impact shorten = service.absenceImpact(hrAdmin.getId(), absence.getId(), date(2027, 1, 15));

            // then: 연장은 늘어난 날(02-01 ~ 02-28)로만 계산, 처리할 휴가는 없고 그대로 두는 휴가는 "처리 없음"으로 보인다
            assertThat(extend.affected()).isEmpty();
            assertThat(extend.kept()).singleElement().satisfies(item -> {
                assertThat(item.action()).isEqualTo(AbsenceDtos.ImpactAction.NONE);
                assertThat(item.startDate()).isEqualTo(date(2027, 2, 3));
            });
            assertThat(shorten).isEqualTo(AbsenceDtos.Impact.NONE);
            verify(leaveRequestService).planAbsenceConflicts(devMember, date(2027, 2, 1), date(2027, 2, 28));
            // when & then: 팀장은 기간 변경 미리보기를 볼 수 없다
            assertThatThrownBy(() -> service.absenceImpact(devLead.getId(), absence.getId(), date(2027, 2, 28)))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.FORBIDDEN);
        }

        // 비정상 값: 거꾸로 된 기간이나 빈 날짜는 계산 전에 막는다. 직접 등록 미리보기는 인사관리자만.
        @Test
        @DisplayName("미리보기는 종료일이 시작일보다 앞이면 막고 직접 등록 미리보기는 인사관리자만 본다")
        void previewRejectsReversedRangeAndNonHrRegisterPreview() {
            // when & then: 종료일이 시작일보다 앞인 본인 미리보기
            assertThatThrownBy(() -> service.myImpact(devMember.getId(), date(2027, 1, 31), JAN_4, null))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_INVALID_PERIOD);
            // when & then: 팀장의 직접 등록 미리보기
            assertThatThrownBy(() -> service.registerImpact(devLead.getId(), devMember.getId(), JAN_4, JAN_4, null))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.FORBIDDEN);
            // then: 휴가 계산은 하지 않았다
            verify(leaveRequestService, never()).planAbsenceConflicts(any(), any(), any());
        }

        // 점검 H(2026-11-19): 9999-12-31 종료일 미리보기가 연도마다 연차를 계산하며 DB 연결을 오래 붙잡았다. 본인·기간 변경
        // 미리보기 모두 계산 전에 한 건 절대 상한(10년, 2026-11-20 사용자 결정(점검 L1): 모두 10년)으로 막아야 한다.
        @Test
        @DisplayName("종료일이 9999-12-31 인 미리보기는 계산 전에 10년 상한으로 막는다")
        void previewRejectsEndBeyondTenYears() {
            // given: 2027-01-04 ~ 01-31 확정 휴직
            LeaveOfAbsence absence = existing(devMember, JAN_4, date(2027, 1, 31), AbsenceStatus.APPROVED);

            // when & then: 본인 미리보기 2027-01-04 ~ 9999-12-31
            assertThatThrownBy(() -> service.myImpact(devMember.getId(), JAN_4, date(9999, 12, 31), null))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage(LeaveOfAbsenceService.MAX_SPAN_MESSAGE);
            // when & then: 인사관리자의 9999-12-31 기간 변경 미리보기
            assertThatThrownBy(() -> service.absenceImpact(hrAdmin.getId(), absence.getId(), date(9999, 12, 31)))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_MAX_PERIOD_EXCEEDED);
            // then: 휴가 계산은 하지 않았다
            verify(leaveRequestService, never()).planAbsenceConflicts(any(), any(), any());
        }
    }

    @Nested
    @DisplayName("팀 설정 신청 자동 승인 스위치를 켤 때 결재 대기 휴직")
    class TeamSwitch {

        // 결정 3 "자동 승인은 연차와 똑같다"(2026-11-19): 스위치를 켜면 그 스위치를 따르는 결재 대기 휴직도 승인한다. 다른 부서
        // 결재로 가는 휴직은 켜기 전 목록에도, 처리에도 들면 안 된다.
        @Test
        @DisplayName("켠 부서로 결재가 가는 휴직만 승인하고 다른 부서로 가는 휴직은 결재 대기로 둔다")
        void approvesOnlyAbsencesRoutedToSwitchedDepartment() {
            // given: 개발팀원·영업팀원의 결재 대기 휴직, 개발팀 신청 자동 승인을 켬
            Employee salesMember = employee(21L, salesLead.getDepartment(), Role.EMPLOYEE);
            LeaveOfAbsence devAbsence = existing(devMember, JAN_4, date(2027, 1, 31), AbsenceStatus.PENDING);
            LeaveOfAbsence salesAbsence = existing(salesMember, JAN_4, date(2027, 1, 31), AbsenceStatus.PENDING);
            AutoApprovalScope devScope = new AutoApprovalScope(devTeam.getId(), AutoApprovalKind.REQUESTS);

            // when: 켜기 전 목록
            List<LeaveOfAbsence> waiting = service.waitingFor(devScope);
            // when: 켠 뒤 두 건을 처리
            devTeam.changeAutoApproval(true, false);
            PendingResult dev = service.autoApprovePending(devAbsence.getId(), devScope);
            PendingResult sales = service.autoApprovePending(salesAbsence.getId(), devScope);

            // then: 목록에는 개발팀원 휴직만
            assertThat(waiting).containsExactly(devAbsence);
            // then: 개발팀원 휴직은 개발팀장 이름으로 자동 승인되고 겹치는 휴가 처리까지 이어진다
            assertThat(dev.outcome()).isEqualTo(PendingOutcome.APPROVED);
            assertThat(devAbsence.getStatus()).isEqualTo(AbsenceStatus.APPROVED);
            assertThat(devAbsence.isAutoApproved()).isTrue();
            verify(leaveRequestService).resolveAbsenceConflicts(devMember, JAN_4, date(2027, 1, 31), JAN_4,
                    date(2027, 1, 31), "육아휴직", devLead);
            // then: 영업팀원 휴직은 건너뛰어 결재 대기 그대로
            assertThat(sales.outcome()).isEqualTo(PendingOutcome.SKIPPED);
            assertThat(salesAbsence.getStatus()).isEqualTo(AbsenceStatus.PENDING);
        }

        // 비정상 값: 그 사이 같은 기간에 확정된 휴직이 생겼으면(결정 6 겹침 금지) 자동으로 승인하지 않고 사람이 보도록 남긴다.
        // 스위치가 다시 꺼졌으면 아무것도 하지 않는다.
        @Test
        @DisplayName("확정 휴직과 겹치면 사유와 함께 남기고 스위치가 꺼져 있으면 건너뛴다")
        void leavesOverlappingAbsenceAndSkipsWhenSwitchOff() {
            // given: 개발팀원의 결재 대기 휴직과 그 기간에 겹치는 확정 휴직
            LeaveOfAbsence pending = existing(devMember, JAN_4, date(2027, 1, 31), AbsenceStatus.PENDING);
            existing(devMember, date(2027, 1, 20), date(2027, 2, 10), AbsenceStatus.APPROVED);
            AutoApprovalScope devScope = new AutoApprovalScope(devTeam.getId(), AutoApprovalKind.REQUESTS);

            // when: 스위치가 꺼진 채 처리
            PendingResult off = service.autoApprovePending(pending.getId(), devScope);
            // when: 켠 뒤 처리
            devTeam.changeAutoApproval(true, false);
            PendingResult on = service.autoApprovePending(pending.getId(), devScope);

            // then: 꺼져 있으면 건너뜀, 켜면 겹침 사유로 남김(결재 대기 그대로, 휴가 처리 없음)
            assertThat(off.outcome()).isEqualTo(PendingOutcome.SKIPPED);
            assertThat(on.outcome()).isEqualTo(PendingOutcome.LEFT_PENDING);
            assertThat(on.reason()).contains("직원11 휴직 2027-01-04 ~ 2027-01-31").contains("겹칩니다");
            assertThat(pending.getStatus()).isEqualTo(AbsenceStatus.PENDING);
            verify(leaveRequestService, never()).resolveAbsenceConflicts(any(), any(), any(), any(), any(), any(), any());
        }
    }

    // --- 도우미 ---

    /** 이 직원의 그날 하루 연차(결재 대기) */
    private static LeaveRequest leave(Employee employee, LocalDate day) {
        LeaveType annual = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);
        LeaveRequest request = new LeaveRequest(employee, annual, day, day, BigDecimal.ONE, BigDecimal.ONE,
                day.getYear(), "사유");
        ReflectionTestUtils.setField(request, "id", 500L);
        return request;
    }

    /** 기간 변경(이벤트 로그 문구는 버린다) */
    private AbsenceDtos.Absence changeEnd(Employee by, LeaveOfAbsence absence, LocalDate newEnd) {
        return service.changeEndDate(by.getId(), absence.getId(), newEnd, note -> { });
    }

    private static LocalDate date(int year, int month, int day) {
        return LocalDate.of(year, month, day);
    }

    private Department department(Long id, String name, Department parent) {
        Department department = new Department(name, parent, 0);
        ReflectionTestUtils.setField(department, "id", id);
        return department;
    }

    /** 2020-03-02 입사, 이메일 e{id}@company.com, 이름 직원{id} */
    private Employee employee(Long id, Department department, Role role) {
        Employee employee = Employee.builder()
                .email("e" + id + "@company.com").passwordHash("h").name("직원" + id)
                .department(department).role(role).hireDate(LocalDate.of(2020, 3, 2))
                .build();
        ReflectionTestUtils.setField(employee, "id", id);
        employees.put(id, employee);
        return employee;
    }

    private AbsenceType type(Long id, String name, AbsenceCategory category, boolean countsAsAttendance,
                             Integer maxAmount, AbsenceMaxUnit maxUnit, boolean reasonRequired) {
        AbsenceType type = new AbsenceType(name, category, countsAsAttendance, maxAmount, maxUnit, reasonRequired,
                id.intValue());
        ReflectionTestUtils.setField(type, "id", id);
        lenient().when(typeRepository.findById(id)).thenReturn(Optional.of(type));
        return type;
    }

    private static AbsenceDtos.Apply form(AbsenceType type, LocalDate start, LocalDate end) {
        return form(type, start, end, null);
    }

    private static AbsenceDtos.Apply form(AbsenceType type, LocalDate start, LocalDate end, String reason) {
        return new AbsenceDtos.Apply(type.getId(), start, end, reason);
    }

    /** 이미 있는 육아휴직 기록(주어진 상태) */
    private LeaveOfAbsence existing(Employee employee, LocalDate start, LocalDate end, AbsenceStatus status) {
        return existing(employee, childcare, start, end, status);
    }

    /** 이미 있는 휴직 기록(주어진 종류·상태) */
    private LeaveOfAbsence existing(Employee employee, AbsenceType type, LocalDate start, LocalDate end,
                                    AbsenceStatus status) {
        LeaveOfAbsence a = LeaveOfAbsence.request(employee, type, start, end, null);
        ReflectionTestUtils.setField(a, "status", status);
        long id = 100L + absences.size();
        ReflectionTestUtils.setField(a, "id", id);
        absences.put(id, a);
        return a;
    }
}
