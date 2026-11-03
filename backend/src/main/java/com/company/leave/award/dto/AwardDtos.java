package com.company.leave.award.dto;

import com.company.leave.common.validation.SingleLine;
import com.company.leave.award.domain.AwardItem;
import com.company.leave.award.domain.AwardKind;
import com.company.leave.award.domain.AwardStatus;
import com.company.leave.award.domain.LeaveAward;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** 일반 포상(항목·신청·지급·회수) 요청과 응답. */
public final class AwardDtos {

    private AwardDtos() {
    }

    /** 지급 한 번에 고를 수 있는 사람 수 */
    public static final int MAX_GRANT_EMPLOYEES = 200;

    public record Item(Long id, String name, String description, BigDecimal days, int sortOrder) {
        public static Item from(AwardItem i) {
            return new Item(i.getId(), i.getName(), i.getDescription(), i.getDays(), i.getSortOrder());
        }
    }

    /** @param sortOrder null 이면 추가는 맨 뒤, 수정은 지금 순서 그대로 */
    public record ItemRequest(
            @NotBlank @Size(max = 60) @SingleLine(label = "포상 항목 이름") String name,
            @Size(max = 500) @SingleLine(label = "포상 항목 설명") String description,
            @NotNull @DecimalMin("0.5") @DecimalMax("30") BigDecimal days,
            Integer sortOrder) {
    }

    /** @param autoApprove 포상 신청 자동 승인(켜면 신청과 함께 승인) */
    public record Settings(boolean autoApprove) {
    }

    public record ApplyRequest(@NotNull Long itemId, @Size(max = 500) String reason) {
    }

    public record RejectRequest(@Size(max = 500) String reason) {
    }

    public record RevokeRequest(@NotBlank @Size(max = 500) String reason) {
    }

    public record GrantRequest(
            @NotNull Long itemId,
            @NotEmpty @Size(max = MAX_GRANT_EMPLOYEES) List<Long> employeeIds,
            @Size(max = 500) String reason) {
    }

    /**
     * 포상 기록 하나.
     *
     * @param appliedYear 일수를 더한 연차 기간(승인·지급 전에는 null)
     * @param revocable   지금 회수할 수 있는지(승인 상태이고 더한 기간이 아직 끝나지 않음). 인사관리자 목록에만, 그 밖은 null
     * @param remaining   더한 기간의 지금 잔여(회수하면 마이너스가 되는지 화면이 경고). 인사관리자 목록에만, 그 밖은 null
     */
    public record Award(Long id, Long employeeId, String employeeName, String teamNames,
                        EmployeeStatus employeeStatus, Long itemId, String itemName, String itemDescription,
                        BigDecimal days, AwardKind kind, AwardStatus status, String reason, Integer appliedYear,
                        boolean autoApproved, String decidedByName, Instant decidedAt, String rejectReason,
                        String revokedByName, Instant revokedAt, String revokeReason, Instant createdAt,
                        Boolean revocable, BigDecimal remaining) {

        public static Award from(LeaveAward a) {
            return from(a, null, null);
        }

        public static Award from(LeaveAward a, Boolean revocable, BigDecimal remaining) {
            Employee e = a.getEmployee();
            return new Award(a.getId(), e.getId(), e.getName(), e.getTeamNames(), e.getStatus(),
                    a.getItem() != null ? a.getItem().getId() : null, a.getItemName(), a.getItemDescription(),
                    a.getDays(), a.getKind(), a.getStatus(), a.getReason(), a.getAppliedYear(), a.isAutoApproved(),
                    a.getDecidedBy() != null ? a.getDecidedBy().getName() : null, a.getDecidedAt(),
                    a.getRejectReason(), a.getRevokedBy() != null ? a.getRevokedBy().getName() : null,
                    a.getRevokedAt(), a.getRevokeReason(), a.getCreatedAt(), revocable, remaining);
        }
    }
}
