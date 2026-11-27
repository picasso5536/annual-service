package com.company.leave.employee.dto;

import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import java.time.LocalDate;
import java.util.List;

public record EmployeeResponse(
        Long id,
        String email,
        String name,
        /** 대표 소속 부서 */
        Long departmentId,
        /** 소속 표시: 팀장이 여러 팀을 맡으면 "1팀, 2팀" */
        String departmentName,
        /** 소속 부서 전부(팀장은 맡은 팀 전부, 대표 소속이 맨 앞). 부서가 없으면 빈 목록 */
        List<Long> departmentIds,
        /** 직급 id(시스템 관리 › 직급). 없으면 null */
        Long positionId,
        /** 직급 이름 */
        String position,
        String phone,
        LocalDate hireDate,
        EmployeeStatus status,
        /** 대표 권한: 가진 권한 중 가장 높은 것(권한 검사·목록 표시) */
        Role role,
        /** 가진 권한 전부(높은 순). 비면 사원. 예: 인사관리자 + 팀장 */
        List<Role> roles,
        /** 관리 전용 계정(아이디 admin). 아이디·권한을 바꾸거나 퇴사 처리할 수 없다 */
        boolean systemAccount,
        /**
         * 오늘(한국 날짜) 이 직원이 들어 있는 확정(승인)된 휴직의 기간. 재직 중이고 오늘 휴직 중일 때만 있고, 그 밖(결재 대기 휴직,
         * 퇴사자)은 null. 상태(ACTIVE·RESIGNED)는 그대로 두고 화면이 이 값으로 "휴직"을 보여 준다
         * (docs/decisions/2026-11-17-leave-of-absence.md 결정 1·9). 사유는 싣지 않는다.
         * 목록·단건 조회만 채우고, 추가·수정·내 프로필 응답은 늘 null 이다
         */
        Absence absence,
        /** 퇴사일. 퇴사자만 있고 재직자는 null(사용자 수정 창의 상태 배지 "퇴사 · 퇴사일 …") */
        LocalDate resignedDate) {

    /** 오늘 들어 있는 확정된 휴직의 기간(시작일·종료일 포함) */
    public record Absence(LocalDate startDate, LocalDate endDate) {
    }

    /** 휴직 기간·퇴사일 없이 만든다(그 정보가 필요 없는 응답·테스트) */
    public EmployeeResponse(Long id, String email, String name, Long departmentId, String departmentName,
                            List<Long> departmentIds, Long positionId, String position, String phone,
                            LocalDate hireDate, EmployeeStatus status, Role role, List<Role> roles,
                            boolean systemAccount) {
        this(id, email, name, departmentId, departmentName, departmentIds, positionId, position, phone, hireDate,
                status, role, roles, systemAccount, null, null);
    }

    /** 휴직 기간 없이(휴직 중이 아닌 것으로) 만든다 */
    public static EmployeeResponse from(Employee e) {
        return from(e, null);
    }

    /** 오늘 들어 있는 확정된 휴직의 기간과 함께. 퇴사자는 휴직 기록이 있어도 휴직으로 싣지 않는다(결정 9) */
    public static EmployeeResponse from(Employee e, Absence absence) {
        return new EmployeeResponse(
                e.getId(),
                e.getEmail(),
                e.getName(),
                e.getDepartmentId(),
                e.getTeamNames(),
                e.getMemberDepartmentIds(),
                e.getPositionId(),
                e.getPosition(),
                e.getPhone(),
                e.getHireDate(),
                e.getStatus(),
                e.getRole(),
                e.getRoles(),
                e.isSystemAccount(),
                e.getStatus() == EmployeeStatus.RESIGNED ? null : absence,
                e.getStatus() == EmployeeStatus.RESIGNED ? e.getResignedDate() : null);
    }
}
