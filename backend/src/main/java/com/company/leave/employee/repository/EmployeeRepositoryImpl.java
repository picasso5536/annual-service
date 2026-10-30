package com.company.leave.employee.repository;

import com.company.leave.common.crypto.BlindIndex;
import com.company.leave.common.search.SearchKeywords;
import com.company.leave.common.search.SearchKeywords.DepartmentNode;
import com.company.leave.department.domain.QDepartment;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.QEmployee;
import com.company.leave.employee.domain.QRoleAssignment;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.dto.EmployeeSearchCondition;
import com.company.leave.position.QPosition;
import com.querydsl.core.BooleanBuilder;
import com.querydsl.core.types.dsl.BooleanExpression;
import com.querydsl.jpa.JPAExpressions;
import com.querydsl.jpa.impl.JPAQueryFactory;
import java.text.Collator;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

public class EmployeeRepositoryImpl implements EmployeeRepositoryCustom {

    private static final Map<Role, String> ROLE_LABELS = Arrays.stream(Role.values())
            .collect(Collectors.toMap(Function.identity(), Role::label));
    private static final Map<EmployeeStatus, String> STATUS_LABELS = Arrays.stream(EmployeeStatus.values())
            .collect(Collectors.toMap(Function.identity(), EmployeeStatus::label));

    private final JPAQueryFactory queryFactory;
    private final BlindIndex blindIndex;

    public EmployeeRepositoryImpl(JPAQueryFactory queryFactory, BlindIndex blindIndex) {
        this.queryFactory = queryFactory;
        this.blindIndex = blindIndex;
    }

    @Override
    public Optional<Employee> findByEmail(String email) {
        if (email == null) {
            return Optional.empty();
        }
        QEmployee e = QEmployee.employee;
        return Optional.ofNullable(queryFactory.selectFrom(e).where(e.emailHash.eq(blindIndex.email(email))).fetchOne());
    }

    @Override
    public List<Employee> findAllByEmailIgnoreCase(String email) {
        return findByEmail(email).map(List::of).orElse(List.of());
    }

    @Override
    public boolean existsByEmailEndingWithIgnoreCase(String suffix) {
        String end = suffix.toLowerCase(Locale.ROOT);
        QEmployee e = QEmployee.employee;
        return queryFactory.select(e.email).from(e).fetch().stream()
                .anyMatch(email -> email != null && email.toLowerCase(Locale.ROOT).endsWith(end));
    }

    @Override
    public List<EmployeeText> findAllTexts() {
        QEmployee e = QEmployee.employee;
        return queryFactory.select(e.id, e.name, e.email, e.phone).from(e).fetch().stream()
                .map(t -> new EmployeeText(t.get(e.id), t.get(e.name), t.get(e.email), t.get(e.phone)))
                .toList();
    }

    @Override
    public Page<Employee> search(EmployeeSearchCondition condition, Pageable pageable) {
        QEmployee e = QEmployee.employee;
        // 부서 이름 검색에도 부서가 없는 직원이 빠지지 않도록 left join
        QDepartment d = new QDepartment("dept");
        BooleanBuilder where = new BooleanBuilder();
        List<EmployeeText> texts = SearchKeywords.tokens(condition.keyword()).isEmpty() ? List.of() : findAllTexts();
        where.and(keyword(e, condition.keyword(), texts));
        if (condition.departmentIds() != null && !condition.departmentIds().isEmpty()) {
            where.and(inDepartments(e, condition.departmentIds()));
        }
        if (condition.allowedDepartmentIds() != null) {
            // 권한 스코프 제한(예: 팀장은 담당 부서만). 빈 집합이면 결과 없음.
            where.and(inDepartments(e, condition.allowedDepartmentIds()));
        }
        if (condition.excludedEmployeeIds() != null && !condition.excludedEmployeeIds().isEmpty()) {
            // 그 팀장보다 위에 있는 사람(맡은 손자 팀 소속으로 범위에 들어온 상위 팀장)은 뺀다
            where.and(e.id.notIn(condition.excludedEmployeeIds()));
        }
        if (condition.status() != null) {
            where.and(e.status.eq(condition.status()));
        }

        // 이름이 암호문이라 DB 에서 이름순으로 정렬할 수 없다: 조건에 맞는 직원을 모두 불러와 자바에서 정렬하고 페이지를 나눈다
        List<Employee> matched = queryFactory
                .selectFrom(e)
                .leftJoin(e.department, d)
                .where(where)
                .fetch().stream()
                .sorted(BY_NAME)
                .toList();
        int from = (int) Math.min(pageable.getOffset(), matched.size());
        int to = Math.min(from + pageable.getPageSize(), matched.size());
        return new PageImpl<>(matched.subList(from, to), pageable, matched.size());
    }

    /** 이름 가나다순(한국어 정렬), 같은 이름은 id 순 */
    private static final Comparator<Employee> BY_NAME = Comparator
            .comparing(Employee::getName, Comparator.nullsLast(Collator.getInstance(Locale.KOREAN)))
            .thenComparing(Employee::getId, Comparator.nullsLast(Comparator.naturalOrder()));

    /**
     * 목록 표의 모든 칸으로 검색: 이름·이메일·직급·연락처(부분 일치. 이름·이메일·연락처는 암호문이라 {@code texts} 를 자바에서 맞춰 본다), 부서(이름이 맞는 부서와 그 하위 부서 전부,
     * 예: "연구소" → 연구소·QA·개발팀 소속), 권한·상태(코드 또는 한글 이름, 예: "팀장", "퇴사").
     * 공백으로 나눈 단어는 모두 맞아야 한다(예: "연구소 팀장").
     */
    private BooleanBuilder keyword(QEmployee e, String keyword, List<EmployeeText> texts) {
        BooleanBuilder all = new BooleanBuilder();
        List<String> tokens = SearchKeywords.tokens(keyword);
        List<DepartmentNode> departments = tokens.isEmpty() ? List.of() : loadDepartments();
        QPosition p = new QPosition("searchPosition");
        for (String token : tokens) {
            String like = SearchKeywords.likePattern(token);
            BooleanBuilder any = new BooleanBuilder()
                    // 직급은 이름으로(직급 없는 사람이 빠지지 않게 조인 대신 하위 질의)
                    .or(e.position.id.in(JPAExpressions.select(p.id).from(p).where(p.name.lower().like(like, '\\'))));
            Set<Long> textIds = texts.stream().filter(t -> t.anyContains(token)).map(EmployeeText::id)
                    .collect(Collectors.toSet());
            if (!textIds.isEmpty()) {
                any.or(e.id.in(textIds));
            }
            Set<Long> deptIds = SearchKeywords.departmentSubtrees(departments, token);
            if (!deptIds.isEmpty()) {
                any.or(inDepartments(e, deptIds));
            }
            Set<Role> roles = new java.util.HashSet<>(SearchKeywords.codesMatching(ROLE_LABELS, token));
            Arrays.stream(Role.values()).filter(r -> r.name().toLowerCase().contains(token)).forEach(roles::add);
            if (!roles.isEmpty()) {
                any.or(hasAnyRole(e, roles));
            }
            Set<EmployeeStatus> statuses = SearchKeywords.codesMatching(STATUS_LABELS, token);
            if (!statuses.isEmpty()) {
                any.or(e.status.in(statuses));
            }
            all.and(any);
        }
        return all;
    }

    /** 이 부서들 소속: 소속 부서가 맞거나 그 부서의 팀장(동시 소속, V20). */
    private static BooleanExpression inDepartments(QEmployee e, java.util.Collection<Long> deptIds) {
        QRoleAssignment r = new QRoleAssignment("leadRole");
        return e.department.id.in(deptIds).or(JPAExpressions.selectOne().from(r)
                .where(r.employee.eq(e), r.role.eq(Role.TEAM_LEAD), r.department.id.in(deptIds)).exists());
    }

    /** 이 권한 중 하나의 줄이 있음. 사원은 줄이 하나도 없는 사람. */
    private static BooleanExpression hasAnyRole(QEmployee e, Set<Role> roles) {
        QRoleAssignment r = new QRoleAssignment("searchRole");
        Set<Role> held = roles.stream().filter(x -> x != Role.EMPLOYEE).collect(Collectors.toSet());
        BooleanExpression any = held.isEmpty() ? null
                : JPAExpressions.selectOne().from(r).where(r.employee.eq(e), r.role.in(held)).exists();
        if (!roles.contains(Role.EMPLOYEE)) {
            return any;
        }
        BooleanExpression none = JPAExpressions.selectOne().from(r).where(r.employee.eq(e)).notExists();
        return any == null ? none : any.or(none);
    }

    /** 부서 수가 많지 않아 검색 때 한 번 읽어 메모리에서 하위 부서를 펼친다. */
    private List<DepartmentNode> loadDepartments() {
        QDepartment dept = new QDepartment("searchDept");
        QDepartment parent = new QDepartment("searchParent");
        return queryFactory.select(dept.id, parent.id, dept.name)
                .from(dept)
                .leftJoin(dept.parent, parent)
                .fetch().stream()
                .map(t -> new DepartmentNode(t.get(dept.id), t.get(parent.id), t.get(dept.name)))
                .toList();
    }
}
