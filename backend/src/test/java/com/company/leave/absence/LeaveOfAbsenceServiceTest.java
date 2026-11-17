package com.company.leave.absence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.company.leave.absence.domain.AbsenceCategory;
import com.company.leave.absence.domain.AbsenceKind;
import com.company.leave.absence.domain.AbsenceMaxUnit;
import com.company.leave.absence.domain.AbsenceStatus;
import com.company.leave.absence.domain.AbsenceType;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.absence.dto.AbsenceDtos;
import com.company.leave.absence.repository.AbsenceTypeRepository;
import com.company.leave.absence.repository.LeaveOfAbsenceRepository;
import com.company.leave.audit.AuditService;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.EmployeeService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.leave.ApprovalRouting;
import com.company.leave.leave.TestClock;
import com.company.leave.leave.repository.LeaveRequestRepository;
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
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 휴직 신청·결재·강제 등록·조기 복직·취소 규칙.
 * <ul>
 *   <li>최대 기간은 한 번 신청의 상한이다: 일 N 이면 달력일 N일, 개월 N 이면 시작일부터 N개월(결정 2)</li>
 *   <li>사원은 오늘부터, 인사관리자 강제 등록은 지난 날짜도 된다. 둘 다 입사일 전은 안 된다(결정 3·4)</li>
 *   <li>사유는 종류가 "사유 필수"일 때만 필수, 공백만 있으면 없는 것으로 본다(결정 3)</li>
 *   <li>한 사람의 결재 대기·확정 휴직끼리 겹칠 수 없다. 맞닿는 것과 반려·철회·취소된 휴직은 된다(결정 6)</li>
 *   <li>결재는 연차와 똑같다: 결재 팀장·인사관리자가 결재하고, 부서 자동 승인을 따른다(결정 3, {@link ApprovalRouting})</li>
 *   <li>조기 복직은 종료일을 앞당기기만 한다(연장은 아직 없음), 취소는 사유 필수(결정 5)</li>
 *   <li>휴직 목록은 휴가 목록과 같은 범위: 인사관리자는 전 직원, 팀장은 맡은 직원만, 맡은 부서가 없으면 빈 목록
 *       (2026-11-17 사용자 요청, LeaveRequestService.search 와 같은 판단)</li>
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
                new ApprovalRouting(employeeService, departmentRepository), messenger, auditService, TestClock.CLOCK);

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

        // 최대 기간을 비운 종류(업무상 재해)는 10년 가까운 기간도 막지 않는다.
        @Test
        @DisplayName("최대 기간이 없는 종류는 긴 기간도 신청할 수 있다")
        void noLimitWhenTypeHasNoMax() {
            // when: 2027-01-04 ~ 2036-12-31
            AbsenceDtos.Absence res = service.apply(devMember.getId(),
                    form(workInjury, JAN_4, LocalDate.of(2036, 12, 31)));

            // then: 접수
            assertThat(res.status()).isEqualTo(AbsenceStatus.PENDING);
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

        // 사원은 오늘부터 신청한다. 지난 날짜는 인사관리자 강제 등록으로만 넣는다(결정 3·4).
        @Test
        @DisplayName("사원은 어제부터 신청할 수 없지만 인사관리자는 어제부터 등록할 수 있다")
        void employeeCannotStartYesterdayButHrCanRegister() {
            // given: 어제 2026-10-20
            LocalDate yesterday = TODAY.minusDays(1);

            // when & then: 사원 신청은 막힘
            assertThatThrownBy(() -> service.apply(devMember.getId(), form(childcare, yesterday, JAN_4)))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("오늘부터");
            // when: 인사관리자 강제 등록
            AbsenceDtos.Absence registered = service.register(hrAdmin.getId(),
                    new AbsenceDtos.Register(devMember.getId(), childcare.getId(), yesterday, JAN_4, null));
            // then: 바로 승인, 강제 등록 표시, 등록한 인사관리자가 결재자
            assertThat(registered.status()).isEqualTo(AbsenceStatus.APPROVED);
            assertThat(registered.kind()).isEqualTo(AbsenceKind.REGISTER);
            assertThat(registered.decidedByName()).isEqualTo(hrAdmin.getName());
        }

        // 입사일 전 휴직은 사원 신청·강제 등록 모두 막는다(결정 4 "입사일 전은 안 된다").
        @Test
        @DisplayName("입사일 전에 시작하는 휴직은 신청도 강제 등록도 안 된다")
        void startBeforeHireDateRejectedForBoth() {
            // given: 2026-11-02 입사 예정인 신입
            Employee newcomer = employee(12L, devTeam, Role.EMPLOYEE);
            ReflectionTestUtils.setField(newcomer, "hireDate", LocalDate.of(2026, 11, 2));
            LocalDate dayBefore = LocalDate.of(2026, 11, 1);

            // when & then: 사원 신청 막힘(입사일 안내)
            assertThatThrownBy(() -> service.apply(newcomer.getId(), form(childcare, dayBefore, JAN_4)))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("입사일(2026-11-02)");
            // when & then: 강제 등록도 막힘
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
    @DisplayName("조기 복직과 취소")
    class ShortenAndCancel {

        // 조기 복직은 종료일을 앞당기기만 한다. 같은 날·늦은 날(연장, 아직 없음)·시작일 전은 막는다(결정 5).
        @Test
        @DisplayName("새 종료일이 지금과 같거나 늦거나 시작일 전이면 막는다")
        void shortenRejectsSameLaterOrBeforeStart() {
            // given: 01-04 ~ 01-31 확정
            LeaveOfAbsence absence = existing(devMember, JAN_4, LocalDate.of(2027, 1, 31), AbsenceStatus.APPROVED);

            // when & then: 같은 날
            assertThatThrownBy(() -> service.shortenEnd(hrAdmin.getId(), absence.getId(), LocalDate.of(2027, 1, 31)))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("같습니다");
            // when & then: 늦은 날(연장)
            assertThatThrownBy(() -> service.shortenEnd(hrAdmin.getId(), absence.getId(), LocalDate.of(2027, 2, 1)))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("연장은 아직");
            // when & then: 시작일 전
            assertThatThrownBy(() -> service.shortenEnd(hrAdmin.getId(), absence.getId(), JAN_4.minusDays(1)))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("시작일(2027-01-04)");
            // then: 기간은 그대로
            assertThat(absence.getEndDate()).isEqualTo(LocalDate.of(2027, 1, 31));
        }

        // 시작일 당일까지 앞당기는 것(하루 휴직)이 가장 짧은 조기 복직이다. 경계값이 막히면 안 된다.
        @Test
        @DisplayName("종료일을 시작일까지 앞당기면 조기 복직된다")
        void shortenToStartDateWorks() {
            // given: 01-04 ~ 01-31 확정
            LeaveOfAbsence absence = existing(devMember, JAN_4, LocalDate.of(2027, 1, 31), AbsenceStatus.APPROVED);

            // when: 종료일을 01-04 로
            AbsenceDtos.Absence res = service.shortenEnd(hrAdmin.getId(), absence.getId(), JAN_4);

            // then: 01-04 하루, 본인에게 안내(이전 종료일 01-31)
            assertThat(res.endDate()).isEqualTo(JAN_4);
            assertThat(res.days()).isEqualTo(1);
            verify(messenger).shortened(any(), eq(hrAdmin), eq(LocalDate.of(2027, 1, 31)));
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

    // --- 도우미 ---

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

    /** 이미 있는 휴직 기록(주어진 상태) */
    private LeaveOfAbsence existing(Employee employee, LocalDate start, LocalDate end, AbsenceStatus status) {
        LeaveOfAbsence a = LeaveOfAbsence.request(employee, childcare, start, end, null);
        ReflectionTestUtils.setField(a, "status", status);
        long id = 100L + absences.size();
        ReflectionTestUtils.setField(a, "id", id);
        absences.put(id, a);
        return a;
    }
}
