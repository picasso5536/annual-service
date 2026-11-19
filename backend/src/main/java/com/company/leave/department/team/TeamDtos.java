package com.company.leave.department.team;

import com.company.leave.leave.dto.LeaveRequestDtos;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** "팀" 메뉴: 팀원 현황과 자동 승인 설정. */
public final class TeamDtos {

    private TeamDtos() {
    }

    /**
     * 맡은 부서 하나의 자동 승인 설정(그 부서 팀장이 결재하는 팀원 신청에 적용).
     *
     * @param waitingRequests      신청 스위치를 켜면 처리될 결재 대기 신청(날짜가 지난 것 포함, 승인 검사에 걸리면 남음)
     * @param waitingCancellations 취소 스위치를 켜면 확정될 취소 요청(시작 전 휴가만)
     * @param vacantTop            팀장 공석인 최상위 부서: 위로 끝까지 결재 팀장이 없는 신청(하위 부서 팀장 본인 휴가, 팀장 없는
     *                             부서 사원 휴가)에 적용되고, 인사관리자·시스템 관리자가 다룬다(2026-10-28)
     * @param waitingAbsences      신청 스위치를 켜면 승인될 결재 대기 휴직(2026-11-19, 휴직 결정 3·7)
     */
    public record DepartmentSetting(Long departmentId, String departmentName, boolean requests,
                                    boolean cancellations, List<Waiting> waitingRequests,
                                    List<Waiting> waitingCancellations, boolean vacantTop,
                                    List<WaitingAbsence> waitingAbsences) {
    }

    /** 켜면 처리될 결재 한 건: 화면의 "홍길동 · 연차 · 2026-10-19 (1일)" */
    public record Waiting(Long requestId, String employeeName, String leaveTypeName, LocalDate startDate,
                          LocalDate endDate, BigDecimal days) {
    }

    /** 켜면 승인될 결재 대기 휴직 한 건: 화면의 "홍길동 · 휴직(육아휴직) · 2027-01-04 ~ 2027-06-30" */
    public record WaitingAbsence(Long absenceId, String employeeName, String typeName, LocalDate startDate,
                                 LocalDate endDate) {
    }

    /**
     * 내가 다룰 수 있는 자동 승인 설정. 설정은 부서마다만 있다.
     *
     * @param departments           내가 팀장인 부서(없으면 빈 목록). 인사관리자·시스템 관리자는 팀장 공석인 최상위 부서도
     * @param ownLeaveAutoApproved  내 본인 신청·취소는 설정과 상관없이 늘 자동(자가 승인할 수 있는 사람, 2026-10-21)
     */
    public record Settings(List<DepartmentSetting> departments, boolean ownLeaveAutoApproved) {
    }

    public record DepartmentSwitches(@NotNull Long departmentId, boolean requests, boolean cancellations) {
    }

    /**
     * 저장. 보낸 것만 바꾼다(departments 에 없는 부서는 그대로). 맡지 않은 부서를 보내면 FORBIDDEN.
     * 목록 안의 빈 칸({@code [null]})은 400 으로 막는다(목록에 붙은 @Valid 만으로는 null 칸을 거르지 못해 500 이 났다, 2026-11-19 점검 L3).
     */
    public record SaveRequest(@Size(max = 200) List<@NotNull @Valid DepartmentSwitches> departments) {
    }

    /**
     * 저장 결과. 스위치를 켜는 순간 이미 들어온 결재도 처리한다(2026-10-20 사용자 결정).
     *
     * @param approved    켜면서 자동 승인한 결재 대기 신청 수
     * @param leftPending 사람이 처리하도록 남은 수(승인 검사에 걸린 신청, 이미 시작한 휴가의 취소 요청)
     * @param cancelled   켜면서 확정한 취소 요청 수
     * @param leftReasons 남은 건마다 "이름 날짜: 사유"(남은 휴직 포함)
     * @param approvedAbsences 켜면서 승인한 결재 대기 휴직 수(2026-11-19)
     */
    public record SaveResult(Settings settings, int approved, int leftPending, int cancelled,
                             List<String> leftReasons, int approvedAbsences) {
    }

    /**
     * 팀원 한 명의 현황.
     *
     * @param remainingDays 지금 연차 기간의 남은 연차
     * @param today         오늘 걸친 휴가(결재 대기·승인·취소 요청 중)
     * @param thisWeek      이번 주(월~일)에 걸친 휴가(같은 상태)
     * @param pendingCount  결재 대기 수(신청 + 취소 요청)
     * @param departmentId  대표 소속 부서(화면의 부서 필터로 하위 팀을 나눠 볼 때 씀, 2026-10-21). 없으면 null
     * @param departmentIds 소속 부서 전부(여러 팀을 맡은 팀장은 맡은 팀 모두). 부서 필터가 이 중 하나라도 맞으면 보인다
     * @param teamIds       보는 팀장이 맡은 부서 중 이 사람이 속한 부서(하위 포함). 여러 팀을 맡은 팀장이 팀마다 따로 볼 때 쓴다
     *                      (2026-10-23 사용자 결정)
     */
    public record Member(Long id, String name, Long departmentId, List<Long> departmentIds, List<Long> teamIds,
                         String departmentName, String position,
                         BigDecimal remainingDays,
                         List<LeaveRequestDtos.DayLeave> today, List<LeaveRequestDtos.DayLeave> thisWeek,
                         int pendingCount) {
    }

    /**
     * 같은 부서 동료 한 명(사원용 팀원 현황, 2026-10-21). 남은 연차·결재 대기 수는 담지 않는다.
     *
     * @param today    오늘 걸친 휴가(승인·취소 요청 중. 결재 대기는 캘린더처럼 동료에게 보이지 않는다)
     * @param thisWeek 이번 주(월~일)에 걸친 휴가(같은 상태)
     */
    public record Colleague(Long id, String name, String departmentName, String position,
                            List<LeaveRequestDtos.DayLeave> today, List<LeaveRequestDtos.DayLeave> thisWeek) {
    }
}
