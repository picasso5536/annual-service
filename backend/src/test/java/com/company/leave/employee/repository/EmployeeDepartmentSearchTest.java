package com.company.leave.employee.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.common.search.SearchKeywords;
import com.company.leave.common.search.SearchKeywords.DepartmentNode;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 검색어로 부서를 찾을 때의 범위({@code SearchKeywords.departmentSubtrees}): 이름에 검색어가 들어 있는 부서와 그 하위 부서 전부.
 * <p>사용자 관리·휴가 목록·연차 촉진 대상 검색이 같은 함수를 쓴다. 상위 부서 이름으로 찾으면 하위 부서 직원도 나와야 한다
 * (예: "연구소" → 연구소·QA·개발팀).
 */
@DisplayName("사용자 검색의 부서 조건")
class EmployeeDepartmentSearchTest {

    // 본사(1) ⊃ 연구소(2) ⊃ QA(3), 개발팀(4) ⊃ 플랫폼파트(5) / 본사 ⊃ 경영지원팀(6)
    private final List<DepartmentNode> tree = List.of(
            new DepartmentNode(1L, null, "본사"),
            new DepartmentNode(2L, 1L, "연구소"),
            new DepartmentNode(3L, 2L, "QA"),
            new DepartmentNode(4L, 2L, "개발팀"),
            new DepartmentNode(5L, 4L, "플랫폼파트"),
            new DepartmentNode(6L, 1L, "경영지원팀"));

    // 손자 부서(플랫폼파트)까지 내려가야 한다. 바로 아래 한 단계만 보면 깊은 부서 직원이 빠진다.
    @Test
    @DisplayName("상위 부서 이름으로 찾으면 하위 부서 전부가 포함된다")
    void parentDepartmentNameIncludesAllChildren() {
        // when & then: "연구소" → 연구소·QA·개발팀·플랫폼파트
        assertThat(SearchKeywords.departmentSubtrees(tree, "연구소")).containsExactlyInAnyOrder(2L, 3L, 4L, 5L);
    }

    // 위로는 올라가지 않아야 한다. 이름 일부("개발")와 대소문자 다른 검색어("qa")로도 찾아야 한다.
    @Test
    @DisplayName("하위 부서 이름으로 찾으면 그 부서와 그 아래만 포함된다")
    void childDepartmentNameIncludesOnlyItsSubtree() {
        // when & then: "개발" → 개발팀·플랫폼파트, "qa" → QA 만
        assertThat(SearchKeywords.departmentSubtrees(tree, "개발")).containsExactlyInAnyOrder(4L, 5L);
        assertThat(SearchKeywords.departmentSubtrees(tree, "qa")).containsExactly(3L);
    }

    // 트리 끝과 없는 이름 두 경계를 본다. 없는 이름에서 전체가 나오면 검색이 무시된 것과 같다.
    @Test
    @DisplayName("최상위 부서로 찾으면 전체 부서가 포함되고 없는 이름이면 비어 있다")
    void topDepartmentIncludesAllAndUnknownNameIsEmpty() {
        // when & then: "본사" → 여섯 부서 모두, "없는부서" → 비어 있음
        assertThat(SearchKeywords.departmentSubtrees(tree, "본사")).hasSize(6);
        assertThat(SearchKeywords.departmentSubtrees(tree, "없는부서")).isEmpty();
    }
}
