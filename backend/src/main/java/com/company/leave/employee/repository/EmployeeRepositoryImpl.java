package com.company.leave.employee.repository;

import com.company.leave.common.crypto.BlindIndex;
import com.company.leave.common.search.SearchKeywords;
import com.company.leave.common.search.SearchKeywords.DepartmentNode;
import com.company.leave.department.domain.Department;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.domain.RoleAssignment;
import com.company.leave.employee.dto.EmployeeSearchCondition;
import com.company.leave.position.Position;
import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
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

/**
 * {@link EmployeeRepositoryCustom} 구현. 조회는 JPQL, 사용자 관리 검색은 Criteria API 로 만든다
 * ({@code LeaveRequestSearch}·{@code AuditLogSearch} 와 같은 방식. 2026-11-12 사용자 결정으로 쿼리 생성 라이브러리를 빼고 바꿨다).
 * 이름·이메일·전화번호는 암호문이라 DB 에서 비교·정렬하지 않고 자바에서 맞춰 본다.
 */
public class EmployeeRepositoryImpl implements EmployeeRepositoryCustom {

    private static final Map<Role, String> ROLE_LABELS = Arrays.stream(Role.values())
            .collect(Collectors.toMap(Function.identity(), Role::label));
    /**
     * 목록 상태 칸에 보이는 상태. DB 상태는 재직·퇴사 둘뿐이고, 재직 중 오늘이 확정된 휴직 기간 안이면 "휴직"으로 보인다
     * (사용자 관리 목록·사용자 엑셀과 같은 판단, docs/decisions/2026-11-17-leave-of-absence.md 결정 9).
     * 검색어는 이 표시 이름으로 맞춘다: "휴직" → 휴직 중인 재직자, "재직" → 휴직 중이 아닌 재직자, "퇴사" → 퇴사자.
     */
    enum ShownStatus {
        ACTIVE(EmployeeStatus.ACTIVE.label()),
        ON_ABSENCE("휴직"),
        RESIGNED(EmployeeStatus.RESIGNED.label());

        private final String label;

        ShownStatus(String label) {
            this.label = label;
        }
    }

    private static final Map<ShownStatus, String> SHOWN_STATUS_LABELS = Arrays.stream(ShownStatus.values())
            .collect(Collectors.toMap(Function.identity(), s -> s.label));

    private final EntityManager em;
    private final BlindIndex blindIndex;

    public EmployeeRepositoryImpl(EntityManager em, BlindIndex blindIndex) {
        this.em = em;
        this.blindIndex = blindIndex;
    }

    @Override
    public Optional<Employee> findByEmail(String email) {
        if (email == null) {
            return Optional.empty();
        }
        // 지문 칸에 유일 제약이 있어 많아야 한 명. getResultStream 은 쓰지 않는다: 트랜잭션 밖(로그인 등)에서 부르면
        // 공유 EntityManager 가 호출 직후 닫혀 결과를 읽기 전에 ResultSet 이 닫힌다(통합 테스트에서 확인)
        return em.createQuery("select e from Employee e where e.emailHash = :hash", Employee.class)
                .setParameter("hash", blindIndex.email(email))
                .getResultList().stream()
                .findFirst();
    }

    @Override
    public List<Employee> findAllByEmailIgnoreCase(String email) {
        return findByEmail(email).map(List::of).orElse(List.of());
    }

    @Override
    public boolean existsByEmailEndingWithIgnoreCase(String suffix) {
        String end = suffix.toLowerCase(Locale.ROOT);
        return em.createQuery("select e.email from Employee e", String.class).getResultList().stream()
                .anyMatch(email -> email != null && email.toLowerCase(Locale.ROOT).endsWith(end));
    }

    @Override
    public List<EmployeeText> findAllTexts() {
        return em.createQuery("select e.id, e.name, e.email, e.phone from Employee e", Object[].class)
                .getResultList().stream()
                .map(row -> new EmployeeText((Long) row[0], (String) row[1], (String) row[2], (String) row[3]))
                .toList();
    }

    @Override
    public List<EmployeeText> findTextsByStatus(EmployeeStatus status) {
        // 상태 칸은 평문이라 조건에 쓰고, 전화번호(암호문)는 불러온 뒤 자바에서 비교한다
        return em.createQuery("select e.id, e.name, e.email, e.phone from Employee e where e.status = :status",
                        Object[].class)
                .setParameter("status", status)
                .getResultList().stream()
                .map(row -> new EmployeeText((Long) row[0], (String) row[1], (String) row[2], (String) row[3]))
                .toList();
    }

    @Override
    public Page<Employee> search(EmployeeSearchCondition condition, Pageable pageable) {
        List<String> tokens = SearchKeywords.tokens(condition.keyword());
        List<EmployeeText> texts = tokens.isEmpty() ? List.of() : findAllTexts();
        List<DepartmentNode> departments = tokens.isEmpty() ? List.of() : loadDepartments();

        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaQuery<Employee> query = cb.createQuery(Employee.class);
        Root<Employee> e = query.from(Employee.class);
        // 부서·직급이 없는 직원이 빠지지 않도록 left join(다대일이라 줄이 늘지 않는다)
        Join<Employee, Department> department = e.join("department", JoinType.LEFT);
        List<Predicate> all = new ArrayList<>();
        if (!tokens.isEmpty()) {
            Join<Employee, Position> position = e.join("position", JoinType.LEFT);
            for (String token : tokens) {
                all.add(cb.or(anyColumn(query, cb, e, department, position, texts, departments,
                        condition.onAbsenceIds(), token).toArray(Predicate[]::new)));
            }
        }
        if (condition.departmentIds() != null && !condition.departmentIds().isEmpty()) {
            all.add(memberOf(query, cb, e, department, condition.departmentIds()));
        }
        if (condition.allowedDepartmentIds() != null) {
            // 권한 스코프 제한(예: 팀장은 담당 부서만). 빈 집합이면 결과 없음.
            all.add(memberOf(query, cb, e, department, condition.allowedDepartmentIds()));
        }
        if (condition.excludedEmployeeIds() != null && !condition.excludedEmployeeIds().isEmpty()) {
            // 그 팀장보다 위에 있는 사람(맡은 손자 팀 소속으로 범위에 들어온 상위 팀장)은 뺀다
            all.add(cb.not(e.get("id").in(condition.excludedEmployeeIds())));
        }
        if (condition.status() != null) {
            all.add(cb.equal(e.get("status"), condition.status()));
        }
        query.select(e).where(all.toArray(Predicate[]::new));

        // 이름이 암호문이라 DB 에서 이름순으로 정렬할 수 없다: 조건에 맞는 직원을 모두 불러와 자바에서 정렬하고 페이지를 나눈다
        List<Employee> matched = em.createQuery(query).getResultList().stream()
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
     * 검색 단어 하나가 목록 표의 어느 칸이든 맞는 조건들(OR 로 묶는다): 이름·이메일·직급·연락처(부분 일치. 이름·이메일·연락처는
     * 암호문이라 {@code texts} 를 자바에서 맞춰 본다), 부서(이름이 맞는 부서와 그 하위 부서 전부, 예: "연구소" → 연구소·QA·개발팀
     * 소속), 권한(코드 또는 한글 이름, 예: "팀장"), 상태(화면에 보이는 이름 재직·휴직·퇴사, {@link ShownStatus}).
     * 공백으로 나눈 단어는 모두 맞아야 한다(예: "연구소 팀장").
     */
    private static List<Predicate> anyColumn(CriteriaQuery<?> query, CriteriaBuilder cb, Root<Employee> e,
                                             Join<Employee, Department> department, Join<Employee, Position> position,
                                             List<EmployeeText> texts, List<DepartmentNode> departments,
                                             Set<Long> onAbsenceIds, String token) {
        List<Predicate> or = new ArrayList<>();
        // 직급은 이름으로(left join 이라 직급 없는 사람도 다른 칸으로는 맞는다)
        or.add(cb.like(cb.lower(position.get("name")), SearchKeywords.likePattern(token), '\\'));

        Set<Long> textIds = texts.stream().filter(t -> t.anyContains(token)).map(EmployeeText::id)
                .collect(Collectors.toSet());
        if (!textIds.isEmpty()) {
            or.add(e.get("id").in(textIds));
        }
        Set<Long> deptIds = SearchKeywords.departmentSubtrees(departments, token);
        if (!deptIds.isEmpty()) {
            or.add(memberOf(query, cb, e, department, deptIds));
        }
        Set<Role> roles = new HashSet<>(SearchKeywords.codesMatching(ROLE_LABELS, token));
        Arrays.stream(Role.values()).filter(r -> r.name().toLowerCase().contains(token)).forEach(roles::add);
        if (!roles.isEmpty()) {
            or.add(hasAnyRole(query, cb, e, roles));
        }
        statusMatching(cb, e, shownStatusesMatching(token), onAbsenceIds).ifPresent(or::add);
        return or;
    }

    /** 검색 단어가 표시 이름에 들어 있는 상태(예: "휴직" → 휴직, "직" → 재직·휴직). */
    static Set<ShownStatus> shownStatusesMatching(String token) {
        return SearchKeywords.codesMatching(SHOWN_STATUS_LABELS, token);
    }

    /**
     * 화면 상태가 이 중 하나인 직원 조건. 휴직은 DB 상태가 재직이고 오늘 휴직 중인 사람({@code onAbsenceIds}. 퇴사자는 그 안에
     * 있어도 퇴사)이라, 재직만 고르면 휴직 중인 사람을 빼고 휴직만 고르면 그 사람들만 남긴다. 맞는 상태가 없거나, 휴직만 골랐는데
     * 오늘 휴직 중인 사람이 없으면 상태 조건은 붙이지 않는다(다른 칸으로만 찾는다).
     */
    private static Optional<Predicate> statusMatching(CriteriaBuilder cb, Root<Employee> e, Set<ShownStatus> shown,
                                                      Set<Long> onAbsenceIds) {
        Set<Long> absent = onAbsenceIds == null ? Set.of() : onAbsenceIds;
        List<Predicate> or = new ArrayList<>();
        if (shown.contains(ShownStatus.RESIGNED)) {
            or.add(cb.equal(e.get("status"), EmployeeStatus.RESIGNED));
        }
        boolean active = shown.contains(ShownStatus.ACTIVE);
        boolean onAbsence = shown.contains(ShownStatus.ON_ABSENCE);
        Predicate employed = cb.equal(e.get("status"), EmployeeStatus.ACTIVE);
        if (active && (onAbsence || absent.isEmpty())) {
            or.add(employed);
        } else if (active) {
            or.add(cb.and(employed, cb.not(e.get("id").in(absent))));
        } else if (onAbsence && !absent.isEmpty()) {
            or.add(cb.and(employed, e.get("id").in(absent)));
        }
        return or.isEmpty() ? Optional.empty() : Optional.of(cb.or(or.toArray(Predicate[]::new)));
    }

    /**
     * 이 부서들 소속: 주 소속 부서가 맞거나 그 부서의 팀장 줄(동시 소속, V20)이 있다.
     * {@code LeaveRequestSearch.memberOf}·{@link EmployeeRepository#findIdsByDepartmentIdIn} 과 같은 조건이다.
     * 부서가 하나도 없으면 아무도 맞지 않는다(빈 권한 범위 = 결과 없음).
     */
    private static Predicate memberOf(CriteriaQuery<?> query, CriteriaBuilder cb, Root<Employee> e,
                                      Join<Employee, Department> department, Collection<Long> deptIds) {
        if (deptIds.isEmpty()) {
            return cb.disjunction();
        }
        Subquery<Long> lead = query.subquery(Long.class);
        Root<RoleAssignment> r = lead.from(RoleAssignment.class);
        lead.select(r.get("id")).where(
                cb.equal(r.get("employee").get("id"), e.get("id")),
                cb.equal(r.get("role"), Role.TEAM_LEAD),
                r.get("department").get("id").in(deptIds));
        return cb.or(department.get("id").in(deptIds), cb.exists(lead));
    }

    /** 이 권한 중 하나의 줄이 있음. 사원은 줄이 하나도 없는 사람. */
    private static Predicate hasAnyRole(CriteriaQuery<?> query, CriteriaBuilder cb, Root<Employee> e, Set<Role> roles) {
        Set<Role> held = roles.stream().filter(x -> x != Role.EMPLOYEE).collect(Collectors.toSet());
        List<Predicate> or = new ArrayList<>();
        if (!held.isEmpty()) {
            Subquery<Long> any = query.subquery(Long.class);
            Root<RoleAssignment> r = any.from(RoleAssignment.class);
            any.select(r.get("id")).where(cb.equal(r.get("employee").get("id"), e.get("id")), r.get("role").in(held));
            or.add(cb.exists(any));
        }
        if (roles.contains(Role.EMPLOYEE)) {
            Subquery<Long> none = query.subquery(Long.class);
            Root<RoleAssignment> r = none.from(RoleAssignment.class);
            none.select(r.get("id")).where(cb.equal(r.get("employee").get("id"), e.get("id")));
            or.add(cb.not(cb.exists(none)));
        }
        return cb.or(or.toArray(Predicate[]::new));
    }

    /** 부서 수가 많지 않아 검색 때 한 번 읽어 메모리에서 하위 부서를 펼친다. */
    private List<DepartmentNode> loadDepartments() {
        return em.createQuery("select d.id, p.id, d.name from Department d left join d.parent p", Object[].class)
                .getResultList().stream()
                .map(row -> new DepartmentNode((Long) row[0], (Long) row[1], (String) row[2]))
                .toList();
    }
}
