package com.company.leave.absence.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 휴직 기록의 상태 바꾸기와 종류 스냅샷.
 * <ul>
 *   <li>승인·반려·철회는 결재 대기만, 취소·종료일 바꾸기는 승인(확정)만 한다(V38 상태 설명, 결정 3·5)</li>
 *   <li>종류 이름·구분·연차 계산은 신청 시점 값을 남긴다(결정 8: 종류를 나중에 바꿔도 지난 계산은 그대로)</li>
 * </ul>
 * 근거: docs/decisions/2026-11-17-leave-of-absence.md.
 */
@DisplayName("휴직 기록 상태와 스냅샷")
class LeaveOfAbsenceTest {

    private static final LocalDate START = LocalDate.of(2027, 1, 4);
    private static final LocalDate END = LocalDate.of(2027, 1, 31);
    private static final Instant NOW = Instant.parse("2026-10-21T00:00:00Z");

    // 종류를 신청 뒤에 바꿔도 기록은 신청 때 값으로 연차를 계산해야 한다(6단계가 이 스냅샷을 쓴다).
    @Test
    @DisplayName("신청 뒤 종류를 바꿔도 기록의 이름 구분 연차 계산은 그대로다")
    void keepsTypeSnapshot() {
        // given: 출근으로 보는 법정 육아휴직으로 신청
        AbsenceType type = new AbsenceType("육아휴직", AbsenceCategory.STATUTORY, true, 18, AbsenceMaxUnit.MONTHS,
                false, 0);
        LeaveOfAbsence absence = LeaveOfAbsence.request(employee(), type, START, END, null);

        // when: 종류를 약정·비율로 줄임으로 바꿈
        type.update("개인 휴직", AbsenceCategory.CONTRACTUAL, false, null, null, true);

        // then: 기록은 신청 때 값
        assertThat(absence.getTypeName()).isEqualTo("육아휴직");
        assertThat(absence.getCategory()).isEqualTo(AbsenceCategory.STATUTORY);
        assertThat(absence.isCountsAsAttendance()).isTrue();
        assertThat(absence.getStatus()).isEqualTo(AbsenceStatus.PENDING);
    }

    // 결재 대기가 아닌 건을 다시 결재하거나 철회하면 앞선 처리가 없던 일이 된다. 확정 전 휴직은 취소·기간 변경 대상이 아니다.
    @Test
    @DisplayName("상태가 맞지 않으면 승인 철회 취소 종료일 변경을 막는다")
    void guardsTransitionsByStatus() {
        // given: 결재 대기 신청
        LeaveOfAbsence absence = LeaveOfAbsence.request(employee(), type(), START, END, null);

        // when & then: 결재 대기에서는 취소·종료일 변경 불가
        assertInvalidState(() -> absence.cancel(null, NOW, "사유"));
        assertInvalidState(() -> absence.changeEndDate(START));
        // when: 철회
        absence.withdraw();
        // then: 철회 뒤에는 승인·반려·다시 철회 불가
        assertInvalidState(() -> absence.approve(null, NOW, false));
        assertInvalidState(() -> absence.reject(null, NOW, "사유"));
        assertInvalidState(absence::withdraw);
    }

    // 강제 등록은 처음부터 확정이라 바로 취소·조기 복직할 수 있고, 다시 승인할 수는 없다.
    @Test
    @DisplayName("강제 등록은 처음부터 승인이고 바로 취소할 수 있다")
    void registerStartsApproved() {
        // given: 인사관리자가 강제 등록
        Employee hr = employee();
        LeaveOfAbsence absence = LeaveOfAbsence.register(employee(), type(), START, END, null, hr, NOW);

        // then: 승인·강제 등록·결재자 인사관리자, 다시 승인은 불가
        assertThat(absence.getStatus()).isEqualTo(AbsenceStatus.APPROVED);
        assertThat(absence.getKind()).isEqualTo(AbsenceKind.REGISTER);
        assertThat(absence.getDecidedBy()).isSameAs(hr);
        assertInvalidState(() -> absence.approve(hr, NOW, false));
        // when: 취소
        absence.cancel(hr, NOW, "등록 실수");
        // then: 취소 상태
        assertThat(absence.getStatus()).isEqualTo(AbsenceStatus.CANCELLED);
    }

    private static void assertInvalidState(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.ABSENCE_INVALID_STATE);
    }

    private static AbsenceType type() {
        return new AbsenceType("육아휴직", AbsenceCategory.STATUTORY, true, 18, AbsenceMaxUnit.MONTHS, false, 0);
    }

    private static Employee employee() {
        return Employee.builder().email("e@company.com").name("직원").role(Role.EMPLOYEE).build();
    }
}
