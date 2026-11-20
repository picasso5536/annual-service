package com.company.leave.employee.dto;

import com.company.leave.common.validation.PhoneNumber;
import com.company.leave.common.validation.SingleLine;
import com.company.leave.employee.domain.Role;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;

public final class EmployeeRequests {

    private EmployeeRequests() {
    }

    public record Create(
            @NotBlank @Email @Size(max = 255) String email,
            @NotBlank @Size(max = 100) @SingleLine(label = "이름") String name,
            /** 소속 부서. 팀장이면 맡을 부서(여럿, 맡은 부서 전부에 동시 소속), 그 밖은 하나(비우면 미배정) */
            @Size(max = 50) List<Long> departmentIds,
            /** 직급(시스템 관리 › 직급 목록의 id). 비우면 없음 */
            Long positionId,
            @Size(max = 30) @SingleLine(label = "전화번호") @PhoneNumber String phone,
            @NotNull LocalDate hireDate,
            /** 권한(팀장·인사관리자, 둘 다 가능). 비우면 사원. 인사관리자는 최상위 부서에 둔다 */
            @Size(max = 4) List<Role> roles,
            /**
             * 다른 팀장이 있는 부서를 맡기면 그 팀장과 교체한다(화면이 "팀장이 A → B님으로 교체됩니다"를 확인받고 true 로 보낸다,
             * 2026-10-26 사용자 결정). 비우거나 false 면 예전처럼 막는다(엑셀 등록 등).
             */
            Boolean replaceLeads) {

        /** 교체 없이(다른 팀장이 있는 부서면 막음) */
        public Create(String email, String name, List<Long> departmentIds, Long positionId, String phone,
                LocalDate hireDate, List<Role> roles) {
            this(email, name, departmentIds, positionId, phone, hireDate, roles, null);
        }

        public boolean replacesLeads() {
            return Boolean.TRUE.equals(replaceLeads);
        }
    }

    /** email: 관리 전용 계정은 아이디(admin)가 바뀌지 않으므로 비워 보낸다. 그 외 직원은 필수. */
    public record Update(
            @Email @Size(max = 255) String email,
            @NotBlank @Size(max = 100) @SingleLine(label = "이름") String name,
            /** 소속 부서. 팀장이면 맡을 부서(여럿, 맡은 부서 전부에 동시 소속), 그 밖은 하나(비우면 미배정) */
            @Size(max = 50) List<Long> departmentIds,
            /** 직급(시스템 관리 › 직급 목록의 id). 비우면 없음 */
            Long positionId,
            @Size(max = 30) @SingleLine(label = "전화번호") @PhoneNumber String phone,
            @NotNull LocalDate hireDate,
            /** 권한(팀장·인사관리자, 둘 다 가능). 비우면 사원. 인사관리자는 최상위 부서에 둔다 */
            @Size(max = 4) List<Role> roles,
            /**
             * 다른 팀장이 있는 부서를 맡기면 그 팀장과 교체한다(화면이 "팀장이 A → B님으로 교체됩니다"를 확인받고 true 로 보낸다,
             * 2026-10-26 사용자 결정). 비우거나 false 면 예전처럼 막는다(엑셀 등록 등).
             */
            Boolean replaceLeads) {

        /** 교체 없이(다른 팀장이 있는 부서면 막음) */
        public Update(String email, String name, List<Long> departmentIds, Long positionId, String phone,
                LocalDate hireDate, List<Role> roles) {
            this(email, name, departmentIds, positionId, phone, hireDate, roles, null);
        }

        public boolean replacesLeads() {
            return Boolean.TRUE.equals(replaceLeads);
        }
    }

    public record ChangeMyPassword(
            @NotBlank String currentPassword,
            @NotBlank @Size(min = 8, max = 72) String newPassword) {
    }

    /** 본인이 바꾸는 칸: 이름·전화번호. 직급은 인사관리자만 부여한다(2026-10-27 사용자 결정) */
    public record UpdateMyProfile(
            @NotBlank @Size(max = 100) @SingleLine(label = "이름") String name,
            @Size(max = 30) @SingleLine(label = "전화번호") @PhoneNumber String phone) {
    }
}
