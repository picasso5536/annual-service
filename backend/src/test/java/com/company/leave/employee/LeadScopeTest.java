package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.department.domain.Department;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 팀장이 맡은 사람의 범위({@link LeadScope}): 맡은 부서(하위 포함)에 소속(동시 소속 포함)되고, 그 팀장보다 위에 있지 않은 사람.
 * "위에 있는 사람" = 맡은 부서의 상위 부서 가운데 범위 밖 부서의 팀장. 휴가 결재·잔액 조회·결재함·팀원 현황·사용자 조회·리포트가
 * 모두 이 판단을 쓴다.
 * <p>근거: docs/decisions/2026-10-28-security-review.md M2(연구소장이 손자 팀을 함께 맡으면 그 사이 플랫폼실장이 연구소장의
 * 휴가를 결재·조회함), docs/policy/policy-overview.md 6장 "결재".
 * 조직: 회사(대표) ⊃ 연구소(연구소장) ⊃ 플랫폼실(실장) ⊃ 개발1파트(연구소장이 함께 맡음), 개발2파트(파트장).
 */
@DisplayName("팀장이 맡은 사람의 범위")
class LeadScopeTest {

    private Department 회사;
    private Department 연구소;
    private Department 플랫폼실;
    private Department 개발1파트;
    private Department 개발2파트;
    private Employee 대표;
    private Employee 연구소장;
    private Employee 실장;
    private Employee 파트장;
    private Employee 개발1파트원;

    /** 부서 ID → 그 부서와 하위 부서 ID(DepartmentRepository.findSubtreeIds 대신) */
    private final Map<Long, List<Long>> subtrees = Map.of(
            1L, List.of(1L, 2L, 3L, 4L, 5L),
            2L, List.of(2L, 3L, 4L, 5L),
            3L, List.of(3L, 4L, 5L),
            4L, List.of(4L),
            5L, List.of(5L));

    // 공통 준비: 위 조직과 부서장 지정(연구소장은 연구소·개발1파트 두 곳의 팀장 줄)
    @BeforeEach
    void setUp() {
        회사 = department(1L, null);
        연구소 = department(2L, 회사);
        플랫폼실 = department(3L, 연구소);
        개발1파트 = department(4L, 플랫폼실);
        개발2파트 = department(5L, 플랫폼실);
        대표 = employee(101L, 회사, Role.TEAM_LEAD);
        연구소장 = employee(102L, 연구소, Role.TEAM_LEAD);
        실장 = employee(103L, 플랫폼실, Role.TEAM_LEAD);
        파트장 = employee(104L, 개발2파트, Role.TEAM_LEAD);
        개발1파트원 = employee(106L, 개발1파트, Role.EMPLOYEE);
        회사.assignLead(대표);
        연구소.assignLead(연구소장);
        개발1파트.assignLead(연구소장);
        플랫폼실.assignLead(실장);
        개발2파트.assignLead(파트장);
    }

    // M2 본래 사례: 연구소장은 개발1파트 소속이라 부서만 보면 실장 범위에 들지만, 실장보다 위에 있으므로 빠져야 한다.
    @Test
    @DisplayName("손자 팀을 함께 맡은 상위 팀장은 중간 팀장의 범위에서 빠진다")
    void upperLeadAlsoLeadingGrandchildIsExcludedFromMiddleScope() {
        // when: 플랫폼실장의 범위
        LeadScope scope = LeadScope.of(실장.getId(), List.of(플랫폼실), subtrees::get);

        // then: 위에 있는 사람은 연구소장·대표, 연구소장은 맡은 사람이 아니고 손자 팀원·하위 팀장은 맡은 사람
        assertThat(scope.superiorIds()).containsExactlyInAnyOrder(연구소장.getId(), 대표.getId());
        assertThat(연구소장.belongsToAny(scope.departmentIds())).as("부서만 보면 범위 안").isTrue();
        assertThat(scope.covers(연구소장)).isFalse();
        assertThat(scope.covers(개발1파트원)).isTrue();
        assertThat(scope.covers(파트장)).isTrue();
        assertThat(scope.filter(Set.of(연구소장.getId(), 개발1파트원.getId(), 파트장.getId())))
                .containsExactlyInAnyOrder(개발1파트원.getId(), 파트장.getId());
    }

    // 반대쪽 경계: 연구소장이 맡은 개발1파트의 상위 부서(플랫폼실)는 연구소 범위 안이라, 그 팀장(실장)은 빼지 않는다.
    @Test
    @DisplayName("상위 팀장의 범위에서는 맡은 부서 안의 중간 팀장을 빼지 않는다")
    void upperLeadScopeKeepsMiddleLeadsInside() {
        // when: 연구소장의 범위(연구소·개발1파트)
        LeadScope scope = LeadScope.of(연구소장.getId(), List.of(연구소, 개발1파트), subtrees::get);

        // then: 위에 있는 사람은 대표뿐, 실장·파트장은 맡은 사람
        assertThat(scope.superiorIds()).containsExactly(대표.getId());
        assertThat(scope.covers(실장)).isTrue();
        assertThat(scope.covers(파트장)).isTrue();
    }

    // 본인은 빼는 대상이 아니다: 여러 부서를 맡아 자기 부서가 다른 맡은 부서의 상위가 되어도 본인을 위 사람으로 세지 않는다.
    @Test
    @DisplayName("본인은 위에 있는 사람으로 세지 않는다")
    void selfIsNotCountedAsAbove() {
        // when: 연구소장의 범위
        LeadScope scope = LeadScope.of(연구소장.getId(), List.of(연구소, 개발1파트), subtrees::get);

        // then: 본인은 빼지 않고 소속 판단 그대로
        assertThat(scope.superiorIds()).doesNotContain(연구소장.getId());
        assertThat(scope.covers(연구소장)).isTrue();
    }

    // 맡은 부서가 없으면 빈 범위다. 빈 범위를 "제한 없음"으로 읽으면 전체가 보이므로 아무도 맡지 않아야 한다.
    @Test
    @DisplayName("맡은 부서가 없으면 아무도 맡지 않는다")
    void noLedDepartmentsMeansEmptyScope() {
        // when: 맡은 부서 없는 사람의 범위
        LeadScope scope = LeadScope.of(106L, List.of(), subtrees::get);

        // then: 비었고 누구도 맡지 않는다
        assertThat(scope.isEmpty()).isTrue();
        assertThat(scope.covers(개발1파트원)).isFalse();
    }

    // 상위 부서를 따라 올라갈 때 부서가 서로를 상위로 가리키는 고리가 있어도 멈춰야 한다(selfAndAncestors, 보안 점검 M3).
    @Test
    @DisplayName("부서 고리가 있어도 멈춘다")
    void stopsEvenWithDepartmentCycle() {
        // given: 회사의 상위를 플랫폼실로 바꿔 고리를 만든다(회사 → 플랫폼실 → 연구소 → 회사)
        ReflectionTestUtils.setField(회사, "parent", 플랫폼실);

        // when: 플랫폼실장의 범위
        LeadScope scope = LeadScope.of(실장.getId(), List.of(플랫폼실), subtrees::get);

        // then: 끝나고, 위 사람은 연구소장·대표
        assertThat(scope.superiorIds()).containsExactlyInAnyOrder(연구소장.getId(), 대표.getId());
    }

    private static Department department(Long id, Department parent) {
        Department d = new Department("부서" + id, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    private static Employee employee(Long id, Department department, Role role) {
        Employee e = Employee.builder().email("e" + id + "@company.com").passwordHash("h").name("직원" + id)
                .department(department).role(role).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }
}
