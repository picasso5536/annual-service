package com.company.leave.auth.dto;

import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

public record MeResponse(
        Long id,
        String email,
        String name,
        String position,
        String phone,
        /** 대표 소속 부서 */
        Long departmentId,
        /** 소속 표시: 팀장이 여러 팀을 맡으면 "1팀, 2팀" */
        String departmentName,
        /** 소속 부서 전부(팀장은 맡은 팀 모두) */
        List<Long> departmentIds,
        /** 입사일(내 정보 화면 표시용) */
        LocalDate hireDate,
        /** 대표 권한: 가진 권한 중 가장 높은 것. 상위 권한은 하위 권한의 기능을 모두 쓴다 */
        Role role,
        /** 가진 권한 전부(높은 순). 비면 사원 */
        List<Role> roles,
        boolean passwordChangeRequired,
        /**
         * 처음 관리 계정이라 첫 로그인 때 아이디도 바꿔야 한다(아이디가 아직 admin 인 관리 전용 계정, 2026-11-12).
         * true 면 화면은 비밀번호 변경 창에 새 아이디 칸을 더해 보여 주고, 서버는 그 변경 말고 다른 API 를 막는다.
         */
        boolean loginIdChangeRequired,
        /** 관리 전용 계정(직원 아님): 휴가 신청·연차 부여 대상이 아니다. */
        boolean systemAccount,
        /** 메일 주소가 있는지(관리 전용 계정은 없다). 없으면 엑셀 비밀번호를 받을 재직자를 골라야 한다 */
        boolean hasMailAddress,
        /** 자동 로그아웃 시간(초). 화면은 이만큼 클릭·키보드·스크롤 입력이 없으면 로그아웃한다(서버 세션 만료와 같은 값) */
        long idleTimeoutSeconds) {

    public static MeResponse from(Employee e, Duration idleTimeout) {
        return new MeResponse(
                e.getId(),
                e.getEmail(),
                e.getName(),
                e.getPosition(),
                e.getPhone(),
                e.getDepartmentId(),
                e.getTeamNames(),
                e.getMemberDepartmentIds(),
                e.getHireDate(),
                e.getRole(),
                e.getRoles(),
                e.isPasswordChangeRequired(),
                e.isLoginIdChangeRequired(),
                e.isSystemAccount(),
                e.hasMailAddress(),
                idleTimeout.toSeconds());
    }
}
