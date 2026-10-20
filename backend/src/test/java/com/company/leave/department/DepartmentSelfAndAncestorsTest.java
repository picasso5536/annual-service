package com.company.leave.department;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.department.domain.Department;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

@DisplayName("자신부터 최상위까지의 부서")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class DepartmentSelfAndAncestorsTest {

    @Test
    void 자신부터_최상위까지_차례로_돌려준다() {
        Department 본사 = department(1L, "본사", null);
        Department 연구소 = department(2L, "연구소", 본사);
        Department 개발팀 = department(3L, "개발팀", 연구소);

        assertThat(개발팀.selfAndAncestors()).containsExactly(개발팀, 연구소, 본사);
        assertThat(본사.selfAndAncestors()).containsExactly(본사);
    }

    @Test
    void 서로를_상위로_가리키는_고리가_있으면_지나온_부서에서_멈춘다() {
        Department a = department(1L, "A", null);
        Department b = department(2L, "B", a);
        a.moveTo(b);

        assertThat(a.selfAndAncestors()).containsExactly(a, b);
        assertThat(b.selfAndAncestors()).containsExactly(b, a);
    }

    @Test
    void 위쪽에서_고리가_생겨도_멈춘다() {
        Department a = department(1L, "A", null);
        Department b = department(2L, "B", a);
        Department c = department(3L, "C", b);
        a.moveTo(b);

        assertThat(c.selfAndAncestors()).containsExactly(c, b, a);
    }

    @Test
    void 저장_전이라_id가_없는_부서는_객체로_구분한다() {
        Department 본사 = new Department("본사", null, 0);
        Department 개발팀 = new Department("개발팀", 본사, 0);

        assertThat(개발팀.selfAndAncestors()).containsExactly(개발팀, 본사);

        본사.moveTo(개발팀);
        assertThat(개발팀.selfAndAncestors()).containsExactly(개발팀, 본사);
    }

    private static Department department(Long id, String name, Department parent) {
        Department d = new Department(name, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }
}
