package com.company.leave.report;

import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.absence.repository.LeaveOfAbsenceRepository;
import com.company.leave.calendar.domain.Holiday;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.common.validation.SingleLineValidator;
import com.company.leave.department.domain.Department;
import com.company.leave.employee.domain.Employee;
import com.company.leave.leave.LeaveBalanceService;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.AnnualDeductionMode;
import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.GrantBasis;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.ConditionalFormattingRule;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.FontFormatting;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.PatternFormatting;
import org.apache.poi.ss.usermodel.PrintSetup;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.SheetConditionalFormatting;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.ss.util.WorkbookUtil;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFFormulaEvaluator;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 연차 사용 현황 엑셀(2026-10-27 사용자가 준 양식 "연차_사용현황_2026.xlsx" 그대로).
 * <ul>
 *   <li>첫 시트 "연도": 직원마다 한 줄(팀별로 묶고 팀 칸을 합침), 연차·추가일·전체·사용·남은 연차, 사용한 날을 한 칸씩.
 *       종일은 날짜 값, 반차는 "날짜(반차)", 시간차는 "날짜(2h)" 글자. 사용·남은 연차는 엑셀 수식이다.
 *       아래에 경조사·공가·병가 사용 내역 표</li>
 *   <li>그 뒤 직원마다 시트 "이름_팀"(개인별 휴가 사용 대장): 기본 정보, 요약(수식), 연차 사용 내역(날마다 한 줄),
 *       경조사·공가·병가 사용 내역, 기간과 겹치는 승인된 휴직 내역(종류·연차 계산)</li>
 *   <li>연차 사용: 연차처럼 차감하는 종류(연차·반차·시간차 등)의 승인된 휴가 중 그 직원의 지금 연차 기간 안의 날.
 *       여러 날 휴가는 주말·공휴일을 뺀 날마다 한 칸. 경조사·공가·병가 표도 그 직원의 연차 기간 안에 시작한 승인된 휴가</li>
 *   <li>기준일(올해는 오늘, 지난해는 12월 31일) 뒤의 날은 파란 굵은 글씨(승인된 예정 일정)</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class LeaveReportService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(LeaveReportService.class);

    /** 사용일 기본 칸 수(양식은 25칸). 더 많이 쓴 직원이 있으면 그만큼 늘린다. */
    static final int MIN_DAY_COLUMNS = 25;
    /** 요약 시트 머리줄(B~K). 그 뒤는 사용일 번호 1, 2, … */
    static final String[] SUMMARY_HEADERS =
            {"번호", "팀", "이름", "입사일", "사용 기간", "연차", "추가일", "전체 연차", "사용", "남은 연차"};
    static final String SUBTITLE = "연차ON 내보내기";
    static final String DAY_LEGEND = "사용일   (반차) = 0.5일  ·  (1h~3h) 시간차 = 시간 ÷ 8일";
    static final String SUMMARY_NOTE_USED = "* 사용 = 날짜 수 + 반차 수 × 0.5 + 시간차 시간 합 ÷ 8. 결재 승인된 연차만 기록되며, "
            + "경조사·공가·병가는 아래 표에 따로 기록합니다(연차 미차감).";
    static final String SUMMARY_NOTE_SHEETS = "* 직원별 상세 내역은 하단 시트 탭(이름_팀)을 확인하세요.";
    /** 남은 연차에 당겨쓴 연차 갚기·소멸처럼 사용일 칸 밖의 몫이 있을 때만 붙인다 */
    static final String SUMMARY_NOTE_ADJUSTED = "* 남은 연차에는 지난 기간에서 당겨쓴 연차 갚기·소멸 등 사용일 칸 밖의 몫도 반영합니다.";
    /**
     * 요약 시트 색 안내(2026-10-27 사용자 요청: 설명이 없으면 색의 뜻을 모른다). 줄마다 견본 칸 글자와 설명.
     * 순서는 {@link #summaryRules} 의 조건부 서식과 같다.
     */
    static final String COLOR_GUIDE_TITLE = "* 색 안내";
    static final String[][] COLOR_GUIDE = {
            {"이름", "이름 칸 연빨강 바탕 = 입사 1년 미만(기준일 전 12개월 안에 입사)"},
            {"반차", "사용일 칸 옅은 주황 바탕 = 반차(0.5일)"},
            {"시간차", "사용일 칸 옅은 보라 바탕 = 시간차(시간 ÷ 8일)"},
            {"예정", "사용일 칸 파란 굵은 글씨 = 승인됐지만 아직 쓰지 않은 예정 휴가(기준일 뒤). 사용·남은 연차에 이미 들어가 있습니다"},
            {"-1.0", "남은 연차 빨간 굵은 글씨 = 0일보다 적음(당겨쓴 연차, 다음 연차 기간에서 갚습니다)"}};
    /** 조건부 서식 색: 반차·시간차 바탕, 입사 1년 미만 이름 바탕, 예정 글씨, 음수 글씨 */
    static final int HALF_FILL = 0xFFF4E5;
    static final int HOURLY_FILL = 0xE6D5F7;
    static final int NEWCOMER_FILL = 0xF8DADA;
    static final int FUTURE_FONT = 0x1F5FD6;
    static final int NEGATIVE_FONT = 0xC62828;
    static final String PERSONAL_TITLE = "개인별 휴가 사용 대장";
    static final String[] PERSONAL_NOTES = {
            "* 승인된 휴가만 표시합니다(결재 대기·반려 제외). 파란 굵은 날짜 = 승인됐지만 아직 쓰지 않은 예정 휴가"
                    + "(기준일 뒤, 연차 사용에 이미 포함).",
            "* 날짜 뒤 (반차)는 0.5일, (1h~3h)는 시간차(1일 = 8시간 환산).",
            "* 경조사·공가·병가는 연차에서 차감되지 않습니다. 미사용 연차는 다음 기산일에 소멸(이월 없음).",
            "* 휴직 내역은 이 연차 기간과 겹치는 승인된 휴직입니다. 비율 차감 휴직은 휴직한 근무일만큼 다음 연차가 줄고, "
                    + "출근 인정 휴직은 줄지 않습니다."};
    static final String CONDOLENCE_TITLE = "경조사 사용 내역";
    static final String OFFICIAL_TITLE = "공가 사용 내역";
    static final String SICK_TITLE = "병가 사용 내역";
    /** 개인 시트 맨 아래 휴직 표(docs/decisions/2026-11-17-leave-of-absence.md 결정 9) */
    static final String ABSENCE_TITLE = "휴직 내역";
    /** 휴직 표 연차 계산 칸: 신청 때 종류 값(기록에 남긴 스냅샷) */
    static final String ABSENCE_ATTENDANCE = "출근 인정";
    static final String ABSENCE_REDUCES = "비율 차감";
    static final String NONE = "내역 없음";
    static final String NO_DEPARTMENT = "부서 없음";
    /** 팀장이 맡은 팀 밖의 부서·사용자를 고름 */
    static final String OUT_OF_SCOPE = "맡은 팀(하위 부서 포함) 밖의 부서나 사용자는 리포트에 넣을 수 없습니다.";
    /** 규정 표를 쓰는 휴가 종류 코드 */
    private static final String CONDOLENCE_CODE = "CONDOLENCE";
    private static final String OFFICIAL_CODE = "OFFICIAL";
    private static final String SICK_CODE = LeaveType.SICK_CODE;

    /** 양식처럼 A열과 1행은 비워 두고 B열부터 쓴다. */
    private static final int B = 1;
    /** 요약 시트: 2행 제목, 3행 부제·기준일, 5행 사용일 안내, 6행 머리줄, 7행부터 직원 */
    private static final int SUMMARY_HEADER_ROW = 5;
    private static final int TEAM_COL = B + 1;
    private static final int NAME_COL = B + 2;
    private static final int HIRE_COL = B + 3;
    private static final int GRANTED_COL = B + 5;
    private static final int USED_COL = B + 8;
    private static final int REMAINING_COL = B + 9;
    private static final int FIRST_DAY_COL = B + SUMMARY_HEADERS.length;
    /** 3행 오른쪽 기준일 칸(K열): 두 시트 모두 같은 자리 */
    private static final int AS_OF_COL = B + 9;
    /** 시간차 시간(1~7h): 사용 수식과 날짜 서식 */
    private static final int MAX_HOURS = DayPortion.HOURS_PER_DAY - 1;

    /** 양식의 열 너비(글자 수) */
    private static final double[] SUMMARY_WIDTHS = {2, 6, 12, 9, 21, 25, 8, 8, 10, 10, 10};
    private static final double SUMMARY_DAY_WIDTH = 16.5;
    /** 직원 시트 F열(시간구분)은 양식 11 의 1.5배: "10:00 ~ 13:00"이 잘렸다(2026-10-28 사용자 요청). */
    private static final double[] PERSONAL_WIDTHS = {2, 9, 20, 9, 13.5, 16.5, 13.5, 13.5, 13.5, 13.5, 26};

    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter PERIOD_FORMAT = DateTimeFormatter.ofPattern("yyyy.MM.dd");
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");
    private static final String PATH_SEPARATOR = " > ";

    private final LeaveBalanceService balanceService;
    private final LeaveRequestRepository requestRepository;
    private final HolidayRepository holidayRepository;
    private final WorkdayCalculator workdayCalculator;
    private final PolicyService policyService;
    /** 개인 시트 휴직 내역 표 */
    private final LeaveOfAbsenceRepository absenceRepository;

    /** 사용일 한 칸: 날짜, 단위(종일·반차·시간차), 시간차 시간, 차감 일수(종일 1, 반차 0.5, 시간차 시간 ÷ 8), 원래 신청. */
    record UsedDay(LocalDate date, DayPortion portion, int hours, BigDecimal days, LeaveRequest request) {

        /** 요약 시트·사용 수식이 읽는 표시: 반차 "(반차)", 시간차 "(2h)", 종일 없음 */
        String mark() {
            return switch (portion) {
                case FULL -> "";
                case HALF -> "(반차)";
                case HOURLY -> "(" + hours + "h)";
            };
        }

        /** 개인 시트 "구분": 연차 · 반차 · 시간차 셋뿐(2026-10-28 사용자 요청). 오전·오후·시각은 "시간구분" 칸에 쓴다. */
        String kind() {
            return switch (portion) {
                case FULL -> "연차";
                case HALF -> "반차";
                case HOURLY -> "시간차";
            };
        }

        /**
         * 개인 시트 "시간구분"(2026-10-28 사용자 결정): 종일, 반차는 오전·오후, 시간차는 "10:00 ~ 12:00".
         * 시각이 없는 예전 시간차(V21 전)는 "2시간", 오전·오후를 알 수 없는 반차는 "-".
         */
        String timeKind() {
            return switch (portion) {
                case FULL -> "종일";
                case HALF -> request.halfSide() == null ? "-" : request.halfSide().label();
                case HOURLY -> request.getStartTime() == null || request.getEndTime() == null
                        ? hours + "시간"
                        : request.getStartTime().format(TIME_FORMAT) + " ~ " + request.getEndTime().format(TIME_FORMAT);
            };
        }
    }

    /** 직원 한 명: 기간·잔액, 연차 사용일, 경조사·공가·병가, 기간과 겹치는 승인된 휴직 */
    private record Person(Employee employee, LeavePeriodCalculator.Period period, LeaveBalance balance,
                          List<UsedDay> days, List<LeaveRequest> condolences, List<LeaveRequest> officials,
                          List<LeaveRequest> sick, List<LeaveOfAbsence> absences) {

        /** 사용일 칸 합계(요약 시트 "사용" 수식과 같은 값) */
        BigDecimal counted() {
            return days.stream().map(UsedDay::days).reduce(BigDecimal.ZERO, BigDecimal::add);
        }

        /**
         * 시스템 잔여 − (연차 + 추가일 − 사용일 칸 합계): 당겨쓴 연차 갚기(이월)·소멸처럼 칸에 없는 몫.
         * 남은 연차 수식에 더해 시스템 잔여와 같게 한다.
         */
        BigDecimal adjustment() {
            return balance.remaining().subtract(balance.getGranted().add(balance.getAwarded()).subtract(counted()));
        }
    }

    /**
     * year 의 연차 현황. 입사일 기준이면 직원마다 연차 기간이 달라, 기준일(올해는 오늘, 지난해는 12월 31일)에
     * 각 직원이 쓰고 있던 기간과 그 기간 안에 쓴 날을 보여 준다. 관리 전용 계정은 빼고 퇴사자는 넣는다.
     */
    @Transactional(readOnly = true)
    public byte[] exportUsage(int year) {
        return exportUsage(year, List.of(), List.of());
    }

    /**
     * 고른 대상만 출력. 고른 부서에 소속된 직원과 고른 사용자를 합친다. 둘 다 비면 전체.
     * 부서는 화면에서 체크한 부서 그대로다(하위 부서는 화면이 체크해서 보내며, 여기서 따로 펼치지 않는다).
     */
    @Transactional(readOnly = true)
    public byte[] exportUsage(int year, Collection<Long> departmentIds, Collection<Long> employeeIds) {
        return exportUsage(year, departmentIds, employeeIds, ReportScope.ALL);
    }

    /**
     * 보는 사람의 범위 안에서만 출력한다(팀장은 맡은 부서와 하위 부서 소속, 2026-10-23 사용자 요청). 아무것도 고르지 않으면
     * 범위 전체다. 범위 밖 부서·사용자를 고르면 무시하지 않고 403 으로 막는다: 무시하면 고른 것이 모두 빠질 때 "아무것도
     * 고르지 않음"이 되어 범위 전체가 나가, 고른 것과 다른 파일을 받게 된다.
     */
    @Transactional(readOnly = true)
    public byte[] exportUsage(int year, Collection<Long> departmentIds, Collection<Long> employeeIds,
                              ReportScope scope) {
        if (!scope.covers(departmentIds, employeeIds)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, OUT_OF_SCOPE);
        }
        LocalDate today = LocalDate.now(ZONE);
        LocalDate asOf = year == today.getYear() ? today : LocalDate.of(year, 12, 31);
        Predicate<Employee> selected = selection(departmentIds, employeeIds).and(scope::includes);
        List<LeaveBalanceService.PeriodBalance> rows = balanceService.balancesAsOf(asOf, false, false).stream()
                .filter(pb -> selected.test(pb.employee()))
                .collect(Collectors.toCollection(ArrayList::new));
        // 부서별로 묶고, 부서 안에서는 입사일이 빠른 순(입사일 없으면 뒤), 같으면 이름순
        rows.sort(Comparator.comparing((LeaveBalanceService.PeriodBalance pb) -> pb.employee().getDepartment(),
                        LeaveReportService::compareDepartments)
                .thenComparing(pb -> pb.employee().getHireDate(), Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(pb -> pb.employee().getName()));
        List<Person> people = people(rows);
        String basis = policyService.getActivePolicy().getGrantBasis() == GrantBasis.FISCAL_YEAR
                ? "회계연도 기준" : "입사일 기준";

        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Styles styles = new Styles(wb);
            writeSummary(wb, styles, year, asOf, people);
            Set<String> sheetNames = new HashSet<>(Set.of(String.valueOf(year)));
            for (Person p : people) {
                writePersonal(wb, styles, uniqueSheetName(p.employee(), sheetNames), asOf, basis, p);
            }
            // 미리보기·뷰어에서도 숫자가 보이게 수식 값을 미리 계산해 넣고, 엑셀은 열 때 다시 계산한다
            XSSFFormulaEvaluator.evaluateAllFormulaCells(wb);
            wb.setForceFormulaRecalculation(true);
            wb.write(out);
            return out.toByteArray();
        } catch (IOException ex) {
            // 라이브러리(POI) 원문은 화면에 내보내지 않고 서버 로그에만(자동 작업 L23 과 같은 기준)
            log.error("연차 사용 현황 엑셀 만들기 실패: {}년", year, ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                    "리포트 파일을 만들지 못했습니다. 자세한 내용은 서버 로그를 확인하세요.");
        }
    }

    // --- 자료 모으기 ---

    /**
     * 직원마다 그 연차 기간 안의 승인된 휴가: 연차처럼 차감하는 종류는 근무일마다 사용일 한 칸, 경조사·공가(규정 휴가)와
     * 병가는 기간 안에 시작한 신청 하나가 한 줄.
     */
    private List<Person> people(List<LeaveBalanceService.PeriodBalance> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        LocalDate from = rows.stream().map(pb -> pb.period().start()).min(Comparator.naturalOrder()).orElseThrow();
        LocalDate to = rows.stream().map(pb -> pb.period().end()).max(Comparator.naturalOrder()).orElseThrow();
        Set<LocalDate> holidays = holidayRepository.findByDateBetweenOrderByDateAsc(from, to).stream()
                .map(Holiday::getDate).collect(Collectors.toSet());
        Map<Long, List<LeaveRequest>> byEmployee = new HashMap<>();
        for (LeaveRequest req : requestRepository.findApprovedBetween(from, to)) {
            byEmployee.computeIfAbsent(req.getEmployee().getId(), k -> new ArrayList<>()).add(req);
        }
        Map<Long, List<LeaveOfAbsence>> absencesByEmployee = new HashMap<>();
        for (LeaveOfAbsence a : absenceRepository.findApprovedBetween(from, to)) {
            absencesByEmployee.computeIfAbsent(a.getEmployee().getId(), k -> new ArrayList<>()).add(a);
        }
        List<Person> people = new ArrayList<>();
        for (LeaveBalanceService.PeriodBalance pb : rows) {
            List<LeaveRequest> requests = byEmployee.getOrDefault(pb.employee().getId(), List.of());
            people.add(new Person(pb.employee(), pb.period(), pb.balance(), usedDays(requests, pb.period(), holidays),
                    ruleUses(requests, pb.period(), CONDOLENCE_CODE, true),
                    ruleUses(requests, pb.period(), OFFICIAL_CODE, true),
                    ruleUses(requests, pb.period(), SICK_CODE, false),
                    absences(absencesByEmployee.getOrDefault(pb.employee().getId(), List.of()), pb.period())));
        }
        return people;
    }

    /**
     * 그 직원의 연차 기간과 하루라도 겹치는 승인된 휴직, 시작일 순. 휴가 표(기간 안에 시작한 것)와 달리 기간 전에 시작해
     * 이어지는 휴직도 넣는다: 휴직은 길어서(육아휴직 1년 등) 시작일로만 고르면 기간 내내 휴직인 사람이 "내역 없음"이 된다.
     */
    private static List<LeaveOfAbsence> absences(List<LeaveOfAbsence> absences, LeavePeriodCalculator.Period period) {
        return absences.stream()
                .filter(a -> !a.getStartDate().isAfter(period.end()) && !a.getEndDate().isBefore(period.start()))
                .sorted(Comparator.comparing(LeaveOfAbsence::getStartDate))
                .toList();
    }

    /** 연차처럼 차감하는 종류를 근무일마다 펼쳐 기간 안의 날만 날짜순으로. */
    private List<UsedDay> usedDays(List<LeaveRequest> requests, LeavePeriodCalculator.Period period,
                                   Set<LocalDate> holidays) {
        List<UsedDay> result = new ArrayList<>();
        for (LeaveRequest req : requests) {
            if (req.getLeaveType().getAnnualDeductionMode() != AnnualDeductionMode.DEDUCT) {
                continue;
            }
            DayPortion portion = req.getPortion();
            int hours = portion == DayPortion.HOURLY ? WorkdayCalculator.hoursOf(req.getDays()) : 0;
            BigDecimal perDay = switch (portion) {
                case FULL -> BigDecimal.ONE;
                case HALF -> new BigDecimal("0.5");
                case HOURLY -> BigDecimal.valueOf(hours).divide(BigDecimal.valueOf(DayPortion.HOURS_PER_DAY), 3,
                        RoundingMode.HALF_UP);
            };
            List<LocalDate> dates = new ArrayList<>();
            if (portion == DayPortion.FULL) {
                for (LocalDate d = req.getStartDate(); !d.isAfter(req.getEndDate()); d = d.plusDays(1)) {
                    // 달력일 기준 경조사·공가 규정 휴가는 주말·공휴일도 사용일이다(차감도 그 날 수로 했다)
                    if (req.countsCalendarDays() || workdayCalculator.isWorkday(d, holidays)) {
                        dates.add(d);
                    }
                }
            } else {
                dates.add(req.getStartDate());
            }
            for (LocalDate d : dates) {
                if (!d.isBefore(period.start()) && !d.isAfter(period.end())) {
                    result.add(new UsedDay(d, portion, hours, perDay, req));
                }
            }
        }
        result.sort(Comparator.comparing(UsedDay::date));
        return result;
    }

    /** 기간 안에 시작한 그 종류의 승인된 휴가(경조사·공가는 규정을 고른 신청만), 시작일 순. */
    private static List<LeaveRequest> ruleUses(List<LeaveRequest> requests, LeavePeriodCalculator.Period period,
                                               String leaveTypeCode, boolean ruleOnly) {
        return requests.stream()
                .filter(r -> leaveTypeCode.equals(r.getLeaveType().getCode()))
                .filter(r -> !ruleOnly || r.getSpecialRuleName() != null)
                .filter(r -> !r.getStartDate().isBefore(period.start()) && !r.getStartDate().isAfter(period.end()))
                .sorted(Comparator.comparing(LeaveRequest::getStartDate))
                .toList();
    }

    // --- 요약 시트 ---

    private void writeSummary(XSSFWorkbook wb, Styles s, int year, LocalDate asOf, List<Person> people) {
        Sheet sheet = wb.createSheet(String.valueOf(year));
        int dayColumns = Math.max(MIN_DAY_COLUMNS, people.stream().mapToInt(p -> p.days().size()).max().orElse(0));
        int lastCol = FIRST_DAY_COL + dayColumns - 1;
        writeTop(sheet, s, year + "년 연차 사용 현황", s.title, asOf);

        Row legend = row(sheet, 4, 15);
        styled(legend.createCell(FIRST_DAY_COL), s.legend).setCellValue(DAY_LEGEND);
        for (int c = FIRST_DAY_COL + 1; c <= lastCol; c++) {
            styled(legend.createCell(c), s.legendFill);
        }
        Row header = row(sheet, SUMMARY_HEADER_ROW, 19.5);
        for (int i = 0; i < SUMMARY_HEADERS.length; i++) {
            styled(header.createCell(B + i), s.header).setCellValue(SUMMARY_HEADERS[i]);
        }
        for (int i = 0; i < dayColumns; i++) {
            styled(header.createCell(FIRST_DAY_COL + i), s.header).setCellValue(i + 1);
        }

        int first = SUMMARY_HEADER_ROW + 1;
        int r = first;
        boolean adjusted = false;
        for (int n = 0; n < people.size(); n++, r++) {
            Person p = people.get(n);
            Employee e = p.employee();
            LeaveBalance b = p.balance();
            boolean band = n % 2 == 1;
            String team = teamPath(e);
            boolean groupEnd = n == people.size() - 1 || !teamPath(people.get(n + 1).employee()).equals(team);
            Row row = row(sheet, r, 15);
            int excel = r + 1;

            styled(row.createCell(B), s.number(band, groupEnd)).setCellValue(n + 1);
            styled(row.createCell(TEAM_COL), groupEnd ? s.teamEnd : s.team).setCellValue(teamNames(e));
            styled(row.createCell(NAME_COL), s.name(band, groupEnd)).setCellValue(e.getName());
            Cell hire = styled(row.createCell(HIRE_COL), s.date(band, groupEnd));
            if (e.getHireDate() != null) {
                hire.setCellValue(e.getHireDate());
            }
            styled(row.createCell(B + 4), s.text(band, groupEnd)).setCellValue(
                    p.period().start().format(PERIOD_FORMAT) + " ~ " + p.period().end().format(PERIOD_FORMAT));
            styled(row.createCell(GRANTED_COL), s.days(band, groupEnd)).setCellValue(b.getGranted().doubleValue());
            // 추가일 = 일반 포상으로 더한 일수(없으면 빈칸)
            Cell extra = styled(row.createCell(B + 6), s.days(band, groupEnd));
            if (b.getAwarded().signum() != 0) {
                extra.setCellValue(b.getAwarded().doubleValue());
            }
            styled(row.createCell(B + 7), s.days(band, groupEnd)).setCellFormula("G" + excel + "+H" + excel);
            String dayRange = CellReference.convertNumToColString(FIRST_DAY_COL) + excel + ":"
                    + CellReference.convertNumToColString(lastCol) + excel;
            styled(row.createCell(USED_COL), s.daysBold(band, groupEnd)).setCellFormula(usedFormula(dayRange));
            BigDecimal adjustment = p.adjustment();
            adjusted |= adjustment.signum() != 0;
            styled(row.createCell(REMAINING_COL), s.daysBlue(band, groupEnd))
                    .setCellFormula("I" + excel + "-J" + excel + signed(adjustment));
            for (int i = 0; i < dayColumns; i++) {
                Cell cell = styled(row.createCell(FIRST_DAY_COL + i), band ? s.dayBand : s.day);
                if (i < p.days().size()) {
                    UsedDay d = p.days().get(i);
                    // 종일은 날짜 값(사용 수식의 COUNT), 반차·시간차는 "날짜(반차)" 글자(COUNTIF)
                    if (d.portion() == DayPortion.FULL) {
                        cell.setCellValue(d.date());
                    } else {
                        cell.setCellValue(d.date() + d.mark());
                    }
                }
            }
        }
        int last = r - 1;
        mergeTeams(sheet, people, first);
        s.outline(sheet, SUMMARY_HEADER_ROW, Math.max(last, SUMMARY_HEADER_ROW), B, lastCol);

        // 자동 필터는 걸지 않는다: 머리줄 칸의 거르기 단추가 좁은 칸의 글씨를 가렸다(2026-10-27 사용자 요청)
        if (!people.isEmpty()) {
            summaryRules(sheet, asOf, first, last, lastCol);
        }
        int next = Math.max(last, SUMMARY_HEADER_ROW) + 2;
        note(sheet, s, next++, SUMMARY_NOTE_USED);
        note(sheet, s, next++, SUMMARY_NOTE_SHEETS);
        if (adjusted) {
            note(sheet, s, next++, SUMMARY_NOTE_ADJUSTED);
        }
        next = colorGuide(sheet, s, next + 1);
        next = summaryRuleTable(sheet, s, next + 1, CONDOLENCE_TITLE, people, Person::condolences, true) + 3;
        next = summaryRuleTable(sheet, s, next, OFFICIAL_TITLE, people, Person::officials, true) + 3;
        int end = summaryRuleTable(sheet, s, next, SICK_TITLE, people, Person::sick, false);

        widths(sheet, SUMMARY_WIDTHS);
        for (int c = FIRST_DAY_COL; c <= lastCol; c++) {
            width(sheet, c, SUMMARY_DAY_WIDTH);
        }
        double team = people.stream().mapToDouble(p -> displayWidth(teamNames(p.employee()))).max().orElse(0) + 2;
        width(sheet, TEAM_COL, Math.max(SUMMARY_WIDTHS[TEAM_COL], team));
        page(wb, sheet, lastCol, end, 3);
        sheet.setRepeatingRows(new CellRangeAddress(SUMMARY_HEADER_ROW, SUMMARY_HEADER_ROW, -1, -1));
        sheet.setRepeatingColumns(new CellRangeAddress(-1, -1, B, REMAINING_COL));
    }

    /** 요약 시트 "사용": 날짜 수 + 반차 수 × 0.5 + 시간차 시간 합 ÷ 8(양식 수식, 1~7h). */
    static String usedFormula(String range) {
        String hourly = IntStream.rangeClosed(1, MAX_HOURS)
                .mapToObj(h -> "COUNTIF(" + range + ",\"*(" + h + "h)\")" + (h > 1 ? "*" + h : ""))
                .collect(Collectors.joining("+"));
        return "COUNT(" + range + ")+COUNTIF(" + range + ",\"*(반차)\")*0.5+(" + hourly + ")/8";
    }

    /** 수식 뒤에 붙일 보정값: 0 이면 없음, 아니면 "+1.5" / "-2" */
    private static String signed(BigDecimal v) {
        if (v.signum() == 0) {
            return "";
        }
        String plain = v.stripTrailingZeros().toPlainString();
        return v.signum() > 0 ? "+" + plain : plain;
    }

    /**
     * 양식의 조건부 서식: 사용일 반차 주황·시간차 보라·기준일 뒤 날짜 파란 굵게, 기준일 전 12개월 안 입사자 이름 분홍,
     * 남은 연차 음수 빨간 굵게.
     */
    private static void summaryRules(Sheet sheet, LocalDate asOf, int first, int last, int lastCol) {
        SheetConditionalFormatting cf = sheet.getSheetConditionalFormatting();
        String date = "DATE(" + asOf.getYear() + "," + asOf.getMonthValue() + "," + asOf.getDayOfMonth() + ")";
        String day = CellReference.convertNumToColString(FIRST_DAY_COL) + (first + 1);

        ConditionalFormattingRule half = cf.createConditionalFormattingRule("ISNUMBER(FIND(\"(반차)\"," + day + "))");
        fill(half, HALF_FILL);
        ConditionalFormattingRule hourly = cf.createConditionalFormattingRule("ISNUMBER(FIND(\"h)\"," + day + "))");
        fill(hourly, HOURLY_FILL);
        ConditionalFormattingRule future = cf.createConditionalFormattingRule(
                "AND(ISNUMBER(" + day + ")," + day + ">" + date + ")");
        font(future, FUTURE_FONT);
        cf.addConditionalFormatting(new CellRangeAddress[] {new CellRangeAddress(first, last, FIRST_DAY_COL, lastCol)},
                new ConditionalFormattingRule[] {half, hourly, future});

        ConditionalFormattingRule newcomer = cf.createConditionalFormattingRule(
                "$E" + (first + 1) + ">EDATE(" + date + ",-12)");
        fill(newcomer, NEWCOMER_FILL);
        cf.addConditionalFormatting(new CellRangeAddress[] {new CellRangeAddress(first, last, NAME_COL, NAME_COL)},
                newcomer);

        ConditionalFormattingRule negative = cf.createConditionalFormattingRule("$K" + (first + 1) + "<0");
        font(negative, NEGATIVE_FONT);
        cf.addConditionalFormatting(
                new CellRangeAddress[] {new CellRangeAddress(first, last, REMAINING_COL, REMAINING_COL)}, negative);
    }

    private static void fill(ConditionalFormattingRule rule, int rgb) {
        PatternFormatting p = rule.createPatternFormatting();
        p.setFillBackgroundColor(color(rgb));
        p.setFillPattern(PatternFormatting.SOLID_FOREGROUND);
    }

    private static void font(ConditionalFormattingRule rule, int rgb) {
        FontFormatting f = rule.createFontFormatting();
        f.setFontStyle(false, true);
        f.setFontColor(color(rgb));
    }

    /** 팀이 같은 연속된 줄의 팀 칸을 세로로 합친다. */
    private static void mergeTeams(Sheet sheet, List<Person> people, int first) {
        int start = 0;
        for (int n = 1; n <= people.size(); n++) {
            if (n == people.size() || !teamPath(people.get(n).employee()).equals(teamPath(people.get(start).employee()))) {
                if (n - 1 > start) {
                    sheet.addMergedRegion(new CellRangeAddress(first + start, first + n - 1, TEAM_COL, TEAM_COL));
                }
                start = n;
            }
        }
    }

    /**
     * 요약 시트 아래 표(경조사·공가·병가): 번호 · 팀 · 이름 · 사유 · 사용 기간 · 일수. 대상 전원의 내역을 시작일 순으로.
     *
     * @return 표 마지막 줄 번호
     */
    private static int summaryRuleTable(Sheet sheet, Styles s, int top, String title, List<Person> people,
                                        Function<Person, List<LeaveRequest>> uses, boolean rule) {
        styled(row(sheet, top, 15).createCell(B), s.section).setCellValue(title);
        Row header = row(sheet, top + 1, 19.5);
        String[] labels = {"번호", "팀", "이름", "사유", "사용 기간", "일수"};
        for (int i = 0; i < labels.length; i++) {
            styled(header.createCell(B + i), s.header).setCellValue(labels[i]);
        }
        List<LeaveRequest> requests = people.stream().flatMap(p -> uses.apply(p).stream())
                .sorted(Comparator.comparing(LeaveRequest::getStartDate).thenComparing(r -> r.getEmployee().getName()))
                .toList();
        int r = top + 2;
        if (requests.isEmpty()) {
            Row row = row(sheet, r, 15);
            styled(row.createCell(B), s.text(false, false)).setCellValue("-");
            styled(row.createCell(B + 1), s.muted).setCellValue(NONE);
            for (int i = 2; i < labels.length; i++) {
                styled(row.createCell(B + i), s.text(false, false));
            }
            s.outline(sheet, top + 1, r, B, B + labels.length - 1);
            return r;
        }
        for (int n = 0; n < requests.size(); n++, r++) {
            LeaveRequest req = requests.get(n);
            boolean band = n % 2 == 1;
            Row row = row(sheet, r, 15);
            styled(row.createCell(B), s.number(band, false)).setCellValue(n + 1);
            styled(row.createCell(B + 1), s.plain(band)).setCellValue(teamNames(req.getEmployee()));
            styled(row.createCell(B + 2), s.name(band, false)).setCellValue(req.getEmployee().getName());
            styled(row.createCell(B + 3), s.plain(band)).setCellValue(reason(req, rule));
            styled(row.createCell(B + 4), s.text(band, false)).setCellValue(span(req));
            styled(row.createCell(B + 5), s.days(band, false)).setCellValue(req.getDays().doubleValue());
        }
        s.outline(sheet, top + 1, r - 1, B, B + labels.length - 1);
        return r - 1;
    }

    // --- 개인 시트 ---

    private void writePersonal(XSSFWorkbook wb, Styles s, String name, LocalDate asOf, String basis, Person p) {
        Sheet sheet = wb.createSheet(name);
        Employee e = p.employee();
        LeaveBalance b = p.balance();
        writeTop(sheet, s, PERSONAL_TITLE, s.title, asOf);

        Row infoHeader = row(sheet, 4, 19.5);
        String[] infoLabels = {"이름", "부서", "직급", "입사일", "근속", "기간 시작", "기간 종료", "다음 기산일", "부여 기준", "구분"};
        for (int i = 0; i < infoLabels.length; i++) {
            styled(infoHeader.createCell(B + i), s.header).setCellValue(infoLabels[i]);
        }
        Row info = row(sheet, 5, 15);
        styled(info.createCell(B), s.name(false, false)).setCellValue(e.getName());
        styled(info.createCell(B + 1), s.plain(false)).setCellValue(departmentLabel(e));
        styled(info.createCell(B + 2), s.plain(false)).setCellValue(e.getPosition() != null ? e.getPosition() : "-");
        Cell hire = styled(info.createCell(B + 3), s.date(false, false));
        if (e.getHireDate() != null) {
            hire.setCellValue(e.getHireDate());
        }
        styled(info.createCell(B + 4), s.text(false, false)).setCellValue(tenure(e.getHireDate(), asOf));
        styled(info.createCell(B + 5), s.date(false, false)).setCellValue(p.period().start());
        styled(info.createCell(B + 6), s.date(false, false)).setCellValue(p.period().end());
        styled(info.createCell(B + 7), s.date(false, false)).setCellValue(p.period().end().plusDays(1));
        styled(info.createCell(B + 8), s.plain(false)).setCellValue(basis);
        styled(info.createCell(B + 9), s.text(false, false)).setCellValue(grantKind(e.getHireDate(), p.period()));

        // 연차 사용 내역 줄 위치를 먼저 정한다(요약 줄의 합계 수식이 그 줄을 가리킨다)
        int usedTop = 10;
        int usedFirst = usedTop + 2;
        int usedLast = usedFirst + Math.max(1, p.days().size()) - 1;
        int condolenceTop = usedLast + 3;
        int condolenceLast = condolenceTop + 1 + Math.max(1, p.condolences().size());
        int officialTop = condolenceLast + 3;
        int officialLast = officialTop + 1 + Math.max(1, p.officials().size());
        int sickTop = officialLast + 3;
        int sickLast = sickTop + 1 + Math.max(1, p.sick().size());
        int absenceTop = sickLast + 3;
        int absenceLast = absenceTop + 1 + Math.max(1, p.absences().size());

        Row sumHeader = row(sheet, 7, 19.5);
        String[] sumLabels = {"연차", "추가일", "전체 연차", "연차 사용", "잔여", "사용률", "경조사", "공가", "병가"};
        for (int i = 0; i < sumLabels.length; i++) {
            styled(sumHeader.createCell(B + i), s.header).setCellValue(sumLabels[i]);
        }
        Row sum = row(sheet, 8, 15);
        styled(sum.createCell(B), s.daysBold(false, false)).setCellValue(b.getGranted().doubleValue());
        Cell extra = styled(sum.createCell(B + 1), s.daysBold(false, false));
        if (b.getAwarded().signum() != 0) {
            extra.setCellValue(b.getAwarded().doubleValue());
        }
        styled(sum.createCell(B + 2), s.daysBold(false, false)).setCellFormula("B9+C9");
        styled(sum.createCell(B + 3), s.daysBold(false, false))
                .setCellFormula("SUM(G" + (usedFirst + 1) + ":G" + (usedLast + 1) + ")");
        styled(sum.createCell(B + 4), s.daysBlue(false, false)).setCellFormula("D9-E9" + signed(p.adjustment()));
        styled(sum.createCell(B + 5), s.rate).setCellFormula("IF(D9=0,0,E9/D9)");
        styled(sum.createCell(B + 6), s.dayCount).setCellFormula(ruleSum(condolenceTop, condolenceLast));
        styled(sum.createCell(B + 7), s.dayCount).setCellFormula(ruleSum(officialTop, officialLast));
        styled(sum.createCell(B + 8), s.dayCount).setCellFormula(ruleSum(sickTop, sickLast));

        styled(row(sheet, usedTop, 17.15).createCell(B), s.section)
                .setCellValue("연차 사용 내역  (" + p.days().size() + "건)");
        Row usedHeader = row(sheet, usedTop + 1, 19.5);
        String[] usedLabels = {"No", "사용일", "요일", "구분", "시간구분", "차감일수", "신청일", "승인일", "사유", ""};
        for (int i = 0; i < usedLabels.length; i++) {
            styled(usedHeader.createCell(B + i), s.header).setCellValue(usedLabels[i]);
        }
        sheet.addMergedRegion(new CellRangeAddress(usedTop + 1, usedTop + 1, B + 8, B + 9));
        if (p.days().isEmpty()) {
            noneRow(sheet, s, usedFirst, 10);
            sheet.addMergedRegion(new CellRangeAddress(usedFirst, usedFirst, B + 8, B + 9));
        }
        for (int n = 0; n < p.days().size(); n++) {
            UsedDay d = p.days().get(n);
            boolean band = n % 2 == 1;
            int r = usedFirst + n;
            Row row = row(sheet, r, 15);
            styled(row.createCell(B), s.number(band, false)).setCellValue(n + 1);
            styled(row.createCell(B + 1), s.usedDate(band, d.date().isAfter(asOf), d.mark())).setCellValue(d.date());
            styled(row.createCell(B + 2), s.plain(band)).setCellValue(weekday(d.date()));
            styled(row.createCell(B + 3), s.plain(band)).setCellValue(d.kind());
            styled(row.createCell(B + 4), s.plain(band)).setCellValue(d.timeKind());
            styled(row.createCell(B + 5), s.days(band, false)).setCellValue(d.days().doubleValue());
            dateCell(styled(row.createCell(B + 6), s.date(band, false)), d.request().getCreatedAt());
            dateCell(styled(row.createCell(B + 7), s.date(band, false)), d.request().getApprovedAt());
            styled(row.createCell(B + 8), s.plain(band)).setCellValue(orDash(d.request().getReason()));
            styled(row.createCell(B + 9), s.plain(band));
            sheet.addMergedRegion(new CellRangeAddress(r, r, B + 8, B + 9));
        }

        personalRuleTable(sheet, s, condolenceTop, CONDOLENCE_TITLE, p.condolences(), true);
        personalRuleTable(sheet, s, officialTop, OFFICIAL_TITLE, p.officials(), true);
        personalRuleTable(sheet, s, sickTop, SICK_TITLE, p.sick(), false);
        personalAbsenceTable(sheet, s, absenceTop, p.absences());
        // 표마다 바깥 테두리를 조금 진하게(기본 정보·요약·연차 사용 내역·경조사·공가·병가·휴직)
        s.outline(sheet, 4, 5, B, B + 9);
        s.outline(sheet, 7, 8, B, B + 8);
        s.outline(sheet, usedTop + 1, usedLast, B, B + 9);
        s.outline(sheet, condolenceTop + 1, condolenceLast, B, B + 7);
        s.outline(sheet, officialTop + 1, officialLast, B, B + 7);
        s.outline(sheet, sickTop + 1, sickLast, B, B + 7);
        s.outline(sheet, absenceTop + 1, absenceLast, B, B + 7);
        int end = absenceLast + 1;
        for (String text : PERSONAL_NOTES) {
            note(sheet, s, ++end, text);
        }

        widths(sheet, PERSONAL_WIDTHS);
        page(wb, sheet, B + 9, end, 1);
    }

    /** 개인 시트 요약 줄의 경조사·공가·병가 일수: 그 표의 일수 칸 합계(엑셀 줄 번호) */
    private static String ruleSum(int top, int last) {
        return "SUM(G" + (top + 3) + ":G" + (last + 1) + ")";
    }

    /** 개인 시트 경조사·공가·병가 표: No · 사용 기간(C:D) · 사유(E:F) · 일수 · 신청일 · 승인일. */
    private static void personalRuleTable(Sheet sheet, Styles s, int top, String title, List<LeaveRequest> requests,
                                          boolean rule) {
        BigDecimal total = requests.stream().map(LeaveRequest::getDays).reduce(BigDecimal.ZERO, BigDecimal::add);
        styled(row(sheet, top, 17.15).createCell(B), s.section).setCellValue(
                title + "  (" + requests.size() + "건 · " + total.stripTrailingZeros().toPlainString() + "일)");
        Row header = row(sheet, top + 1, 19.5);
        String[] labels = {"No", "사용 기간", "", "사유", "", "일수", "신청일", "승인일"};
        for (int i = 0; i < labels.length; i++) {
            styled(header.createCell(B + i), s.header).setCellValue(labels[i]);
        }
        merge(sheet, top + 1);
        int r = top + 2;
        if (requests.isEmpty()) {
            noneRow(sheet, s, r, labels.length);
            merge(sheet, r);
            return;
        }
        for (int n = 0; n < requests.size(); n++, r++) {
            LeaveRequest req = requests.get(n);
            boolean band = n % 2 == 1;
            Row row = row(sheet, r, 15);
            styled(row.createCell(B), s.number(band, false)).setCellValue(n + 1);
            styled(row.createCell(B + 1), s.text(band, false)).setCellValue(span(req));
            styled(row.createCell(B + 2), s.text(band, false));
            styled(row.createCell(B + 3), s.plain(band)).setCellValue(reason(req, rule));
            styled(row.createCell(B + 4), s.plain(band));
            styled(row.createCell(B + 5), s.days(band, false)).setCellValue(req.getDays().doubleValue());
            dateCell(styled(row.createCell(B + 6), s.date(band, false)), req.getCreatedAt());
            dateCell(styled(row.createCell(B + 7), s.date(band, false)), req.getApprovedAt());
            merge(sheet, r);
        }
    }

    /**
     * 개인 시트 휴직 내역 표(경조사 표와 같은 모양): No · 휴직 기간(C:D) · 종류(E:F) · 연차 계산 · 신청일 · 승인일.
     * 연차 계산은 신청 때 종류 값(출근 인정 / 비율 차감). 승인일은 결재·직접 등록한 날(자동 승인이면 신청일과 같다).
     * 사유는 넣지 않는다: 휴직 사유는 개인 사정(건강·가족)이 많아 화면에서도 인사관리자만 본다.
     */
    private static void personalAbsenceTable(Sheet sheet, Styles s, int top, List<LeaveOfAbsence> absences) {
        styled(row(sheet, top, 17.15).createCell(B), s.section)
                .setCellValue(ABSENCE_TITLE + "  (" + absences.size() + "건)");
        Row header = row(sheet, top + 1, 19.5);
        String[] labels = {"No", "휴직 기간", "", "종류", "", "연차 계산", "신청일", "승인일"};
        for (int i = 0; i < labels.length; i++) {
            styled(header.createCell(B + i), s.header).setCellValue(labels[i]);
        }
        merge(sheet, top + 1);
        int r = top + 2;
        if (absences.isEmpty()) {
            noneRow(sheet, s, r, labels.length);
            merge(sheet, r);
            return;
        }
        for (int n = 0; n < absences.size(); n++, r++) {
            LeaveOfAbsence a = absences.get(n);
            boolean band = n % 2 == 1;
            Row row = row(sheet, r, 15);
            styled(row.createCell(B), s.number(band, false)).setCellValue(n + 1);
            styled(row.createCell(B + 1), s.text(band, false)).setCellValue(a.getStartDate() + " ~ " + a.getEndDate());
            styled(row.createCell(B + 2), s.text(band, false));
            styled(row.createCell(B + 3), s.plain(band)).setCellValue(orDash(a.getTypeName()));
            styled(row.createCell(B + 4), s.plain(band));
            styled(row.createCell(B + 5), s.text(band, false))
                    .setCellValue(a.isCountsAsAttendance() ? ABSENCE_ATTENDANCE : ABSENCE_REDUCES);
            dateCell(styled(row.createCell(B + 6), s.date(band, false)), a.getCreatedAt());
            dateCell(styled(row.createCell(B + 7), s.date(band, false)), a.getDecidedAt());
            merge(sheet, r);
        }
    }

    /** 규정 표 한 줄: 사용 기간(C:D), 사유(E:F)를 두 칸씩 합친다. */
    private static void merge(Sheet sheet, int row) {
        sheet.addMergedRegion(new CellRangeAddress(row, row, B + 1, B + 2));
        sheet.addMergedRegion(new CellRangeAddress(row, row, B + 3, B + 4));
    }

    /** 내역이 없을 때 한 줄: "-" · "내역 없음" */
    private static void noneRow(Sheet sheet, Styles s, int r, int columns) {
        Row row = row(sheet, r, 15);
        styled(row.createCell(B), s.text(false, false)).setCellValue("-");
        styled(row.createCell(B + 1), s.muted).setCellValue(NONE);
        for (int i = 2; i < columns; i++) {
            styled(row.createCell(B + i), s.text(false, false));
        }
    }

    // --- 두 시트 공통 ---

    /** 2행 제목, 3행 부제(B)·기준일(K)과 아래 파란 줄(B~K). */
    private static void writeTop(Sheet sheet, Styles s, String title, CellStyle titleStyle, LocalDate asOf) {
        row(sheet, 0, 9.75);
        styled(row(sheet, 1, 27).createCell(B), titleStyle).setCellValue(title);
        Row sub = row(sheet, 2, 15);
        styled(sub.createCell(B), s.subtitle).setCellValue(SUBTITLE);
        for (int c = B + 1; c < AS_OF_COL; c++) {
            styled(sub.createCell(c), s.underline);
        }
        styled(sub.createCell(AS_OF_COL), s.asOf).setCellValue("기준일: " + asOf + "   단위: 일");
    }

    /**
     * 색 안내: 제목 줄 아래 줄마다 C열에 표와 같은 색의 견본 칸, D열부터 설명. 다음에 쓸 줄 번호를 돌려준다.
     */
    private static int colorGuide(Sheet sheet, Styles s, int top) {
        note(sheet, s, top, COLOR_GUIDE_TITLE);
        CellStyle[] samples = {s.sampleNewcomer, s.sampleHalf, s.sampleHourly, s.sampleFuture, s.sampleNegative};
        int r = top + 1;
        for (int i = 0; i < COLOR_GUIDE.length; i++, r++) {
            Row row = row(sheet, r, 15);
            styled(row.createCell(B + 1), samples[i]).setCellValue(COLOR_GUIDE[i][0]);
            styled(row.createCell(B + 2), s.note).setCellValue(COLOR_GUIDE[i][1]);
        }
        return r;
    }

    private static void note(Sheet sheet, Styles s, int r, String text) {
        styled(row(sheet, r, 15).createCell(B), s.note).setCellValue(text);
    }

    /**
     * A4 가로, 너비 pagesWide 쪽에 맞춤, 머리말(파일·시트·인쇄일)·꼬리말(쪽 번호·사내 한정).
     * 화면에는 눈금선을 보인다(빈 칸에도 칸 선이 보이게, 2026-10-27 사용자 요청). 인쇄에는 넣지 않는다.
     */
    private static void page(XSSFWorkbook wb, Sheet sheet, int lastCol, int lastRow, int pagesWide) {
        sheet.setDisplayGridlines(true);
        sheet.setPrintGridlines(false);
        sheet.setFitToPage(true);
        PrintSetup ps = sheet.getPrintSetup();
        ps.setPaperSize(PrintSetup.A4_PAPERSIZE);
        ps.setLandscape(true);
        ps.setFitWidth((short) pagesWide);
        ps.setFitHeight((short) 0);
        sheet.setMargin(Sheet.LeftMargin, 0.4);
        sheet.setMargin(Sheet.RightMargin, 0.4);
        sheet.setMargin(Sheet.TopMargin, 1);
        sheet.setMargin(Sheet.BottomMargin, 1);
        sheet.setMargin(Sheet.HeaderMargin, 0.5);
        sheet.setMargin(Sheet.FooterMargin, 0.5);
        sheet.getHeader().setLeft("&8&K6B7A90&F");
        sheet.getHeader().setCenter("&8&K6B7A90&A");
        sheet.getHeader().setRight("&8&K6B7A90인쇄일 &D");
        sheet.getFooter().setCenter("&8&K6B7A90&P / &N");
        sheet.getFooter().setRight("&8&K6B7A90사내 한정");
        wb.setPrintArea(wb.getSheetIndex(sheet), 0, lastCol, 0, lastRow);
    }

    /**
     * 시트 이름 "이름_팀"(엑셀이 못 쓰는 글자는 바꾸고 31자까지). 겹치면 뒤에 (2), (3)…
     * <p>줄바꿈·탭 같은 제어 문자는 먼저 지운다. POI 의 createSafeSheetName 은 / \ ? * [ ] : 만 바꿔서, 검사가 생기기 전에
     * 저장된 "\r" 든 이름이 남아 있으면 인쇄 영역을 만들다 파일 전체가 500 이었다(2026-11-03 ZAP Z1). DB 값은 그대로 둔다.
     */
    static String uniqueSheetName(Employee e, Set<String> used) {
        String base = WorkbookUtil.createSafeSheetName(
                SingleLineValidator.withoutControlChars(e.getName() + "_" + teamNames(e)), '_');
        String name = base;
        for (int i = 2; containsIgnoreCase(used, name); i++) {
            String suffix = "(" + i + ")";
            name = base.substring(0, Math.min(base.length(), 31 - suffix.length())) + suffix;
        }
        used.add(name);
        return name;
    }

    private static boolean containsIgnoreCase(Set<String> names, String name) {
        return names.stream().anyMatch(n -> n.equalsIgnoreCase(name));
    }

    // --- 표시 값 ---

    /** 사용 기간: 하루면 "2026-06-29", 여러 날이면 "2026-07-01 ~ 2026-07-03" */
    private static String span(LeaveRequest r) {
        return r.getStartDate().equals(r.getEndDate()) ? r.getStartDate().toString()
                : r.getStartDate() + " ~ " + r.getEndDate();
    }

    /**
     * 사유: 경조사·공가는 규정 이름(반차면 "· 오전 반차", 달력일 기준이면 "· 달력일 기준"을 붙임), 병가는 신청 사유.
     */
    private static String reason(LeaveRequest r, boolean rule) {
        if (!rule) {
            return orDash(r.getReason());
        }
        return r.getSpecialRuleName()
                + (r.getHalfDayPart() != null ? " · " + r.getHalfDayPart().label() + " 반차" : "")
                + (r.countsCalendarDays() ? " · 달력일 기준" : "");
    }

    private static String orDash(String s) {
        return s == null || s.isBlank() ? "-" : s.strip();
    }

    /** 근속 "11년 7개월"(입사일부터 기준일까지). 입사일이 없으면 "-" */
    static String tenure(LocalDate hireDate, LocalDate asOf) {
        if (hireDate == null) {
            return "-";
        }
        Period p = hireDate.isAfter(asOf) ? Period.ZERO : Period.between(hireDate, asOf);
        return p.getYears() + "년 " + p.getMonths() + "개월";
    }

    /** 구분: 기간 시작일에 1년이 안 됐으면 "1년 미만 · 월 단위 발생", 아니면 "N년차 정기 부여"(N = 기간 시작일의 만 근속 연수) */
    static String grantKind(LocalDate hireDate, LeavePeriodCalculator.Period period) {
        if (hireDate == null) {
            return "-";
        }
        int years = hireDate.isAfter(period.start()) ? 0 : Period.between(hireDate, period.start()).getYears();
        return years < 1 ? "1년 미만 · 월 단위 발생" : years + "년차 정기 부여";
    }

    private static String weekday(LocalDate d) {
        return d.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.KOREAN);
    }

    private static void dateCell(Cell cell, Instant at) {
        if (at != null) {
            cell.setCellValue(LocalDate.ofInstant(at, ZONE));
        }
    }

    /** 고른 부서 소속이거나 고른 사용자. 아무것도 고르지 않으면 모두. */
    private static Predicate<Employee> selection(Collection<Long> departmentIds, Collection<Long> employeeIds) {
        Set<Long> departments = departmentIds == null ? Set.of() : Set.copyOf(departmentIds);
        Set<Long> employees = employeeIds == null ? Set.of() : Set.copyOf(employeeIds);
        if (departments.isEmpty() && employees.isEmpty()) {
            return e -> true;
        }
        return e -> employees.contains(e.getId()) || e.belongsToAny(departments);
    }

    /** 요약 시트 팀 칸·시트 이름의 팀: 소속 팀 이름(여러 팀을 맡은 팀장은 "1팀, 2팀"). 없으면 "부서 없음" */
    static String teamNames(Employee e) {
        List<Department> teams = e.getMemberDepartments();
        return teams.isEmpty() ? NO_DEPARTMENT
                : teams.stream().map(Department::getName).collect(Collectors.joining(", "));
    }

    /** 팀 묶음 기준: 소속 부서 경로 전부(이름이 같은 다른 부서를 한 묶음으로 합치지 않게) */
    static String teamPath(Employee e) {
        List<Department> teams = e.getMemberDepartments();
        return teams.isEmpty() ? NO_DEPARTMENT
                : teams.stream().map(LeaveReportService::departmentPath).collect(Collectors.joining(", "));
    }

    /** 개인 시트 부서: 회사(최상위 부서)를 뺀 경로 "연구소 > 개발팀". 최상위 부서 소속이면 그 이름 */
    static String departmentLabel(Employee e) {
        List<Department> teams = e.getMemberDepartments();
        if (teams.isEmpty()) {
            return NO_DEPARTMENT;
        }
        return teams.stream().map(d -> {
            List<Department> path = ancestry(d);
            List<Department> shown = path.size() > 1 ? path.subList(1, path.size()) : path;
            return shown.stream().map(Department::getName).collect(Collectors.joining(PATH_SEPARATOR));
        }).collect(Collectors.joining(", "));
    }

    static String departmentPath(Department d) {
        if (d == null) {
            return NO_DEPARTMENT;
        }
        return ancestry(d).stream().map(Department::getName).collect(Collectors.joining(PATH_SEPARATOR));
    }

    /** 부서 트리 순서(형제끼리는 정렬 순서, 이름 순). 상위 부서가 하위 부서보다 먼저, 부서 없는 직원은 맨 뒤. */
    static int compareDepartments(Department a, Department b) {
        if (a == null || b == null) {
            return a == b ? 0 : a == null ? 1 : -1;
        }
        List<Department> pa = ancestry(a);
        List<Department> pb = ancestry(b);
        for (int i = 0; i < Math.min(pa.size(), pb.size()); i++) {
            Department x = pa.get(i);
            Department y = pb.get(i);
            if (same(x, y)) {
                continue;
            }
            return Comparator.comparingInt(Department::getSortOrder)
                    .thenComparing(Department::getName)
                    .thenComparing(Department::getId, Comparator.nullsLast(Comparator.naturalOrder()))
                    .compare(x, y);
        }
        return Integer.compare(pa.size(), pb.size());
    }

    /** 같은 부서인지(지연 로딩 프록시와 실제 객체가 섞일 수 있어 id 로도 비교). */
    private static boolean same(Department x, Department y) {
        return x == y || (x.getId() != null && x.getId().equals(y.getId()));
    }

    /** 최상위 부서부터 자신까지. 부서 고리가 있어도 멈춘다({@link Department#selfAndAncestors}). */
    static List<Department> ancestry(Department d) {
        return d.selfAndAncestors().reversed();
    }

    // --- 엑셀 도우미 ---

    private static Row row(Sheet sheet, int r, double height) {
        Row row = sheet.getRow(r) != null ? sheet.getRow(r) : sheet.createRow(r);
        row.setHeightInPoints((float) height);
        return row;
    }

    private static Cell styled(Cell cell, CellStyle style) {
        cell.setCellStyle(style);
        return cell;
    }

    private static void widths(Sheet sheet, double[] widths) {
        for (int c = 0; c < widths.length; c++) {
            width(sheet, c, widths[c]);
        }
    }

    private static void width(Sheet sheet, int col, double chars) {
        sheet.setColumnWidth(col, (int) Math.round(chars * 256));
    }

    /** 엑셀 글자 폭 어림: 한글 등 넓은 글자 2, 그 외 1. */
    private static double displayWidth(String s) {
        return s.codePoints().mapToDouble(cp -> cp > 0x2E80 ? 2 : 1).sum();
    }

    private static XSSFColor color(int rgb) {
        return new XSSFColor(new byte[] {(byte) (rgb >> 16), (byte) (rgb >> 8), (byte) rgb}, null);
    }

    /**
     * 양식의 칸 서식(글꼴 맑은 고딕). 표 줄은 흰색/옅은 회색(F7F9FC)을 번갈아 칠하고, 팀 묶음의 마지막 줄은 아래 선을 진하게.
     * 선 색은 양식 그대로 두고 표의 모든 칸에 상하좌우로 긋는다(격자가 보이게, 2026-10-27 사용자 결정).
     * 같은 조합은 한 번만 만든다(엑셀 서식 수 한도).
     */
    private static final class Styles {
        private static final int NAVY = 0x0E1D36;
        private static final int INK = 0x11203A;
        private static final int GRAY = 0x6B7A90;
        private static final int BLUE = 0x1F5FD6;
        private static final int WHITE = 0xFFFFFF;
        private static final int BAND = 0xF7F9FC;
        private static final int DAY = 0xDCE8FB;
        private static final int DAY_BAND = 0xCFDFF8;
        private static final int ROW_LINE = 0xD5DCE6;
        private static final int GROUP_LINE = 0x7F8FA6;
        private static final int DAY_LINE = 0x9FB8DE;

        static final String DATE = "yyyy\\-mm\\-dd";
        static final String INTEGER = "#,##0;\\(#,##0\\);\\-";
        static final String DAYS = "#,##0.0##;\\(#,##0.0##\\);\\-";

        private final XSSFWorkbook wb;
        private final Map<String, XSSFCellStyle> cache = new HashMap<>();
        private final Map<String, XSSFFont> fonts = new HashMap<>();
        /** 표 바깥 칸용 복사본: "원래 서식 번호/바깥 변" → 서식 */
        private final Map<String, XSSFCellStyle> edges = new HashMap<>();

        final CellStyle title;
        final CellStyle subtitle;
        final CellStyle underline;
        final CellStyle asOf;
        final CellStyle legend;
        final CellStyle legendFill;
        final CellStyle header;
        final CellStyle team;
        final CellStyle teamEnd;
        final CellStyle day;
        final CellStyle dayBand;
        final CellStyle section;
        final CellStyle note;
        final CellStyle muted;
        final CellStyle rate;
        final CellStyle dayCount;
        /** 색 안내 견본 칸(요약 시트 조건부 서식과 같은 색) */
        final CellStyle sampleNewcomer;
        final CellStyle sampleHalf;
        final CellStyle sampleHourly;
        final CellStyle sampleFuture;
        final CellStyle sampleNegative;

        Styles(XSSFWorkbook wb) {
            this.wb = wb;
            // 맨 위 큰 제목은 양식(12pt)보다 크게 16pt(2026-10-27 사용자 요청), 줄 높이도 그만큼
            title = style("title", font(true, 16, NAVY), null, null, HorizontalAlignment.GENERAL, 0, null);
            subtitle = style("subtitle", font(false, 9, GRAY), null, Line.TITLE, HorizontalAlignment.GENERAL, 0, null);
            underline = style("underline", font(false, 10, INK), null, Line.TITLE, HorizontalAlignment.GENERAL, 0, null);
            asOf = style("asOf", font(false, 9, GRAY), null, Line.TITLE, HorizontalAlignment.RIGHT, 0, null);
            legend = style("legend", font(true, 10, WHITE), NAVY, null, HorizontalAlignment.LEFT, 1, null);
            legendFill = style("legendFill", font(false, 10, INK), NAVY, null, HorizontalAlignment.GENERAL, 0, null);
            header = style("header", font(true, 10, WHITE), NAVY, Line.HEADER, HorizontalAlignment.CENTER, 0, null);
            team = style("team", font(true, 10, INK), WHITE, Line.ROW, HorizontalAlignment.CENTER, 0, null);
            teamEnd = style("teamEnd", font(true, 10, INK), WHITE, Line.GROUP_END, HorizontalAlignment.CENTER, 0, null);
            day = style("day", font(false, 10, INK), DAY, Line.DAY, HorizontalAlignment.CENTER, 0, DATE);
            dayBand = style("dayBand", font(false, 10, INK), DAY_BAND, Line.DAY, HorizontalAlignment.CENTER, 0, DATE);
            section = style("section", font(true, 11, NAVY), null, null, HorizontalAlignment.GENERAL, 0, null);
            note = style("note", font(false, 9, GRAY), null, null, HorizontalAlignment.GENERAL, 0, null);
            muted = style("muted", font(false, 10, GRAY), null, Line.ROW, HorizontalAlignment.CENTER, 0, null);
            rate = style("rate", font(true, 10, INK), null, Line.ROW, HorizontalAlignment.RIGHT, 1, "0.0%;\\(0.0%\\);\\-");
            dayCount = style("dayCount", font(true, 10, INK), null, Line.ROW, HorizontalAlignment.CENTER, 0, "0\\일;;\\-");
            sampleNewcomer = style("sampleNewcomer", font(true, 10, INK), NEWCOMER_FILL, Line.ROW,
                    HorizontalAlignment.CENTER, 0, null);
            sampleHalf = style("sampleHalf", font(false, 10, INK), HALF_FILL, Line.DAY, HorizontalAlignment.CENTER, 0,
                    null);
            sampleHourly = style("sampleHourly", font(false, 10, INK), HOURLY_FILL, Line.DAY,
                    HorizontalAlignment.CENTER, 0, null);
            sampleFuture = style("sampleFuture", font(true, 10, FUTURE_FONT), DAY, Line.DAY,
                    HorizontalAlignment.CENTER, 0, null);
            sampleNegative = style("sampleNegative", font(true, 10, NEGATIVE_FONT), null, Line.ROW,
                    HorizontalAlignment.CENTER, 0, null);
        }

        /** 표 줄 아래 선: 보통 옅은 선, 팀 묶음 끝은 진한 선 */
        private static Line rowLine(boolean groupEnd) {
            return groupEnd ? Line.GROUP_END : Line.ROW;
        }

        private static Integer band(boolean band) {
            return band ? BAND : null;
        }

        CellStyle number(boolean band, boolean end) {
            return row("number", font(false, 10, INK), band, end, HorizontalAlignment.CENTER, 0, INTEGER);
        }

        CellStyle name(boolean band, boolean end) {
            return row("name", font(true, 10, INK), band, end, HorizontalAlignment.CENTER, 0, null);
        }

        CellStyle text(boolean band, boolean end) {
            return row("text", font(false, 10, INK), band, end, HorizontalAlignment.CENTER, 0, null);
        }

        CellStyle plain(boolean band) {
            return text(band, false);
        }

        CellStyle date(boolean band, boolean end) {
            return row("date", font(false, 10, INK), band, end, HorizontalAlignment.CENTER, 0, DATE);
        }

        CellStyle days(boolean band, boolean end) {
            return row("days", font(false, 10, INK), band, end, HorizontalAlignment.RIGHT, 1, DAYS);
        }

        CellStyle daysBold(boolean band, boolean end) {
            return row("daysBold", font(true, 10, INK), band, end, HorizontalAlignment.RIGHT, 1, DAYS);
        }

        CellStyle daysBlue(boolean band, boolean end) {
            return row("daysBlue", font(true, 10, BLUE), band, end, HorizontalAlignment.RIGHT, 1, DAYS);
        }

        /** 개인 시트 사용일: 날짜 뒤 "(반차)"·"(2h)" 서식, 기준일 뒤면 파란 굵게 */
        CellStyle usedDate(boolean band, boolean future, String mark) {
            String format = mark.isEmpty() ? DATE : DATE + "\"" + mark + "\"";
            return row("used" + mark + future, future ? font(true, 10, BLUE) : font(false, 10, INK), band, false,
                    HorizontalAlignment.CENTER, 0, format);
        }

        private CellStyle row(String key, XSSFFont font, boolean band, boolean end, HorizontalAlignment align,
                              int indent, String format) {
            return style(key + band + end, font, band(band), rowLine(end), align, indent, format);
        }

        private XSSFCellStyle style(String key, XSSFFont font, Integer fill, Line line, HorizontalAlignment align,
                                    int indent, String format) {
            return cache.computeIfAbsent(key, k -> {
                XSSFCellStyle s = wb.createCellStyle();
                s.setFont(font);
                if (fill != null) {
                    s.setFillForegroundColor(color(fill));
                    s.setFillPattern(FillPatternType.SOLID_FOREGROUND);
                }
                if (line != null) {
                    line.apply(s);
                }
                s.setAlignment(align);
                s.setVerticalAlignment(align == HorizontalAlignment.GENERAL ? VerticalAlignment.BOTTOM
                        : VerticalAlignment.CENTER);
                s.setIndention((short) indent);
                if (format != null) {
                    s.setDataFormat(wb.createDataFormat().getFormat(format));
                }
                return s;
            });
        }

        /**
         * 표(머리줄부터 마지막 줄까지) 바깥 테두리를 조금 진한 선(팀 묶음 끝과 같은 색)으로 그어 표끼리 구분되게 한다
         * (2026-10-27 사용자 요청). 바깥 칸의 서식을 그 변만 바꾼 복사본으로 갈아 끼운다(안쪽 선은 그대로).
         */
        void outline(Sheet sheet, int firstRow, int lastRow, int firstCol, int lastCol) {
            for (int r = firstRow; r <= lastRow; r++) {
                Row row = sheet.getRow(r) != null ? sheet.getRow(r) : sheet.createRow(r);
                for (int c = firstCol; c <= lastCol; c++) {
                    boolean top = r == firstRow;
                    boolean bottom = r == lastRow;
                    boolean left = c == firstCol;
                    boolean right = c == lastCol;
                    if (!top && !bottom && !left && !right) {
                        continue;
                    }
                    Cell cell = row.getCell(c) != null ? row.getCell(c) : row.createCell(c);
                    XSSFCellStyle base = (XSSFCellStyle) cell.getCellStyle();
                    String key = base.getIndex() + "/" + top + bottom + left + right;
                    cell.setCellStyle(edges.computeIfAbsent(key, k -> {
                        XSSFCellStyle s = wb.createCellStyle();
                        s.cloneStyleFrom(base);
                        if (top) {
                            s.setBorderTop(BorderStyle.THIN);
                            s.setTopBorderColor(color(GROUP_LINE));
                        }
                        if (bottom) {
                            s.setBorderBottom(BorderStyle.THIN);
                            s.setBottomBorderColor(color(GROUP_LINE));
                        }
                        if (left) {
                            s.setBorderLeft(BorderStyle.THIN);
                            s.setLeftBorderColor(color(GROUP_LINE));
                        }
                        if (right) {
                            s.setBorderRight(BorderStyle.THIN);
                            s.setRightBorderColor(color(GROUP_LINE));
                        }
                        return s;
                    }));
                }
            }
        }

        private XSSFFont font(boolean bold, int points, int rgb) {
            return fonts.computeIfAbsent(bold + "/" + points + "/" + rgb, k -> {
                XSSFFont f = wb.createFont();
                f.setFontName("맑은 고딕");
                f.setFontHeightInPoints((short) points);
                f.setBold(bold);
                f.setColor(color(rgb));
                return f;
            });
        }

        /**
         * 양식의 테두리. 3행 아래 선 말고는 모두 상하좌우 가는 선이고, 양식의 선 색을 쓴다(아래 선 색이 양식과 같다:
         * 머리줄 남색, 표 줄 옅은 회색, 팀 묶음 끝 진한 회색, 사용일 칸 파랑).
         */
        private enum Line {
            /** 3행 아래 파란 굵은 선 */
            TITLE,
            /** 머리줄: 아래 남색, 위·좌우 옅은 회색 */
            HEADER,
            /** 표 칸(팀 칸 포함): 네 변 옅은 회색 */
            ROW,
            /** 팀 묶음 마지막 줄: 아래 진한 회색, 위·좌우 옅은 회색 */
            GROUP_END,
            /** 사용일 칸: 네 변 파랑 */
            DAY;

            void apply(XSSFCellStyle s) {
                switch (this) {
                    case TITLE -> bottom(s, BorderStyle.MEDIUM, BLUE);
                    case HEADER -> grid(s, ROW_LINE, NAVY);
                    case ROW -> grid(s, ROW_LINE, ROW_LINE);
                    case GROUP_END -> grid(s, ROW_LINE, GROUP_LINE);
                    case DAY -> grid(s, DAY_LINE, DAY_LINE);
                }
            }

            private static void bottom(XSSFCellStyle s, BorderStyle style, int rgb) {
                s.setBorderBottom(style);
                s.setBottomBorderColor(color(rgb));
            }

            /** 위·좌우는 sides 색, 아래는 bottom 색의 가는 선 */
            private static void grid(XSSFCellStyle s, int sides, int bottom) {
                s.setBorderTop(BorderStyle.THIN);
                s.setTopBorderColor(color(sides));
                s.setBorderLeft(BorderStyle.THIN);
                s.setLeftBorderColor(color(sides));
                s.setBorderRight(BorderStyle.THIN);
                s.setRightBorderColor(color(sides));
                bottom(s, BorderStyle.THIN, bottom);
            }
        }
    }
}
