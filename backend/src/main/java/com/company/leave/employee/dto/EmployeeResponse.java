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
        boolean systemAccount) {

    public static EmployeeResponse from(Employee e) {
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
                e.isSystemAccount());
    }
}
