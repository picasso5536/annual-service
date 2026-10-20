package com.company.leave.team;

import com.company.leave.leave.dto.LeaveRequestDtos;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

/** "팀" 메뉴: 팀원 현황과 자동 승인 설정. */
public final class TeamDtos {

    private TeamDtos() {
    }

    /** 신청·취소 자동 승인 스위치 한 쌍. */
    public record Switches(boolean requests, boolean cancellations) {
    }

    /** 맡은 부서 하나의 자동 승인 설정. */
    public record DepartmentSetting(Long departmentId, String departmentName, boolean requests,
                                    boolean cancellations) {
    }

    /**
     * 내가 다룰 수 있는 자동 승인 설정.
     *
     * @param departments 내가 팀장인 부서(없으면 빈 목록)
     * @param self        내 연차 자동 승인. 자가 승인할 수 있는 사람(위에 결재할 팀장이 없음)만, 그 외 null
     * @param leadless    팀장 없는 부서 설정. 인사관리자·시스템 관리자만, 그 외 null
     */
    public record Settings(List<DepartmentSetting> departments, Switches self, Switches leadless) {
    }

    public record DepartmentSwitches(@NotNull Long departmentId, boolean requests, boolean cancellations) {
    }

    /**
     * 저장. 보낸 것만 바꾼다(departments 에 없는 부서, null 인 self·leadless 는 그대로).
     * 다룰 수 없는 설정을 보내면 FORBIDDEN.
     */
    public record SaveRequest(@Valid @Size(max = 200) List<DepartmentSwitches> departments, Switches self,
                              Switches leadless) {
    }

    /**
     * 저장 결과. 스위치를 켜는 순간 이미 들어온 결재도 처리한다(2026-10-20 사용자 결정).
     *
     * @param approved    켜면서 자동 승인한 결재 대기 신청 수
     * @param leftPending 승인 검사에 걸려 결재 대기로 남은 신청 수
     * @param cancelled   켜면서 확정한 취소 요청 수
     * @param leftReasons 결재 대기로 남은 신청마다 "이름 날짜: 사유"
     */
    public record SaveResult(Settings settings, int approved, int leftPending, int cancelled,
                             List<String> leftReasons) {
    }

    /**
     * 팀원 한 명의 현황.
     *
     * @param remainingDays 지금 연차 기간의 남은 연차
     * @param today         오늘 걸친 휴가(결재 대기·승인·취소 요청 중)
     * @param thisWeek      이번 주(월~일)에 걸친 휴가(같은 상태)
     * @param pendingCount  결재 대기 수(신청 + 취소 요청)
     */
    public record Member(Long id, String name, String departmentName, String position, BigDecimal remainingDays,
                         List<LeaveRequestDtos.DayLeave> today, List<LeaveRequestDtos.DayLeave> thisWeek,
                         int pendingCount) {
    }
}
