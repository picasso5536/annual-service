package com.company.leave.batch;

import com.company.leave.backup.BackupSchedule;
import com.company.leave.backup.BackupSettings;
import com.company.leave.backup.BackupSettingsService;
import com.company.leave.calendar.holiday.HolidaySyncService;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.leave.LeavePromotionService;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.policy.dto.PolicyDtos;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 정책 → 자동화 탭: 자동 작업(스케줄러) 목록과 마지막 실행 결과, 연차 촉진 자동 발송 설정.
 */
@Service
@RequiredArgsConstructor
public class AutomationService {

    private final PolicyService policyService;
    private final LeavePromotionService promotionService;
    private final HolidaySyncService holidaySyncService;
    private final JobRunRecorder recorder;
    private final BackupSettingsService backupSettingsService;
    private final EmployeeRepository employeeRepository;

    /** 작업 상태: 항상 실행, 켜짐, 꺼짐, 설정 없음(실행해도 건너뜀). */
    public enum State { ALWAYS, ON, OFF, NOT_CONFIGURED }

    /**
     * 자동 작업 한 개.
     *
     * @param lastSuccess 마지막 실행 성공 true, 실패 false, 건너뜀 null(실행 기록이 없으면 lastStartedAt 도 null)
     */
    public record Job(String key, String name, String description, String schedule, State state,
                      Instant lastStartedAt, Instant lastFinishedAt, Boolean lastSuccess, String lastMessage) {
    }

    public record Overview(boolean promotionEnabled, List<Integer> promotionMonths,
                           List<LeavePromotionService.AutoTarget> promotionPreview, List<Job> jobs) {
    }

    @Transactional(readOnly = true)
    public Overview overview() {
        LeavePolicy policy = policyService.getActivePolicy();
        Map<String, JobRunRecorder.Run> runs = recorder.lastRuns();
        BackupSettings backup = backupSettingsService.current();
        List<Job> jobs = List.of(
                job(runs, JobRunRecorder.HOLIDAY_SYNC, "공휴일 동기화", "매일 00:10",
                        "올해·내년 공휴일을 공공데이터 API에서 받아 저장합니다. 새로 생긴 공휴일이 걸친 휴가는 일수를 다시 "
                                + "계산하고, 근무일이 없어지면 자동 취소합니다. 올해 공휴일이 비어 있으면 서버를 시작할 때도 한 번 "
                                + "받습니다. API를 쓸 수 없으면 날짜가 고정된 양력 공휴일 8일(신정·삼일절·어린이날·현충일·광복절·개천절·"
                                + "한글날·크리스마스) 중 빠진 날짜를 채웁니다(이미 있는 날짜는 그대로). 설·추석 등 음력 공휴일과 "
                                + "대체공휴일은 들어가지 않습니다.",
                        holidaySyncService.isConfigured() ? State.ALWAYS : State.NOT_CONFIGURED),
                job(runs, JobRunRecorder.LEAVE_GRANT, "연차 부여·소멸",
                        "매일 " + PolicyDtos.formatRunTime(policy.getGrantRunTime()),
                        "직원마다 지금 연차 기간(입사 기념일부터 1년)의 연차를 부여·재계산합니다. 입사 첫해는 월차가 "
                                + "쌓이고, 기념일이 지나 새 기간이 시작되면 지난 기간 남은 연차는 소멸하고 당겨쓴 연차는 새 기간에서 차감합니다. "
                                + "실행 시각은 연차 정책 탭에서 바꿉니다.",
                        State.ALWAYS),
                job(runs, JobRunRecorder.PROMOTION_AUTO, "연차 촉진 자동 발송", "매일 09:00",
                        "사용 기한이 정한 시기(" + monthsLabel(policy.getPromotionMonths()) + ")에 들어온 직원에게 남은 연차 "
                                + "안내 메일과 앱 알림을 보냅니다.",
                        policy.isPromotionEnabled() ? State.ON : State.OFF),
                job(runs, JobRunRecorder.BACKUP_AUTO, "자동 백업", backup.schedule().label(),
                        "DB 전체를 서버 백업 폴더에 파일로 저장하고, 보관 기간이 지난 자동 백업을 지웁니다. 실패하면 "
                                + "시스템 관리자·인사관리자에게 알림과 메일을 보냅니다. 설정은 백업 탭에서 바꿉니다.",
                        backup.isEnabled() ? State.ON : State.OFF),
                job(runs, JobRunRecorder.RESET_TOKEN_CLEANUP, "비밀번호 재설정 링크 정리", "매일 04:30",
                        "비밀번호 찾기 메일로 보낸 재설정 링크 가운데 이미 썼거나 유효 시간(30분)이 지난 것을 지웁니다. "
                                + "아직 쓸 수 있는 링크는 지우지 않습니다.",
                        State.ALWAYS),
                job(runs, JobRunRecorder.AUDIT_PARTITION, "이벤트 로그 연도 칸 준비", "매일 00:20",
                        "이벤트 로그는 한국 시간 연도별 칸에 나누어 저장합니다. 올해·내년 칸이 없으면 만듭니다. 칸이 없는 "
                                + "연도의 기록은 저장되지 않으므로 내년 칸을 미리 만들어 둡니다. 서버를 시작할 때와 데이터를 "
                                + "복원한 직후에도 한 번 확인합니다.",
                        State.ALWAYS));
        return new Overview(policy.isPromotionEnabled(), policy.getPromotionMonths(),
                promotionService.autoPreview(), jobs);
    }

    /**
     * 연차 부여·소멸 실행 시각을 고를 때 다른 자동 작업과 같은 시각이면 안내 문장(막지 않음). 자동 백업 설정 화면의
     * 겹침 안내와 같은 문장이다. 자동 백업은 켜져 있을 때 1년 동안의 실행 시각 중 같은 시각이 있으면 겹친다고 본다.
     *
     * @param time "HH:mm"
     * @throws com.company.leave.common.exception.BusinessException 형식이 다르면 INVALID_INPUT
     */
    @Transactional(readOnly = true)
    public List<String> grantRunTimeWarnings(String time) {
        LocalTime t = PolicyService.parseRunTime(time);
        if (t == null) {
            return List.of();
        }
        List<String> jobs = new ArrayList<>();
        if (BackupSchedule.FIXED_JOBS.containsKey(t)) {
            jobs.add(BackupSchedule.FIXED_JOBS.get(t));
        }
        BackupSettings backup = backupSettingsService.current();
        if (backup.isEnabled() && backup.schedule().timesOfDay().contains(t)) {
            jobs.add("자동 백업(" + backup.schedule().label() + ")");
        }
        return jobs.stream().map(job -> job + "과 같은 시각에 실행됩니다. 서로 겹치지 않는 시각을 권장합니다.").toList();
    }

    /** 발송 시기를 바꾸는 중(저장 전)에 그 시기로 보낼 대상 미리보기. */
    public List<LeavePromotionService.AutoTarget> previewPromotion(List<Integer> months) {
        return promotionService.autoPreview(months);
    }

    /** 연차 촉진 자동 발송 ON/OFF·발송 시기 저장. */
    @Transactional
    public Overview updatePromotion(boolean enabled, List<Integer> months) {
        policyService.updateAutomation(enabled, months);
        return overview();
    }

    private Job job(Map<String, JobRunRecorder.Run> runs, String key, String name, String schedule,
                    String description, State state) {
        JobRunRecorder.Run run = runs.get(key);
        return new Job(key, name, description, schedule, state,
                run != null ? run.startedAt() : null, run != null ? run.finishedAt() : null,
                run != null ? run.success() : null, run != null ? withNames(run.message()) : null);
    }

    /**
     * 실행 기록 문구의 "직원 #12" 를 지금 이름으로 바꿔 보여 준다. 기록(암호화하지 않는 표)과 서버 로그에는 번호만 남는다
     * ({@link JobRunRecorder#EMPLOYEE_REF}). 찾지 못한 번호는 그대로 둔다.
     */
    String withNames(String message) {
        if (message == null) {
            return null;
        }
        List<Long> ids = JobRunRecorder.EMPLOYEE_REF.matcher(message).results()
                .map(r -> Long.valueOf(r.group(1))).distinct().toList();
        if (ids.isEmpty()) {
            return message;
        }
        Map<Long, String> names = employeeRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(Employee::getId, Employee::getName));
        return JobRunRecorder.EMPLOYEE_REF.matcher(message).replaceAll(r -> Matcher.quoteReplacement(
                names.getOrDefault(Long.valueOf(r.group(1)), r.group())));
    }

    /** [6, 2] → "기한 6개월 전·2개월 전" */
    static String monthsLabel(List<Integer> months) {
        return "기한 " + String.join("·", months.stream().map(m -> m + "개월 전").toList());
    }
}
