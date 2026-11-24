package com.company.leave.employee.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.employee.repository.EmployeeRepositoryImpl.ShownStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 사용자 관리 검색창에서 상태 단어가 어느 화면 상태에 맞는지({@code EmployeeRepositoryImpl.shownStatusesMatching}).
 * 상태 칸은 재직 · 휴직 · 퇴사로 보이고(휴직 = 재직 중 오늘 확정된 휴직 기간 안), 검색어도 이 표시 이름으로 맞춘다.
 * 실제 조건은 휴직이면 "DB 재직 + 오늘 휴직자 집합 안", 재직이면 "DB 재직 + 그 집합 밖"이다(DB 로 확인하는 것은
 * {@code EmployeeSearchIntegrationTest}).
 * <p>근거: docs/decisions/2026-11-17-leave-of-absence.md 결정 9.
 */
@DisplayName("사용자 검색어의 상태 단어")
class EmployeeStatusKeywordTest {

    // 고친 버그: "휴직"은 어떤 상태에도 맞지 않아 휴직자를 찾지 못했다. 이제 휴직 한 가지에만 맞는다.
    @Test
    @DisplayName("\"휴직\"은 휴직에만, \"재직\"은 재직에만, \"퇴사\"는 퇴사에만 맞는다")
    void matchesEachShownStatusByItsLabel() {
        // when & then: 표시 이름 그대로 친 단어는 그 상태 하나에만 맞는다
        assertThat(EmployeeRepositoryImpl.shownStatusesMatching("휴직")).containsExactly(ShownStatus.ON_ABSENCE);
        assertThat(EmployeeRepositoryImpl.shownStatusesMatching("재직")).containsExactly(ShownStatus.ACTIVE);
        assertThat(EmployeeRepositoryImpl.shownStatusesMatching("퇴사")).containsExactly(ShownStatus.RESIGNED);
    }

    // 부분 일치라 "직"은 재직과 휴직 둘 다에 맞는다: 이때는 휴직자를 빼지 않고 재직자 전체가 맞아야 한다(조건이 둘을 합친다).
    @Test
    @DisplayName("\"직\"처럼 두 이름에 들어 있는 단어는 재직과 휴직 둘 다에 맞고, 상태와 상관없는 단어는 어디에도 맞지 않는다")
    void partialWordMatchesBothActiveAndOnAbsence() {
        // when & then: "직"은 재직·휴직, "개발"은 없음
        assertThat(EmployeeRepositoryImpl.shownStatusesMatching("직"))
                .containsExactlyInAnyOrder(ShownStatus.ACTIVE, ShownStatus.ON_ABSENCE);
        assertThat(EmployeeRepositoryImpl.shownStatusesMatching("개발")).isEmpty();
    }
}
