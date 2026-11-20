package com.company.leave.employee.mailcc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.absence.AbsenceFixtures;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.TestClock;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 휴가 메일 참조 받는 사람: 고른 사람이 있으면 그 사람들, 없으면 재직자 전원(본인·관리 전용 계정·퇴사자 제외).
 * 담당 팀장과 처리한 사람은 뺀다(결과 메일을 이미 받거나 직접 처리함).
 * 직원: 신청자 1, 팀장 2, 동료 3·4, 퇴사자 5, 관리 전용 계정 9.
 * <p>근거: docs/policy/policy-overview.md 8-1장(휴가 메일 참조), docs/decisions/2026-10-20-auto-approval-and-mail-cc.md
 * (참조 미선택 = 재직자 전원).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("휴가 메일 참조 받는 사람")
class MailCcServiceTest {

    @Mock private MailCcRepository repository;
    @Mock private EmployeeRepository employeeRepository;

    private MailCcService service;
    private Employee applicant;
    private Employee teamLead;
    private Employee colleague3;
    private Employee colleague4;
    private Employee resigned;
    private Employee adminAccount;

    /** 위 여섯 명을 만들고, 재직자 조회와 ID 목록 조회가 이 메모리 목록에서 답하게 한다. */
    @BeforeEach
    void setUp() {
        service = new MailCcService(repository, employeeRepository);
        applicant = employee(1L, "a@company.com");
        teamLead = employee(2L, "lead@company.com");
        colleague3 = employee(3L, "c@company.com");
        colleague4 = employee(4L, "d@company.com");
        resigned = employee(5L, "gone@company.com");
        ReflectionTestUtils.setField(resigned, "status", EmployeeStatus.RESIGNED);
        adminAccount = Employee.builder().email("admin").passwordHash("h").name("관리자").role(Role.SYSTEM_ADMIN)
                .systemAccount(true).build();
        ReflectionTestUtils.setField(adminAccount, "id", 9L);
        List<Employee> everyone = List.of(applicant, teamLead, colleague3, colleague4, resigned, adminAccount);
        Map<Long, Employee> byId = everyone.stream().collect(Collectors.toMap(Employee::getId, Function.identity()));
        lenient().when(employeeRepository.findByStatus(EmployeeStatus.ACTIVE))
                .thenReturn(everyone.stream().filter(Employee::isActive).toList());
        lenient().when(employeeRepository.findAllById(any())).thenAnswer(inv -> {
            Iterable<Long> ids = inv.getArgument(0);
            List<Employee> found = new java.util.ArrayList<>();
            ids.forEach(id -> {
                if (byId.containsKey(id)) {
                    found.add(byId.get(id));
                }
            });
            return found;
        });
    }

    // chosen=true 여야 "동료에게 종류 숨기기" 종류도 가리지 않고 그대로 보여 준다(정책 8-1장).
    @Test
    @DisplayName("고른 사람이 있으면 그 사람들에게만 보낸다")
    void sendsOnlyToSelectedRecipients() {
        // given: 신청자가 동료4 만 고름
        when(repository.findCcIds(1L)).thenReturn(List.of(4L));

        // when: 받는 사람 계산(뺄 사람 없음)
        MailCcService.Recipients r = service.recipientsFor(applicant, Set.of());

        // then: 직접 고름 표시, 동료4 만
        assertThat(r.chosen()).isTrue();
        assertThat(r.people()).containsExactly(colleague4);
    }

    // 기본값이 "전원"이라 범위가 넓다. 본인·admin(메일 주소 없음)·퇴사자가 섞이면 받을 필요 없는 사람에게 휴가 정보가 간다.
    @Test
    @DisplayName("고르지 않으면 재직자 전원에게 보내고 본인 관리 계정 퇴사자는 뺀다")
    void sendsToAllActiveExceptSelfAdminAndResignedWhenNoneSelected() {
        // given: 신청자가 아무도 고르지 않음
        when(repository.findCcIds(1L)).thenReturn(List.of());

        // when: 받는 사람 계산
        MailCcService.Recipients r = service.recipientsFor(applicant, Set.of());

        // then: 전원 표시, 팀장·동료3·동료4
        assertThat(r.chosen()).isFalse();
        assertThat(r.people()).containsExactly(teamLead, colleague3, colleague4);
    }

    // 퇴사자 행은 지우지 않고 조회 때 뺀다(복직하면 다시 받음). 남은 사람이 없으면 "고르지 않음"과 같아야 한다(정책 8-1장).
    @Test
    @DisplayName("고른 사람이 모두 퇴사했으면 재직자 전원으로 돌아간다")
    void fallsBackToAllActiveWhenAllSelectedResigned() {
        // given: 신청자가 고른 사람은 퇴사자 5번뿐
        when(repository.findCcIds(1L)).thenReturn(List.of(5L));

        // when: 받는 사람 계산
        MailCcService.Recipients r = service.recipientsFor(applicant, Set.of());

        // then: 전원으로 돌아가고, 내 설정 화면에서도 빈 목록으로 보인다
        assertThat(r.chosen()).isFalse();
        assertThat(r.people()).containsExactly(teamLead, colleague3, colleague4);
        assertThat(service.selected(1L)).isEmpty(); // 화면에도 비어 보여 "전체에게 보냄"과 맞는다
    }

    // 담당 팀장은 결과 메일을, 처리한 사람은 자기가 한 일이라 참조 메일까지 받으면 같은 내용이 두 번 간다.
    @Test
    @DisplayName("담당 팀장과 처리한 사람은 빼서 중복으로 보내지 않는다")
    void excludesLeadAndActorToAvoidDuplicates() {
        // given: 신청자가 아무도 고르지 않음
        when(repository.findCcIds(1L)).thenReturn(List.of());

        // when & then: 팀장(2)·처리자(3)를 빼면 동료4 만
        assertThat(service.recipientsFor(applicant, Set.of(2L, 3L)).people()).containsExactly(colleague4);
    }

    // 틀리기 쉬운 순서: "누구에게 보낼지"를 정한 뒤에 빼야 한다. 먼저 빼면 빈 목록이 "고르지 않음"으로 보여 전원에게 가 버린다.
    @Test
    @DisplayName("고른 사람이 담당 팀장뿐이면 전원으로 넓히지 않고 아무에게도 보내지 않는다")
    void sendsNobodyWhenOnlySelectedIsLead() {
        // given: 신청자가 담당 팀장(2)만 고름
        when(repository.findCcIds(1L)).thenReturn(List.of(2L));

        // when: 담당 팀장을 빼고 받는 사람 계산
        MailCcService.Recipients r = service.recipientsFor(applicant, Set.of(2L));

        // then: 직접 고른 상태 그대로, 받는 사람 없음
        assertThat(r.chosen()).isTrue();
        assertThat(r.people()).isEmpty();
    }

    // 화면에 보이는 후보와 저장 때 받아 주는 사람이 같아야, 고를 수 있게 보인 사람을 저장에서 거절하는 일이 없다.
    @Test
    @DisplayName("고를 수 있는 사람은 재직자에서 본인과 관리 계정을 뺀 사람이다")
    void selectableAreActiveExceptSelfAndAdmin() {
        // when & then: 신청자 1번의 후보는 팀장·동료3·동료4(퇴사자·admin·본인 제외)
        assertThat(service.candidates(1L)).extracting(MailCcService.Person::id).containsExactlyInAnyOrder(2L, 3L, 4L);
    }

    // 같은 사람을 두 번 보내면 DB 기본 키 위반(500)이 난다. 저장 전에 중복을 없애야 한다.
    @Test
    @DisplayName("저장하면 통째로 바꾸고 빈 목록이면 전체에게 보내는 기본으로 돌아간다")
    void saveReplacesAllAndEmptyListRestoresDefault() {
        // when: 3·4·3 저장 / then: 중복을 뺀 3·4 로 통째로 바꾼다
        service.save(1L, List.of(3L, 4L, 3L));
        verify(repository).replace(eq(1L), eq(new java.util.LinkedHashSet<>(List.of(3L, 4L))));

        // when: 빈 목록 저장 / then: 빈 목록으로 바꾼다(전원에게 보내는 기본)
        service.save(1L, List.of());
        verify(repository).replace(eq(1L), eq(Set.of()));
    }

    // 화면 후보 밖의 ID 를 API 로 직접 보내도 받아 주면 안 된다. 하나라도 섞이면 전체를 저장하지 않는다.
    @Test
    @DisplayName("본인 퇴사자 관리 계정 없는 직원은 고를 수 없다")
    void cannotSelectSelfResignedAdminOrMissingEmployee() {
        // when & then: 본인 → "본인" 안내, 정상 3번과 함께 퇴사자·admin·없는 99번 → "고를 수 없는 직원" 안내, 저장은 한 번도 없음
        assertThatThrownBy(() -> service.save(1L, List.of(1L))).isInstanceOf(BusinessException.class)
                .hasMessageContaining("본인");
        for (Long id : List.of(5L, 9L, 99L)) {
            assertThatThrownBy(() -> service.save(1L, List.of(3L, id))).isInstanceOf(BusinessException.class)
                    .hasMessageContaining("고를 수 없는 직원");
        }
        verify(repository, never()).replace(anyLong(), anyCollection());
    }

    // 한 사람당 상한(200명)이 없으면 아주 긴 목록 하나로 DB 조회·저장을 크게 만들 수 있다.
    @Test
    @DisplayName("너무 많이 고르면 저장하지 않는다")
    void rejectsTooManySelections() {
        // given: 상한보다 한 명 많은 ID(100번부터 201개)
        Collection<Long> many = java.util.stream.LongStream.rangeClosed(100, 100 + MailCcService.MAX_SELECTED)
                .boxed().toList();

        // when & then: 인원 상한 안내로 거부되고 저장하지 않는다(없는 직원 ID 라서 "고를 수 없는 직원" 거부로 통과하지 않게 문구까지 본다)
        assertThatThrownBy(() -> service.save(1L, many)).isInstanceOf(BusinessException.class)
                .hasMessage("참조는 " + MailCcService.MAX_SELECTED + "명까지 고를 수 있습니다.");
        verify(repository, never()).replace(anyLong(), anyCollection());
    }

    // 휴직 일정 공유는 휴가와 달리 직접 고른 사람에게만 간다(2026-11-19 사용자 결정). 고르지 않았는데 전원에게 가면
    // 휴직 사실이 회사 전체에 알려진다.
    @Test
    @DisplayName("휴직 일정 공유는 아무도 고르지 않았으면 아무에게도 보내지 않는다")
    void absenceRecipientsAreEmptyWhenNoneSelected() {
        // given: 신청자가 아무도 고르지 않음
        when(repository.findCcIds(1L)).thenReturn(List.of());

        // when: 휴직 일정 공유 받는 사람
        List<Employee> people = service.chosenRecipientsFor(applicant, Set.of());

        // then: 재직자 전원으로 넓히지 않고 빈 목록
        assertThat(people).isEmpty();
    }

    // 고른 사람 중 퇴사자는 빼고, 본인과 처리한 사람(exclude)도 뺀다. 고른 사람이 모두 빠져도 전원으로 넓히지 않는다.
    @Test
    @DisplayName("휴직 일정 공유는 고른 사람에서 퇴사자 본인 처리한 사람을 뺀다")
    void absenceRecipientsAreChosenMinusResignedSelfAndExcluded() {
        // given: 팀장2·동료3·동료4·퇴사자5 를 고름
        when(repository.findCcIds(1L)).thenReturn(List.of(2L, 3L, 4L, 5L));

        // when: 처리한 사람이 팀장2
        List<Employee> people = service.chosenRecipientsFor(applicant, Set.of(2L));

        // then: 동료3·동료4 만
        assertThat(people).containsExactly(colleague3, colleague4);
        // when: 동료3·동료4 도 빼면
        List<Employee> none = service.chosenRecipientsFor(applicant, Set.of(2L, 3L, 4L));
        // then: 전원으로 넓히지 않고 빈 목록
        assertThat(none).isEmpty();
    }

    // 휴직 결정 7: 휴직 중인 사람은 로그인할 수 없다. 고른 참조자든 "재직자 전원"이든 오늘 휴직 중이면 휴가 안내를 받지 않는다.
    // 고른 사람은 목록에 남아 휴직이 끝나면 다시 받는다.
    @Test
    @DisplayName("오늘 휴직 중인 사람은 고른 참조자여도 재직자 전원이어도 휴가 안내에서 빠진다")
    void employeeOnAbsenceTodayIsSkippedForChosenAndAllActive() {
        // given: 동료3 이 오늘을 덮는 확정 휴직 중인 서비스, 신청자는 동료3·동료4 를 고름
        LocalDate today = LocalDate.now(TestClock.CLOCK);
        MailCcService withAbsences = new MailCcService(repository, employeeRepository,
                AbsenceFixtures.lookup(List.of(AbsenceFixtures.approved(colleague3, today, today.plusDays(30))),
                        TestClock.CLOCK));
        when(repository.findCcIds(1L)).thenReturn(List.of(3L, 4L));

        // when: 고른 사람 기준 받는 사람
        MailCcService.Recipients chosen = withAbsences.recipientsFor(applicant, Set.of());

        // then: 직접 고름 그대로, 동료4 만
        assertThat(chosen.chosen()).isTrue();
        assertThat(chosen.people()).containsExactly(colleague4);

        // when: 다른 신청자(팀장2)가 아무도 고르지 않음 → 재직자 전원
        when(repository.findCcIds(2L)).thenReturn(List.of());
        MailCcService.Recipients all = withAbsences.recipientsFor(teamLead, Set.of());

        // then: 전원에서도 휴직 중인 동료3 은 빠진다
        assertThat(all.people()).containsExactly(applicant, colleague4);
        // then: 휴직 일정 공유(고른 사람만)에서도 빠진다
        assertThat(withAbsences.chosenRecipientsFor(applicant, Set.of())).containsExactly(colleague4);
    }

    /** 재직 중인 사원 한 명. */
    private static Employee employee(Long id, String email) {
        Employee e = Employee.builder().email(email).passwordHash("h").name("직원" + id).role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
