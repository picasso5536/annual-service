package com.company.leave.department;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.calendar.domain.CalendarEventAttendee;
import com.company.leave.calendar.repository.CalendarEventAttendeeRepository;
import com.company.leave.calendar.repository.CalendarEventRepository;
import com.company.leave.department.domain.Department;
import com.company.leave.department.dto.DepartmentRequests;
import com.company.leave.department.dto.DepartmentResponse;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.repository.EmployeeRepository;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class DepartmentService {

    private final DepartmentRepository departmentRepository;
    private final EmployeeRepository employeeRepository;
    private final CalendarEventRepository calendarEventRepository;
    private final CalendarEventAttendeeRepository attendeeRepository;

    /** 전체 부서를 트리 형태로 조회. */
    @Transactional(readOnly = true)
    public List<DepartmentResponse> getTree() {
        List<Department> all = departmentRepository.findAllByOrderBySortOrderAscNameAsc();
        Map<Long, Long> direct = memberCountMap();
        Map<Long, Long> total = withSubtree(all, direct);

        Map<Long, DepartmentResponse> nodes = new HashMap<>();
        for (Department d : all) {
            String leadName = d.getLead() != null ? d.getLead().getName() : null;
            nodes.put(d.getId(), DepartmentResponse.of(d, leadName,
                    total.getOrDefault(d.getId(), 0L), direct.getOrDefault(d.getId(), 0L)));
        }

        List<DepartmentResponse> roots = new ArrayList<>();
        for (Department d : all) {
            DepartmentResponse node = nodes.get(d.getId());
            if (d.getParentId() == null) {
                roots.add(node);
            } else {
                DepartmentResponse parent = nodes.get(d.getParentId());
                if (parent != null) {
                    parent.children().add(node);
                } else {
                    roots.add(node);
                }
            }
        }
        return roots;
    }

    @Transactional(readOnly = true)
    public List<DepartmentResponse> getFlat() {
        List<Department> all = departmentRepository.findAllByOrderBySortOrderAscNameAsc();
        Map<Long, Long> direct = memberCountMap();
        Map<Long, Long> total = withSubtree(all, direct);
        return all.stream()
                .map(d -> DepartmentResponse.of(d,
                        d.getLead() != null ? d.getLead().getName() : null,
                        total.getOrDefault(d.getId(), 0L), direct.getOrDefault(d.getId(), 0L)))
                .toList();
    }

    /**
     * 부서 만들기. 최상위 부서는 하나만 둔다(2026-10-26 사용자 결정): 최상위가 이미 있으면 상위 부서를 꼭 골라야 한다.
     * 인사관리자·시스템관리자 줄이 최상위 부서에 붙고, 인사 화면은 최상위를 회사로 보기 때문이다.
     * 최상위("전체")는 처음 설치 때 마이그레이션 V1 이 만들고, 그 부서에는 관리 전용 계정의 시스템관리자 줄이 있어 지울 수 없다.
     */
    @Transactional
    public DepartmentResponse create(DepartmentRequests.Create req) {
        // 상위 부서가 동시에 삭제되는 경우와 겹치지 않게
        lockTree();
        if (req.parentId() == null && !departmentRepository.findByParentIsNullOrderBySortOrderAscNameAsc().isEmpty()) {
            throw new BusinessException(ErrorCode.DEPARTMENT_PARENT_REQUIRED);
        }
        Department parent = req.parentId() != null ? getEntity(req.parentId()) : null;
        int sortOrder = req.sortOrder() != null ? req.sortOrder() : 0;
        Department dept = new Department(req.name(), parent, sortOrder);
        Department saved = departmentRepository.save(dept);
        return toResponse(saved);
    }

    @Transactional
    public DepartmentResponse update(Long id, DepartmentRequests.Update req) {
        Department dept = getEntity(id);
        dept.rename(req.name());
        if (req.sortOrder() != null) {
            dept.changeSortOrder(req.sortOrder());
        }
        // 부서장은 여기서 받지 않는다. 팀장 지정(PUT /{id}/lead, EmployeeService.assignDepartmentLead)이나 사용자 관리에서
        // 정하고, 둘 다 TeamLeadAssigner 를 거친다. 팀장을 소속은 그대로 둔 채 부서장 칸에만 넣으면 결재 경로가 어긋나
        // 자기 휴가를 스스로 승인할 수 있게 되기 때문(팀장은 맡은 부서에 소속된다)
        return toResponse(dept);
    }

    /**
     * 부서 상·하위 이동. 자기 자신 또는 하위로의 이동은 순환이 되므로 금지.
     * 이동은 한 번에 하나씩 한다: 잠금 없이 "A 를 B 아래로", "B 를 A 아래로" 를 동시에 보내면 둘 다 검사를 통과해
     * A·B 가 서로를 상위로 가리키는 고리가 생겼다(보안 점검 M3). 잠금을 먼저 잡고, 기다린 뒤에 하위 부서를 다시 조회해 검사한다.
     * 최상위로 빼는 이동은 막는다(최상위 부서 하나, {@link #create}). 이미 최상위인 부서를 최상위로 두는 요청은 그대로 둔다.
     */
    @Transactional
    public DepartmentResponse move(Long id, DepartmentRequests.Move req) {
        lockTree();
        Department dept = getEntity(id);
        Long newParentId = req.newParentId();

        if (newParentId != null) {
            if (newParentId.equals(id)) {
                throw new BusinessException(ErrorCode.DEPARTMENT_CYCLE);
            }
            List<Long> subtree = departmentRepository.findSubtreeIds(id);
            if (subtree.contains(newParentId)) {
                throw new BusinessException(ErrorCode.DEPARTMENT_CYCLE);
            }
            dept.moveTo(getEntity(newParentId));
        } else if (dept.getParentId() != null) {
            throw new BusinessException(ErrorCode.DEPARTMENT_PARENT_REQUIRED);
        }
        return toResponse(dept);
    }

    @Transactional
    public void delete(Long id) {
        // 이 부서 아래로 옮기거나 만드는 요청과 겹치지 않게(하위 부서 있음 검사를 그 뒤에 한다)
        lockTree();
        Department dept = getEntity(id);
        if (departmentRepository.existsByParentId(id)) {
            throw new BusinessException(ErrorCode.DEPARTMENT_HAS_CHILDREN);
        }
        // 팀장(다른 부서가 대표 소속인 겸임 팀장 포함)·인사관리자 줄이 걸린 부서도 소속이 있는 것으로 본다
        if (employeeRepository.countByDepartmentId(id) > 0 || departmentRepository.hasRoleAssignments(id)) {
            throw new BusinessException(ErrorCode.DEPARTMENT_HAS_MEMBERS);
        }
        // 그 부서 전용 일정만 지운다. 휴가 일정은 남기고 부서 칸만 비워진다(FK ON DELETE SET NULL).
        calendarEventRepository.deleteDepartmentEvents(id);
        deleteEventsAttendedOnlyBy(id);
        departmentRepository.delete(dept);
    }

    /**
     * 참석 대상이 이 부서 하나뿐인 등록 일정을 지운다(부서 전용 일정과 같이 알림 없이).
     * 부서를 지우면 DB 가 그 부서의 참석 대상 줄을 함께 지우는데(V24 ON DELETE CASCADE), 참석 대상이 하나도 안 남은 일정은
     * "참석 대상 없음 = 전체 일정"이 되어 모두에게 보이고 그 뒤 알림도 전원에게 갔다(Fable 점검 2026-11-12 L8).
     * 다른 팀·사람이 참석 대상으로 남는 일정은 그대로 두고 이 부서만 빠진다.
     */
    private void deleteEventsAttendedOnlyBy(Long departmentId) {
        List<Long> eventIds = attendeeRepository.findByDepartmentId(departmentId).stream()
                .map(CalendarEventAttendee::getEventId)
                .distinct()
                .toList();
        if (eventIds.isEmpty()) {
            return;
        }
        Map<Long, List<CalendarEventAttendee>> byEvent = attendeeRepository.findByEventIdIn(eventIds).stream()
                .collect(Collectors.groupingBy(CalendarEventAttendee::getEventId));
        List<Long> orphaned = eventIds.stream()
                .filter(eventId -> byEvent.getOrDefault(eventId, List.of()).stream()
                        .allMatch(a -> departmentId.equals(a.getDepartmentId())))
                .toList();
        if (!orphaned.isEmpty()) {
            calendarEventRepository.deleteAllByIdInBatch(orphaned);
        }
    }

    @Transactional(readOnly = true)
    public Department getEntity(Long id) {
        return departmentRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.DEPARTMENT_NOT_FOUND));
    }

    /** 부서 구조 잠금({@link DepartmentRepository#lockTree}). 트랜잭션 맨 앞에서, 엔티티를 읽기 전에 부른다. */
    private void lockTree() {
        departmentRepository.lockTree(DepartmentRepository.TREE_LOCK_KEY);
    }

    private DepartmentResponse toResponse(Department d) {
        Map<Long, Long> direct = memberCountMap();
        long own = direct.getOrDefault(d.getId(), 0L);
        long total = withSubtree(departmentRepository.findAllByOrderBySortOrderAscNameAsc(), direct)
                .getOrDefault(d.getId(), own);
        return DepartmentResponse.of(d,
                d.getLead() != null ? d.getLead().getName() : null,
                total, own);
    }

    /**
     * 하위 부서까지 합친 인원: 각 부서의 직속 인원을 자기와 모든 상위 부서에 더한다.
     * 목록에 없는 상위(고아)에서 멈추고, 혹시 모를 순환에서도 멈춘다.
     */
    static Map<Long, Long> withSubtree(List<Department> all, Map<Long, Long> direct) {
        Set<Long> ids = new HashSet<>();
        all.forEach(d -> ids.add(d.getId()));
        Map<Long, Long> total = new HashMap<>();
        for (Department d : all) {
            long count = direct.getOrDefault(d.getId(), 0L);
            Set<Long> seen = new HashSet<>();
            for (Department p = d; p != null && ids.contains(p.getId()) && seen.add(p.getId()); p = p.getParent()) {
                total.merge(p.getId(), count, Long::sum);
            }
        }
        return total;
    }

    private Map<Long, Long> memberCountMap() {
        Map<Long, Long> map = new HashMap<>();
        for (Object[] row : employeeRepository.countGroupByDepartment()) {
            map.put((Long) row[0], (Long) row[1]);
        }
        return map;
    }
}
