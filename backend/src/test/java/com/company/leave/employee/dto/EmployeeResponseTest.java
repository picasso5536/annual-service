package com.company.leave.employee.dto;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 사용자 응답의 계정 상태 칸(사용자 수정 창의 상태 배지, UI 테스트 S03-23).
 * <p>지키는 규칙: 퇴사자는 퇴사일을 싣고 휴직 기간은 싣지 않는다(퇴사가 휴직보다 먼저,
 * docs/decisions/2026-11-17-leave-of-absence.md 결정 9). 재직자는 퇴사일이 없다.
 */
@DisplayName("사용자 응답의 계정 상태")
class EmployeeResponseTest {

    private static final EmployeeResponse.Absence ABSENCE =
            new EmployeeResponse.Absence(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31));

    // 수정 창은 "퇴사 · 퇴사일 …"을 보여 주므로 퇴사자에게는 퇴사일이 와야 하고, 휴직 기록이 있어도 휴직으로 보이면 안 된다.
    @Test
    @DisplayName("퇴사자는 퇴사일을 싣고 휴직 기간은 비운다")
    void resignedCarriesResignedDateWithoutAbsence() {
        // given: 9월 30일 퇴사한 사원
        Employee e = employee();
        e.resign(LocalDate.of(2026, 9, 30));

        // when: 휴직 기간과 함께 응답을 만든다
        EmployeeResponse response = EmployeeResponse.from(e, ABSENCE);

        // then: 퇴사일 2026-09-30, 휴직 없음
        assertThat(response.resignedDate()).isEqualTo(LocalDate.of(2026, 9, 30));
        assertThat(response.absence()).isNull();
    }

    // 재직자에게 퇴사일이 실리면 화면이 퇴사로 잘못 읽을 수 있다. 휴직 중인 재직자는 휴직 기간만 실린다.
    @Test
    @DisplayName("재직자는 퇴사일이 없고 휴직 기간은 그대로 싣는다")
    void activeHasNoResignedDate() {
        // given: 재직 중인 사원
        Employee e = employee();

        // when: 휴직 기간과 함께 응답을 만든다
        EmployeeResponse response = EmployeeResponse.from(e, ABSENCE);

        // then: 퇴사일 없음, 휴직 기간 그대로
        assertThat(response.resignedDate()).isNull();
        assertThat(response.absence()).isEqualTo(ABSENCE);
    }

    private static Employee employee() {
        Employee e = Employee.builder().email("emp@company.com").name("박사원").passwordHash("hash")
                .hireDate(LocalDate.of(2024, 1, 1)).role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(e, "id", 30L);
        return e;
    }
}
