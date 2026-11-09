package com.company.leave.department.domain;

import com.company.leave.common.entity.BaseTimeEntity;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.RoleAssignment;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.DynamicUpdate;

/**
 * 부서. 자기참조(parent)로 계층 구조를 이룬다.
 * <p>저장할 때 바뀐 칸만 UPDATE 한다({@link DynamicUpdate}, 2026-10-28 보안 점검 L4). 행 전체를 쓰면 팀장의 자동 승인 저장과
 * 인사관리자의 부서 이동·이름 바꾸기가 겹칠 때 늦게 커밋한 쪽이 상대가 바꾼 칸(상위 부서, 이름)을 예전 값으로 되돌렸다.
 * 버전 칸({@code @Version})은 마이그레이션이 필요해 두지 않았다.
 */
@Entity
@Table(name = "departments")
@DynamicUpdate
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Department extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "parent_id")
    private Department parent;

    /**
     * 이 부서에 걸린 권한 줄(팀장, 최상위 부서면 인사관리자·시스템 관리자). 읽기 전용: 저장은 직원 쪽
     * ({@link Employee#getRoleAssignments})이 맡고, 바꿀 때는 {@link #assignLead}·{@link Employee} 메서드가 양쪽을 맞춘다.
     */
    @OneToMany(mappedBy = "department")
    private Set<RoleAssignment> roleAssignments = new HashSet<>();

    @Column(name = "sort_order", nullable = false)
    private int sortOrder = 0;

    /**
     * 신청 자동 승인: 이 부서 팀장이 결재할 신청(직속 팀원, 팀장 없는 하위 부서 팀원, 하위 부서 팀장)을 저장하면서
     * 팀장 이름으로 바로 승인한다. 그 부서 팀장이 "팀 › 설정"에서 정한다. 팀장이 다른 사람으로 바뀌거나 비면 꺼진다({@link #assignLead}).
     */
    @Column(name = "auto_approve_requests", nullable = false)
    private boolean autoApproveRequests = false;

    /** 취소 자동 승인: 승인된 휴가를 본인이 시작 전에 취소하면 취소 요청 없이 바로 확정한다. */
    @Column(name = "auto_approve_cancellations", nullable = false)
    private boolean autoApproveCancellations = false;

    public Department(String name, Department parent, int sortOrder) {
        this.name = name;
        this.parent = parent;
        this.sortOrder = sortOrder;
    }

    public void rename(String name) {
        this.name = name;
    }

    public void moveTo(Department newParent) {
        this.parent = newParent;
    }

    public void changeSortOrder(int sortOrder) {
        this.sortOrder = sortOrder;
    }

    /** 부서장(팀장): 이 부서의 팀장 줄({@code TEAM_LEAD}). 결재 권한 판단에 사용. 없으면 null. */
    public Employee getLead() {
        return roleAssignments.stream()
                .filter(RoleAssignment::isTeamLead)
                .map(RoleAssignment::getEmployee)
                .findFirst()
                .orElse(null);
    }

    /**
     * 부서장 지정·해제(팀장 줄을 옮긴다). 다른 사람으로 바뀌면(비우기 포함) 자동 승인 설정(신청·취소)을 끈다: 앞 팀장이 켠 설정으로
     * 새 팀장 이름의 자동 승인이 나가지 않게, 새 팀장이 "팀 › 설정"에서 다시 켠다(2026-10-20 사용자 결정).
     * 같은 사람을 다시 지정하면 그대로 둔다.
     */
    public void assignLead(Employee lead) {
        Employee current = getLead();
        if (sameEmployee(current, lead)) {
            return;
        }
        this.autoApproveRequests = false;
        this.autoApproveCancellations = false;
        if (current != null) {
            current.removeTeamLead(this);
        }
        if (lead != null) {
            lead.addTeamLead(this);
        }
    }

    /** 권한 줄을 부서 쪽 목록에 더한다. {@link Employee} 가 줄을 만들 때만 부른다. */
    public void linkRole(RoleAssignment role) {
        roleAssignments.add(role);
    }

    /** 권한 줄을 부서 쪽 목록에서 뺀다. {@link Employee} 가 줄을 지울 때만 부른다. */
    public void unlinkRole(RoleAssignment role) {
        roleAssignments.remove(role);
    }

    private static boolean sameEmployee(Employee a, Employee b) {
        if (a == b) {
            return true;
        }
        return a != null && b != null && a.getId() != null && a.getId().equals(b.getId());
    }

    /** 신청·취소 자동 승인 중 하나라도 켜져 있음. */
    public boolean hasAutoApproval() {
        return autoApproveRequests || autoApproveCancellations;
    }

    /** 자동 승인 설정(신청·취소). */
    public void changeAutoApproval(boolean requests, boolean cancellations) {
        this.autoApproveRequests = requests;
        this.autoApproveCancellations = cancellations;
    }

    /**
     * 자신부터 최상위까지의 부서(자신 → 상위 → … 순서).
     * 부서가 서로를 상위로 가리키는 고리가 있어도 이미 지나온 부서에서 멈춘다(보안 점검 M3: 동시 이동으로 고리가 생겼을 때
     * 리포트·결재 경로가 끝없이 돌던 것). id 가 없는(저장 전) 부서는 객체로 구분한다.
     */
    public List<Department> selfAndAncestors() {
        List<Department> chain = new ArrayList<>();
        Set<Long> seenIds = new HashSet<>();
        Set<Department> seenUnsaved = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Department d = this; d != null; d = d.getParent()) {
            boolean first = d.getId() != null ? seenIds.add(d.getId()) : seenUnsaved.add(d);
            if (!first) {
                break;
            }
            chain.add(d);
        }
        return chain;
    }

    public Long getParentId() {
        return parent != null ? parent.getId() : null;
    }

    public Long getLeadId() {
        Employee lead = getLead();
        return lead != null ? lead.getId() : null;
    }
}
