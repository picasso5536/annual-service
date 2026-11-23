package com.company.leave.employee.domain;

import com.company.leave.common.crypto.EncryptedLocalDateConverter;
import com.company.leave.common.crypto.EncryptedStringConverter;
import com.company.leave.common.entity.BaseTimeEntity;
import com.company.leave.department.domain.Department;
import com.company.leave.position.Position;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 사용자(직원). 이메일·이름·전화번호는 암호화해서 저장한다(V33·V34), 입사일·퇴사일도 마찬가지다(V35).
 * 이메일로 찾을 때는 {@link #emailHash} 를 쓴다. 입사일·퇴사일로 DB 에서 찾거나 정렬하지 않는다(자바에서 비교).
 */
@Entity
@Table(name = "employees")
@EntityListeners(EmployeeEmailHashListener.class)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Employee extends BaseTimeEntity {

    /**
     * 처음 설치 때 마이그레이션 V1 이 만든 관리 전용 계정의 아이디(2026-11-12). 관리 전용 계정의 아이디가 아직 이 값이면
     * 첫 로그인 변경(아이디·비밀번호)을 마치지 않은 것이다({@link #isLoginIdChangeRequired()}). 새 아이디로는 쓸 수 없다.
     */
    public static final String INITIAL_SYSTEM_LOGIN_ID = "admin";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Convert(converter = EncryptedStringConverter.class)
    @Column(nullable = false, columnDefinition = "text")
    private String email;

    /**
     * 이메일(로그인 아이디) 찾기용 지문(V33): 소문자 이메일의 HMAC. 로그인·중복 검사는 이 칸으로 하고 중복 금지도 이 칸에 걸려 있다.
     * 저장·수정 직전에 {@link EmployeeEmailHashListener} 가 이메일로 다시 만든다(직접 바꾸지 않는다)
     */
    @Column(name = "email_hash", nullable = false, length = 64)
    private String emailHash;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Convert(converter = EncryptedStringConverter.class)
    @Column(nullable = false, columnDefinition = "text")
    private String name;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "department_id")
    private Department department;

    /** 직급(V32, 인사관리자가 시스템 설정에서 만든 목록 중 하나). 없으면 null. 이름은 {@link #getPosition()} */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "position_id")
    private Position position;

    @Convert(converter = EncryptedStringConverter.class)
    @Column(columnDefinition = "text")
    private String phone;

    @Convert(converter = EncryptedLocalDateConverter.class)
    @Column(name = "hire_date", nullable = false, columnDefinition = "text")
    private LocalDate hireDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private EmployeeStatus status = EmployeeStatus.ACTIVE;

    @Convert(converter = EncryptedLocalDateConverter.class)
    @Column(name = "resigned_date", columnDefinition = "text")
    private LocalDate resignedDate;

    /** 기본 제공 시스템 관리자 여부. true 면 사용자 엑셀 내보내기·리포트 엑셀·라이선스 인원 수에서 빠진다(사용자 관리 목록에는 보인다). */
    @Column(name = "system_account", nullable = false)
    private boolean systemAccount = false;

    /** true 면 비밀번호를 바꾸기 전까지 대부분의 API 사용 불가(임시 비밀번호 발급·기존 계정 이관 직후). */
    @Column(name = "password_change_required", nullable = false)
    private boolean passwordChangeRequired = false;

    /**
     * 권한 줄(직원 | 부서 | 권한, V20). 없으면 사원. 팀장 줄은 맡은 부서마다 하나, 인사관리자·시스템 관리자 줄은 최상위 부서.
     * 로그인 정보·권한 검사에 늘 쓰여 직원과 함께 읽는다(직원 수가 적고 batch fetch 로 묶인다).
     */
    @OneToMany(mappedBy = "employee", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
    private Set<RoleAssignment> roleAssignments = new LinkedHashSet<>();

    private Employee(Builder b) {
        this.email = b.email;
        this.passwordHash = b.passwordHash;
        this.name = b.name;
        this.department = b.department;
        this.position = b.position;
        this.phone = b.phone;
        this.hireDate = b.hireDate;
        this.status = b.status != null ? b.status : EmployeeStatus.ACTIVE;
        this.systemAccount = b.systemAccount;
        if (b.role != null && b.role != Role.EMPLOYEE) {
            // 팀장이면 소속 부서의 팀장, 인사관리자·시스템 관리자면 소속 부서(초기 관리자는 최상위 부서)의 줄
            addRole(b.department, b.role);
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    // --- 도메인 동작 ---

    /** 서버가 발급한 임시 비밀번호로 설정 → 다음 로그인 후 변경 강제. */
    public void setTemporaryPassword(String temporaryHash) {
        this.passwordHash = temporaryHash;
        requirePasswordChange();
    }

    /** 비밀번호 변경을 요구 상태로 만든다. */
    public void requirePasswordChange() {
        this.passwordChangeRequired = true;
    }

    /** 본인이 정한 비밀번호로 변경(직접 변경·재설정 링크) → 변경 요구 해제. */
    public void setOwnPassword(String newHash) {
        this.passwordHash = newHash;
        this.passwordChangeRequired = false;
    }

    /** 이름·전화번호(본인도 바꿀 수 있는 칸). 직급은 인사관리자만({@link #assignPosition}) */
    public void updateProfile(String name, String phone) {
        this.name = name;
        this.phone = phone;
    }

    /** 직급 부여(null 이면 없음). 사용자 관리·엑셀 가져오기에서만 */
    public void assignPosition(Position position) {
        this.position = position;
    }

    /** 직급 이름(화면·메일 표시용). 없으면 null */
    public String getPosition() {
        return position != null ? position.getName() : null;
    }

    public Long getPositionId() {
        return position != null ? position.getId() : null;
    }

    public void changeEmail(String email) {
        this.email = email;
    }

    /** {@link EmployeeEmailHashListener} 만 부른다 */
    void refreshEmailHash(String emailHash) {
        this.emailHash = emailHash;
    }

    public void assignDepartment(Department department) {
        this.department = department;
    }

    public void changeHireDate(LocalDate hireDate) {
        this.hireDate = hireDate;
    }

    public void resign(LocalDate date) {
        this.status = EmployeeStatus.RESIGNED;
        this.resignedDate = date;
    }

    public void reactivate() {
        this.status = EmployeeStatus.ACTIVE;
        this.resignedDate = null;
    }

    public boolean isActive() {
        return status == EmployeeStatus.ACTIVE;
    }

    /**
     * 메일을 받을 주소가 있는지. 관리 전용 계정은 이메일 칸에 로그인 아이디(처음에는 "admin")가 들어 있어 보통 주소가 없다.
     * 다른 메일 발송 코드(LeaveMessenger 등)의 "@ 가 있으면 주소" 기준과 같다.
     * 첫 로그인 때 바꾸는 새 아이디도 @ 를 쓸 수 없어(2026-11-12 사용자 결정) 관리 전용 계정은 주소가 없다.
     */
    public boolean hasMailAddress() {
        return email != null && email.contains("@");
    }

    /**
     * 첫 로그인 때 아이디도 바꿔야 하는지: 관리 전용 계정이고 아이디가 아직 처음 값({@value #INITIAL_SYSTEM_LOGIN_ID},
     * 대소문자·앞뒤 공백 무시)이다. 따로 칸을 두지 않는다. 새 아이디로 {@value #INITIAL_SYSTEM_LOGIN_ID} 를 막으므로 바꾸면 저절로 풀린다.
     * 이 상태에서는 AccountStateFilter 가 첫 로그인 변경 말고 다른 API 를 막는다.
     */
    public boolean isLoginIdChangeRequired() {
        return systemAccount && isInitialSystemLoginId(email);
    }

    /**
     * 관리 전용 계정의 아이디가 아직 처음 값({@value #INITIAL_SYSTEM_LOGIN_ID}, 대소문자·앞뒤 공백 무시)인지.
     * {@link #isLoginIdChangeRequired()} 와 복원 전 확인(처음 계정이 남은 백업 거절)이 같은 기준으로 쓴다.
     */
    public static boolean isInitialSystemLoginId(String loginId) {
        return loginId != null && INITIAL_SYSTEM_LOGIN_ID.equalsIgnoreCase(loginId.trim());
    }

    /** 가진 권한 중 가장 높은 것(줄이 없으면 사원). 화면 표시·권한 검사의 기준. */
    public Role getRole() {
        return Role.highest(roleAssignments.stream().map(RoleAssignment::getRole).toList());
    }

    /** 가진 권한(높은 순, 같은 권한은 한 번). 줄이 없으면 빈 목록(사원). */
    public List<Role> getRoles() {
        return roleAssignments.stream().map(RoleAssignment::getRole).distinct().sorted().toList();
    }

    /** 이 권한의 기능을 쓸 수 있는지(같거나 상위 권한이면 true). 예: 인사관리자는 팀장 기능도 쓴다. */
    public boolean hasRole(Role required) {
        return getRole().includes(required);
    }

    /** 이 권한의 줄이 직접 있는지(상위 권한 포함 안 함). 예: 인사관리자라도 팀장 줄이 없으면 false. */
    public boolean holds(Role role) {
        return roleAssignments.stream().anyMatch(r -> r.getRole() == role);
    }

    /** 팀장을 맡은 부서가 하나라도 있음(인사관리자의 팀장 기능 포함은 {@link #hasRole}). */
    public boolean isTeamLead() {
        return holds(Role.TEAM_LEAD);
    }

    /** 팀장을 맡은 부서(소속 부서를 맨 앞에). */
    public List<Department> getLedDepartments() {
        return roleAssignments.stream()
                .filter(RoleAssignment::isTeamLead)
                .map(RoleAssignment::getDepartment)
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing((Department d) -> !sameDepartment(d, department)))
                .toList();
    }

    /**
     * 소속 부서. 팀장은 맡은 팀 전부에 동시 소속(대표 소속 {@link #getDepartment} 이 맨 앞), 그 밖은 소속 부서 하나.
     * 부서가 없으면 빈 목록.
     */
    public List<Department> getMemberDepartments() {
        List<Department> led = getLedDepartments();
        if (!led.isEmpty()) {
            if (department == null || led.stream().anyMatch(d -> sameDepartment(d, department))) {
                return led;
            }
            List<Department> withOwn = new ArrayList<>(led.size() + 1);
            withOwn.add(department);
            withOwn.addAll(led);
            return withOwn;
        }
        return department != null ? List.of(department) : List.of();
    }

    /** {@link #getMemberDepartments} 의 id. */
    public List<Long> getMemberDepartmentIds() {
        return getMemberDepartments().stream().map(Department::getId).filter(Objects::nonNull).toList();
    }

    /** 소속 부서 중 하나라도 이 집합에 있음. 팀 범위·부서 조건 판단에 쓴다. */
    public boolean belongsToAny(Collection<Long> departmentIds) {
        return getMemberDepartmentIds().stream().anyMatch(departmentIds::contains);
    }

    /** 화면·메일·엑셀의 소속 표시: "1팀, 2팀"(동시 소속은 쉼표로). 부서가 없으면 null. */
    public String getTeamNames() {
        List<Department> teams = getMemberDepartments();
        return teams.isEmpty() ? null : teams.stream().map(Department::getName).collect(Collectors.joining(", "));
    }

    /** 이 부서의 팀장 줄을 만든다(이미 있으면 그대로). 부서 쪽 목록도 함께 맞춘다. {@link Department#assignLead} 에서 쓴다. */
    public void addTeamLead(Department led) {
        if (roleAssignments.stream().noneMatch(r -> r.isTeamLead() && sameDepartment(r.getDepartment(), led))) {
            addRole(led, Role.TEAM_LEAD);
        }
    }

    /** 이 부서의 팀장 줄을 지운다(없으면 그대로). {@link Department#assignLead} 에서 쓴다. */
    public void removeTeamLead(Department led) {
        roleAssignments.removeIf(r -> {
            boolean match = r.isTeamLead() && sameDepartment(r.getDepartment(), led);
            if (match && led != null) {
                led.unlinkRole(r);
            }
            return match;
        });
    }

    /**
     * 회사 전체 권한(인사관리자·시스템 관리자) 줄을 이 목록대로 맞춘다. 줄의 부서는 최상위 부서({@code root}).
     * 팀장 줄은 건드리지 않는다.
     */
    public void changeCompanyRoles(Collection<Role> roles, Department root) {
        Set<Role> wanted = roles.stream().filter(Role::isCompanyWide).collect(Collectors.toSet());
        roleAssignments.removeIf(r -> {
            boolean drop = r.getRole().isCompanyWide() && !wanted.contains(r.getRole());
            if (drop && r.getDepartment() != null) {
                r.getDepartment().unlinkRole(r);
            }
            return drop;
        });
        for (Role role : wanted) {
            if (!holds(role)) {
                addRole(root, role);
            }
        }
    }

    private void addRole(Department dept, Role role) {
        RoleAssignment r = new RoleAssignment(this, dept, role);
        roleAssignments.add(r);
        if (dept != null) {
            dept.linkRole(r);
        }
    }

    private static boolean sameDepartment(Department a, Department b) {
        if (a == b) {
            return true;
        }
        return a != null && b != null && a.getId() != null && a.getId().equals(b.getId());
    }

    // --- getters ---

    public Long getDepartmentId() {
        return department != null ? department.getId() : null;
    }

    public static final class Builder {
        private String email;
        private String passwordHash;
        private String name;
        private Department department;
        private Position position;
        private String phone;
        private LocalDate hireDate;
        private EmployeeStatus status;
        private Role role;
        private boolean systemAccount;

        public Builder email(String email) {
            this.email = email;
            return this;
        }

        public Builder passwordHash(String passwordHash) {
            this.passwordHash = passwordHash;
            return this;
        }

        public Builder name(String name) {
            this.name = name;
            return this;
        }

        public Builder department(Department department) {
            this.department = department;
            return this;
        }

        public Builder position(Position position) {
            this.position = position;
            return this;
        }

        public Builder phone(String phone) {
            this.phone = phone;
            return this;
        }

        public Builder hireDate(LocalDate hireDate) {
            this.hireDate = hireDate;
            return this;
        }

        public Builder status(EmployeeStatus status) {
            this.status = status;
            return this;
        }

        public Builder role(Role role) {
            this.role = role;
            return this;
        }

        public Builder systemAccount(boolean systemAccount) {
            this.systemAccount = systemAccount;
            return this;
        }

        public Employee build() {
            return new Employee(this);
        }
    }
}
