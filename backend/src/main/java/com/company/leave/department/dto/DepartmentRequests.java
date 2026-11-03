package com.company.leave.department.dto;

import com.company.leave.common.validation.SingleLine;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 부서 관련 요청 DTO 모음.
 */
public final class DepartmentRequests {

    private DepartmentRequests() {
    }

    /** 부서장은 받지 않는다(보내도 무시): 사용자 관리의 맡을 부서나 {@link AssignLead} 로 정한다 */
    public record Create(
            @NotBlank @Size(max = 100) @SingleLine(label = "부서명") String name,
            Long parentId,
            Integer sortOrder) {
    }

    /** 부서장은 받지 않는다(보내도 무시). {@link Create} */
    public record Update(
            @NotBlank @Size(max = 100) @SingleLine(label = "부서명") String name,
            Integer sortOrder) {
    }

    /**
     * 부서 수정 창의 팀장 지정(2026-10-26 사용자 결정). employeeId 가 null 이면 공석.
     * replaceLead: 다른 팀장이 있는 부서를 맡기면 교체한다(화면에서 "팀장을 교체할까요?"를 확인받았을 때만 true).
     */
    public record AssignLead(Long employeeId, Boolean replaceLead) {
        public boolean replacesLead() {
            return Boolean.TRUE.equals(replaceLead);
        }
    }

    /** 부서 이동: 새 상위 부서. 최상위는 하나만 두므로 null(최상위로)은 이미 최상위인 부서에만 된다 */
    public record Move(Long newParentId) {
    }
}
