package com.company.leave.department;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.department.domain.Department;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * {@link Department#selfAndAncestors}: 자기 부서부터 최상위까지 위로 올라가는 목록. 결재 팀장 찾기·리포트 부서 경로가 쓴다.
 * <p>부서 고리(A ↔ B)가 있어도 지나온 부서에서 멈춰야 한다. 근거: SEC-M3(docs/decisions/2026-10-14-security-review.md),
 * docs/developer/developer-guide.md 17장(부서 이동). 실제 DB 의 고리에서 하위 부서 조회·이동을 보는 테스트는
 * DepartmentMoveConcurrencyIntegrationTest.
 */
@DisplayName("자신부터 최상위까지의 부서")
class DepartmentSelfAndAncestorsTest {

    // 결재 요청은 소속 부서부터 위로 올라가며 처음 만나는 부서장에게 간다(정책 6장). 순서가 틀리면 엉뚱한 결재자가 된다.
    @Test
    @DisplayName("자신부터 최상위까지 차례로 돌려준다")
    void returnsSelfThenAncestorsUpToTop() {
        // given: 본사 › 연구소 › 개발팀
        Department headOffice = department(1L, "본사", null);
        Department lab = department(2L, "연구소", headOffice);
        Department devTeam = department(3L, "개발팀", lab);

        // when & then: 개발팀 → 개발팀·연구소·본사 순서, 최상위는 자기 하나
        assertThat(devTeam.selfAndAncestors()).containsExactly(devTeam, lab, headOffice);
        assertThat(headOffice.selfAndAncestors()).containsExactly(headOffice);
    }

    // SEC-M3: 동시 이동으로 생기던 A ↔ B 고리. 고치기 전에 생긴 고리가 DB 에 남아 있을 수 있고, 리포트 부서 경로·결재 팀장
    // 찾기가 상위로 올라가므로 getParent() 를 그대로 따라가면 끝나지 않는다.
    @Test
    @DisplayName("서로를 상위로 가리키는 고리가 있으면 지나온 부서에서 멈춘다")
    void stopsAtVisitedDepartmentOnMutualParentCycle() {
        // given: A 의 상위는 B, B 의 상위는 A
        Department a = department(1L, "A", null);
        Department b = department(2L, "B", a);
        a.moveTo(b);

        // when & then: 어느 쪽에서 시작해도 두 부서를 한 번씩만 돌려주고 멈춘다
        assertThat(a.selfAndAncestors()).containsExactly(a, b);
        assertThat(b.selfAndAncestors()).containsExactly(b, a);
    }

    // 시작 부서가 고리 밖(고리 아래 하위 부서)이어도 멈춰야 한다. 시작 부서만 기억하면 여기서 무한 반복한다.
    @Test
    @DisplayName("위쪽에서 고리가 생겨도 멈춘다")
    void stopsOnCycleHigherUp() {
        // given: C › B ↔ A (C 의 상위 B, B 와 A 가 서로 상위)
        Department a = department(1L, "A", null);
        Department b = department(2L, "B", a);
        Department c = department(3L, "C", b);
        a.moveTo(b);

        // when & then: C → C·B·A 에서 멈춘다
        assertThat(c.selfAndAncestors()).containsExactly(c, b, a);
    }

    // 지나온 부서를 id 로만 기억하면 id 가 모두 null 인 새 부서들을 같은 부서로 보고 너무 일찍 멈추거나, 고리에서 멈추지 못한다.
    @Test
    @DisplayName("저장 전이라 id가 없는 부서는 객체로 구분한다")
    void distinguishesUnsavedDepartmentsWithoutIdByIdentity() {
        // given: id 없는 본사 › 개발팀
        Department headOffice = new Department("본사", null, 0);
        Department devTeam = new Department("개발팀", headOffice, 0);

        // when & then: 둘 다 돌려준다(같은 null id 라고 본사를 빼지 않음)
        assertThat(devTeam.selfAndAncestors()).containsExactly(devTeam, headOffice);

        // when: 본사를 개발팀 아래로 옮겨 고리를 만든다 / then: 두 부서에서 멈춘다
        headOffice.moveTo(devTeam);
        assertThat(devTeam.selfAndAncestors()).containsExactly(devTeam, headOffice);
    }

    /** 상위 부서를 가진 부서를 id 를 붙여 만든다. */
    private static Department department(Long id, String name, Department parent) {
        Department d = new Department(name, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }
}
