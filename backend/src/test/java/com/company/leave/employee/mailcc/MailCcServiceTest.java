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

import com.company.leave.common.exception.BusinessException;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 휴가 메일 참조 받는 사람: 고른 사람이 있으면 그 사람들, 없으면 재직자 전원(본인·관리 전용 계정·퇴사자 제외).
 * 담당 팀장과 처리한 사람은 뺀다(결과 메일을 이미 받거나 직접 처리함).
 * 직원: 신청자 1, 팀장 2, 동료 3·4, 퇴사자 5, 관리 전용 계정 9.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("휴가 메일 참조 받는 사람")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class MailCcServiceTest {

    @Mock private MailCcRepository repository;
    @Mock private EmployeeRepository employeeRepository;

    private MailCcService service;
    private Employee 신청자;
    private Employee 팀장;
    private Employee 동료3;
    private Employee 동료4;
    private Employee 퇴사자;
    private Employee 관리계정;

    @BeforeEach
    void setUp() {
        service = new MailCcService(repository, employeeRepository);
        신청자 = 직원(1L, "a@company.com");
        팀장 = 직원(2L, "lead@company.com");
        동료3 = 직원(3L, "c@company.com");
        동료4 = 직원(4L, "d@company.com");
        퇴사자 = 직원(5L, "gone@company.com");
        ReflectionTestUtils.setField(퇴사자, "status", EmployeeStatus.RESIGNED);
        관리계정 = Employee.builder().email("admin").passwordHash("h").name("관리자").role(Role.SYSTEM_ADMIN)
                .systemAccount(true).build();
        ReflectionTestUtils.setField(관리계정, "id", 9L);
        List<Employee> 모두 = List.of(신청자, 팀장, 동료3, 동료4, 퇴사자, 관리계정);
        Map<Long, Employee> byId = 모두.stream().collect(Collectors.toMap(Employee::getId, Function.identity()));
        lenient().when(employeeRepository.findByStatus(EmployeeStatus.ACTIVE))
                .thenReturn(모두.stream().filter(Employee::isActive).toList());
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

    @Test
    void 고른_사람이_있으면_그_사람들에게만_보낸다() {
        when(repository.findCcIds(1L)).thenReturn(List.of(4L));

        MailCcService.Recipients r = service.recipientsFor(신청자, Set.of());

        assertThat(r.chosen()).isTrue();
        assertThat(r.people()).containsExactly(동료4);
    }

    @Test
    void 고르지_않으면_재직자_전원에게_보내고_본인_관리_계정_퇴사자는_뺀다() {
        when(repository.findCcIds(1L)).thenReturn(List.of());

        MailCcService.Recipients r = service.recipientsFor(신청자, Set.of());

        assertThat(r.chosen()).isFalse();
        assertThat(r.people()).containsExactly(팀장, 동료3, 동료4);
    }

    @Test
    void 고른_사람이_모두_퇴사했으면_재직자_전원으로_돌아간다() {
        when(repository.findCcIds(1L)).thenReturn(List.of(5L));

        MailCcService.Recipients r = service.recipientsFor(신청자, Set.of());

        assertThat(r.chosen()).isFalse();
        assertThat(r.people()).containsExactly(팀장, 동료3, 동료4);
        assertThat(service.selected(1L)).isEmpty(); // 화면에도 비어 보여 "전체에게 보냄"과 맞는다
    }

    @Test
    void 담당_팀장과_처리한_사람은_빼서_중복으로_보내지_않는다() {
        when(repository.findCcIds(1L)).thenReturn(List.of());

        assertThat(service.recipientsFor(신청자, Set.of(2L, 3L)).people()).containsExactly(동료4);
    }

    @Test
    void 고른_사람이_담당_팀장뿐이면_전원으로_넓히지_않고_아무에게도_보내지_않는다() {
        when(repository.findCcIds(1L)).thenReturn(List.of(2L));

        MailCcService.Recipients r = service.recipientsFor(신청자, Set.of(2L));

        assertThat(r.chosen()).isTrue();
        assertThat(r.people()).isEmpty();
    }

    @Test
    void 고를_수_있는_사람은_재직자에서_본인과_관리_계정을_뺀_사람이다() {
        assertThat(service.candidates(1L)).extracting(MailCcService.Person::id).containsExactlyInAnyOrder(2L, 3L, 4L);
    }

    @Test
    void 저장하면_통째로_바꾸고_빈_목록이면_전체에게_보내는_기본으로_돌아간다() {
        service.save(1L, List.of(3L, 4L, 3L));
        verify(repository).replace(eq(1L), eq(new java.util.LinkedHashSet<>(List.of(3L, 4L))));

        service.save(1L, List.of());
        verify(repository).replace(eq(1L), eq(Set.of()));
    }

    @Test
    void 본인_퇴사자_관리_계정_없는_직원은_고를_수_없다() {
        assertThatThrownBy(() -> service.save(1L, List.of(1L))).isInstanceOf(BusinessException.class)
                .hasMessageContaining("본인");
        for (Long id : List.of(5L, 9L, 99L)) {
            assertThatThrownBy(() -> service.save(1L, List.of(3L, id))).isInstanceOf(BusinessException.class)
                    .hasMessageContaining("고를 수 없는 직원");
        }
        verify(repository, never()).replace(anyLong(), anyCollection());
    }

    @Test
    void 너무_많이_고르면_저장하지_않는다() {
        Collection<Long> many = java.util.stream.LongStream.rangeClosed(100, 100 + MailCcService.MAX_SELECTED)
                .boxed().toList();

        assertThatThrownBy(() -> service.save(1L, many)).isInstanceOf(BusinessException.class);
        verify(repository, never()).replace(anyLong(), anyCollection());
    }

    private static Employee 직원(Long id, String email) {
        Employee e = Employee.builder().email(email).passwordHash("h").name("직원" + id).role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
