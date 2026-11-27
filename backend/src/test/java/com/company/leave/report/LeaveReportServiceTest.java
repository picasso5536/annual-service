package com.company.leave.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.absence.domain.AbsenceCategory;
import com.company.leave.absence.domain.AbsenceType;
import com.company.leave.absence.domain.LeaveOfAbsence;
import com.company.leave.absence.repository.LeaveOfAbsenceRepository;
import com.company.leave.calendar.domain.Holiday;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.employee.domain.Employee;
import com.company.leave.leave.LeaveBalanceService;
import com.company.leave.leave.accrual.LeavePeriodCalculator;
import com.company.leave.leave.accrual.WorkdayCalculator;
import com.company.leave.leave.domain.AnnualDeductionMode;
import com.company.leave.leave.domain.DayPortion;
import com.company.leave.leave.domain.HalfDayPart;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveType;
import com.company.leave.leave.repository.LeaveRequestRepository;
import com.company.leave.policy.PolicyService;
import com.company.leave.policy.domain.GrantBasis;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.position.Position;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 연차 사용 현황 엑셀(2026-10-27 사용자가 준 양식 "연차_사용현황_2026.xlsx"): 첫 시트는 연도 요약(팀별 직원 한 줄, 사용일 칸,
 * 사용·남은 연차 수식, 아래 경조사·공가·병가 표와 휴직 사용 내역 표), 그 뒤 직원마다 "이름_팀" 시트(개인별 휴가 사용 대장).
 * 실제 엑셀 파일로 다시 읽어 확인한다(수식은 계산해 둔 값으로).
 * <p>지키는 규칙: 양식과 같은 자리·문구, 연차처럼 차감하는 승인 휴가만(종일 날짜 값, 반차 "(반차)", 시간차 "(2h)"),
 * 남은 연차는 시스템 잔여와 같음(당겨쓴 연차 갚기 포함), 부서 트리 → 입사일 순, 고른 부서·사용자만, 팀장은 맡은 팀 범위 안만,
 * 틀 고정·자동 필터 없음, 화면 눈금선 보임, 표 칸마다 상하좌우 가는 테두리(색은 양식의 선 색, 2026-10-27 사용자 요청·결정).
 * 개인 시트 맨 아래 "휴직 내역" 표는 연차 기간과 겹치는 승인된 휴직(docs/decisions/2026-11-17-leave-of-absence.md 결정 9).
 * 요약 시트 "휴직 사용 내역" 표는 같은 휴직을 대상 전원 모아 종류 · 휴직 기간 · 달력일 수로(사유 없음).
 * <p>근거: docs/policy/policy-overview.md 12장(리포트), docs/decisions/2026-10-27-report-excel-format.md.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("연차 사용 현황 엑셀")
class LeaveReportServiceTest {

    /** 서비스와 같은 서울 기준 오늘(PC 시간대가 달라도 날짜가 어긋나지 않게) */
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Seoul"));
    /** 2024년: 1월 1일 ~ 12월 31일 기간 */
    private static final LeavePeriodCalculator.Period Y2024 =
            new LeavePeriodCalculator.Period(2024, LocalDate.of(2024, 1, 1), LocalDate.of(2024, 12, 31));
    /** A열은 비워 두고 B열부터 쓴다 */
    private static final int B = 1;
    /** 요약 시트: 6행 머리줄, 7행부터 직원, L열부터 사용일 */
    private static final int HEADER_ROW = 5;
    private static final int FIRST_ROW = 6;
    private static final int FIRST_DAY_COL = 11;
    private static final int USED_COL = 9;
    private static final int REMAINING_COL = 10;

    @Mock private LeaveBalanceService balanceService;
    @Mock private LeaveRequestRepository requestRepository;
    @Mock private HolidayRepository holidayRepository;
    @Mock private PolicyService policyService;
    /** 따로 정하지 않으면 빈 목록(휴직 없음) */
    @Mock private LeaveOfAbsenceRepository absenceRepository;

    private LeaveReportService service;
    private final LeaveType annual = type("ANNUAL", DayPortion.FULL, "1.0", AnnualDeductionMode.DEDUCT);
    private final LeaveType halfDay = type("HALF_AM", DayPortion.HALF, "0.5", AnnualDeductionMode.DEDUCT);
    private final LeaveType hourly = type("HOURLY", DayPortion.HOURLY, "0.125", AnnualDeductionMode.DEDUCT);
    private final LeaveType condolenceType = type("CONDOLENCE", DayPortion.FULL, "0.0", AnnualDeductionMode.NONE);
    private final LeaveType publicDuty = type("OFFICIAL", DayPortion.FULL, "0.0", AnnualDeductionMode.NONE);
    private final LeaveType sickLeave = type("SICK", DayPortion.FULL, "0.0", AnnualDeductionMode.EXHAUST_FIRST);

    /** 잔액·휴가·공휴일 저장소와 정책은 가짜로(입사일 기준), 근무일 계산은 실제 것으로 서비스를 만든다. */
    @BeforeEach
    void setUp() {
        service = new LeaveReportService(balanceService, requestRepository, holidayRepository, new WorkdayCalculator(),
                policyService, absenceRepository);
        LeavePolicy policy = mock(LeavePolicy.class);
        lenient().when(policy.getGrantBasis()).thenReturn(GrantBasis.HIRE_DATE);
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
    }

    // 올해 보고서를 12월 31일 기준으로 뽑으면 아직 안 온 기간이 섞인다. 퇴사자도 그해 사용 기록이 있으므로 빼지 않는다.
    @Test
    @DisplayName("올해 보고서는 오늘 기준이고 퇴사자도 포함해 조회한다")
    void currentYearReportUsesTodayAndIncludesResigned() throws IOException {
        // given: 대상 없음
        when(balanceService.balancesAsOf(any(), anyBoolean(), anyBoolean())).thenReturn(List.of());

        // when: 올해 보고서
        service.exportUsage(TODAY.getYear());

        // then: 오늘 기준, 퇴사자 포함(activeOnly=false), 관리 전용 계정 제외
        verify(balanceService).balancesAsOf(TODAY, false, false);
    }

    // 지난해 보고서는 그해가 끝난 시점(12월 31일)에 쓰고 있던 기간이어야 한다.
    @Test
    @DisplayName("다른 해 보고서는 그해 12월 31일 기준이다")
    void otherYearReportUsesDecember31OfThatYear() throws IOException {
        // given: 대상 없음
        when(balanceService.balancesAsOf(any(), anyBoolean(), anyBoolean())).thenReturn(List.of());

        // when: 2024년 보고서
        Sheet sheet = sheet(service.exportUsage(2024), 0);

        // then: 12월 31일 기준으로 조회하고 3행 오른쪽에 기준일
        verify(balanceService).balancesAsOf(LocalDate.of(2024, 12, 31), false, false);
        assertThat(cell(sheet, 2, 10)).isEqualTo("기준일: 2024-12-31   단위: 일");
    }

    // 받은 양식과 칸 자리·문구가 같아야 회사가 쓰던 파일과 나란히 보거나 이어 붙일 수 있다.
    @Test
    @DisplayName("요약 시트는 양식과 같은 자리에 제목 머리줄 사용일 번호 25칸을 쓴다")
    void summarySheetWritesTitleHeaderAnd25DayColumnsLikeTemplate() throws IOException {
        // given: 직원 한 명
        Employee kimHaneul = employee(1L, "김하늘", null);
        givenPeriodBalance(kimHaneul, balance(1L, "15", "0"));
        givenHolidays();
        givenApproved();

        // when: 2024년 보고서
        XSSFWorkbook wb = workbook(service.exportUsage(2024));
        Sheet sheet = wb.getSheetAt(0);

        // then: 시트 이름 2024, B2 제목, B3 부제, 5행 사용일 안내, 6행 머리줄 B~K 와 사용일 번호 1~25
        assertThat(sheet.getSheetName()).isEqualTo("2024");
        assertThat(sheet.getRow(0).getCell(B)).as("A열·1행은 비움").isNull();
        assertThat(cell(sheet, 1, B)).isEqualTo("2024년 연차 사용 현황");
        // then: 맨 위 큰 제목은 16pt 굵게(2026-10-27 사용자 요청: 양식 12pt 보다 크게), 직원 시트 제목도 같다
        for (Sheet s : List.of(sheet, wb.getSheetAt(1))) {
            assertThat(wb.getFontAt(s.getRow(1).getCell(B).getCellStyle().getFontIndex()).getFontHeightInPoints())
                    .as("%s 제목 글자 크기", s.getSheetName()).isEqualTo((short) 16);
        }
        assertThat(cell(sheet, 2, B)).isEqualTo(LeaveReportService.SUBTITLE);
        assertThat(cell(sheet, 4, FIRST_DAY_COL)).isEqualTo(LeaveReportService.DAY_LEGEND);
        assertThat(cells(sheet.getRow(HEADER_ROW)).subList(B, FIRST_DAY_COL)).containsExactly(
                "번호", "팀", "이름", "입사일", "사용 기간", "연차", "추가일", "전체 연차", "사용", "남은 연차");
        assertThat(cell(sheet, HEADER_ROW, FIRST_DAY_COL)).isEqualTo("1.0");
        assertThat(cell(sheet, HEADER_ROW, FIRST_DAY_COL + 24)).isEqualTo("25.0");
        assertThat(sheet.getRow(HEADER_ROW).getCell(FIRST_DAY_COL + 25)).as("양식은 25칸").isNull();
        // then: 틀 고정·자동 필터 없음(거르기 단추가 머리줄 글씨를 가림), 화면 눈금선은 보이고 인쇄는 안 함(2026-10-27 사용자 요청)
        assertThat(sheet.getPaneInformation()).isNull();
        assertThat(wb.getSheetAt(1).getPaneInformation()).as("직원 시트도 틀 고정 없음").isNull();
        assertThat(wb.getSheetAt(0).getCTWorksheet().isSetAutoFilter()).isFalse();
        for (Sheet s : List.of(sheet, wb.getSheetAt(1))) {
            assertThat(s.isDisplayGridlines()).as("%s 화면 눈금선", s.getSheetName()).isTrue();
            assertThat(s.isPrintGridlines()).as("%s 인쇄 눈금선", s.getSheetName()).isFalse();
        }
    }

    // 양식의 사용 수식은 종일은 날짜 값(COUNT), 반차·시간차는 "날짜(반차)"·"날짜(2h)" 글자(COUNTIF)로 센다.
    // 글자로만 쓰면 COUNT 가 0 이 되고, 반차를 날짜 값으로 쓰면 COUNTIF 가 못 센다.
    @Test
    @DisplayName("사용일은 종일은 날짜 값 반차와 시간차는 표시를 붙인 글자이고 사용은 수식으로 센다")
    void usageDaysAreDatesOrMarkedTextAndUsedIsFormula() throws IOException {
        // given: 2/29~3/4 연차(3/1 공휴일), 6/3 시간차 2시간, 5/8 반차. 신청 순서와 날짜 순서가 다르다
        Employee kimHaneul = employee(1L, "김하늘", null);
        givenPeriodBalance(kimHaneul, balance(1L, "15", "2.75"));
        givenHolidays(LocalDate.of(2024, 3, 1));
        givenApproved(
                // 목~월: 3/1 공휴일, 주말을 빼면 2/29·3/4 두 칸
                request(kimHaneul, annual, LocalDate.of(2024, 2, 29), LocalDate.of(2024, 3, 4), "2", "2"),
                request(kimHaneul, hourly, LocalDate.of(2024, 6, 3), LocalDate.of(2024, 6, 3), "0.25", "0.25"),
                request(kimHaneul, halfDay, LocalDate.of(2024, 5, 8), LocalDate.of(2024, 5, 8), "0.5", "0.5"));

        // when: 2024년 보고서
        Sheet sheet = sheet(service.exportUsage(2024), 0);

        // then: 날짜 순 네 칸(종일 두 칸은 날짜 값), 다섯째 칸은 빈칸
        assertThat(cells(sheet.getRow(FIRST_ROW)).subList(FIRST_DAY_COL, FIRST_DAY_COL + 5)).containsExactly(
                "2024-02-29", "2024-03-04", "2024-05-08(반차)", "2024-06-03(2h)", "");
        assertThat(sheet.getRow(FIRST_ROW).getCell(FIRST_DAY_COL).getCellType()).isEqualTo(CellType.NUMERIC);
        // then: 사용 = 2 + 0.5 + 2/8 = 2.75(수식), 남은 연차 = 전체 − 사용 = 12.25
        assertThat(sheet.getRow(FIRST_ROW).getCell(USED_COL).getCellFormula()).startsWith("COUNT(L7:AJ7)");
        assertThat(cell(sheet, FIRST_ROW, USED_COL)).isEqualTo("2.75");
        assertThat(sheet.getRow(FIRST_ROW).getCell(REMAINING_COL).getCellFormula()).isEqualTo("I7-J7");
        assertThat(cell(sheet, FIRST_ROW, REMAINING_COL)).isEqualTo("12.25");
    }

    // 시간차는 1~7시간이 있다. 양식 수식(1h~3h)만 따라 쓰면 4시간 이상이 사용에서 빠진다.
    @Test
    @DisplayName("사용 수식은 1시간부터 7시간까지 시간차를 센다")
    void usedFormulaCountsHourlyLeaveFrom1To7Hours() {
        // when: 사용 수식
        String formula = LeaveReportService.usedFormula("L7:AJ7");

        // then: 반차 0.5, 1h~7h 는 시간 ÷ 8
        assertThat(formula).isEqualTo("COUNT(L7:AJ7)+COUNTIF(L7:AJ7,\"*(반차)\")*0.5+(COUNTIF(L7:AJ7,\"*(1h)\")"
                + "+COUNTIF(L7:AJ7,\"*(2h)\")*2+COUNTIF(L7:AJ7,\"*(3h)\")*3+COUNTIF(L7:AJ7,\"*(4h)\")*4"
                + "+COUNTIF(L7:AJ7,\"*(5h)\")*5+COUNTIF(L7:AJ7,\"*(6h)\")*6+COUNTIF(L7:AJ7,\"*(7h)\")*7)/8");
    }

    // 정책 12장: 연차·반차·시간차의 승인 사용만, 기간은 직원마다 자기 연차 기간. 기산일에 걸친 휴가는 이번 기간 날만 센다
    // (지난 기간 날을 넣으면 두 기간 보고서에 같은 날이 두 번 나온다).
    @Test
    @DisplayName("연차처럼 차감하지 않는 종류와 연차 기간 밖의 날은 사용일에 넣지 않는다")
    void excludesNonDeductTypesAndDaysOutsidePeriodFromUsageDays() throws IOException {
        // given: 경조사 하루, 작년 12/29~올해 1/2 연차(올해 몫 1/1·1/2), 7/1 연차
        Employee kimHaneul = employee(1L, "김하늘", null);
        givenPeriodBalance(kimHaneul, balance(1L, "15", "3"));
        givenHolidays();
        givenApproved(request(kimHaneul, condolenceType, LocalDate.of(2024, 4, 1), LocalDate.of(2024, 4, 1), "1", "0"),
                request(kimHaneul, annual, LocalDate.of(2023, 12, 29), LocalDate.of(2024, 1, 2), "3", "3"),
                request(kimHaneul, annual, LocalDate.of(2024, 7, 1), LocalDate.of(2024, 7, 1), "1", "1"));

        // when: 2024년 보고서
        Sheet sheet = sheet(service.exportUsage(2024), 0);

        // then: 1/1·1/2·7/1 세 칸, 사용 3
        assertThat(cells(sheet.getRow(FIRST_ROW)).subList(FIRST_DAY_COL, FIRST_DAY_COL + 4))
                .containsExactly("2024-01-01", "2024-01-02", "2024-07-01", "");
        assertThat(cell(sheet, FIRST_ROW, USED_COL)).isEqualTo("3.0");
    }

    // 당겨쓴 연차는 다음 기간 이월(마이너스)로 갚는다. 칸에 없는 몫이라 "전체 − 사용"만 쓰면 시스템 잔여와 달라진다.
    @Test
    @DisplayName("남은 연차는 당겨쓴 연차 갚기를 반영해 시스템 잔여와 같고 안내 줄을 붙인다")
    void remainingMatchesSystemBalanceWithBorrowRepaymentAndNote() throws IOException {
        // given: 부여 15, 포상 1, 이월 −2(지난 기간에 당겨씀), 7/1 하루 사용 → 시스템 잔여 13
        Employee kimHaneul = employee(1L, "김하늘", null);
        LeaveBalance b = balance(1L, "15", "1");
        b.addAwarded(BigDecimal.ONE);
        b.setCarriedOver(new BigDecimal("-2"));
        givenPeriodBalance(kimHaneul, b);
        givenHolidays();
        givenApproved(request(kimHaneul, annual, LocalDate.of(2024, 7, 1), LocalDate.of(2024, 7, 1), "1", "1"));

        // when: 2024년 보고서
        Sheet sheet = sheet(service.exportUsage(2024), 0);

        // then: 연차 15, 추가일 1, 전체 16, 사용 1, 남은 연차 = I−J−2 = 13
        assertThat(cells(sheet.getRow(FIRST_ROW)).subList(6, 11)).containsExactly("15.0", "1.0", "16.0", "1.0", "13.0");
        assertThat(sheet.getRow(FIRST_ROW).getCell(REMAINING_COL).getCellFormula()).isEqualTo("I7-J7-2");
        assertThat(columnBTexts(sheet)).contains(LeaveReportService.SUMMARY_NOTE_ADJUSTED);
    }

    // 정책 12장: 부서 트리 순서 → 부서 안은 입사일 순. 같은 팀은 팀 칸을 하나로 합쳐 양식처럼 보인다.
    @Test
    @DisplayName("부서 트리 순서와 입사일 순으로 정렬하고 같은 팀은 팀 칸을 합친다")
    void sortsByDepartmentTreeAndHireDateAndMergesTeamCells() throws IOException {
        // given: 연구소 > 개발팀(정렬 0) · QA(정렬 1). 개발팀 둘(입사 2020, 2018), QA 하나
        Department lab = department(1L, "연구소", null, 0);
        Department devTeam = department(2L, "개발팀", lab, 0);
        Department qa = department(3L, "QA", lab, 1);
        Employee laterHire = employee(1L, "나중", devTeam);
        ReflectionTestUtils.setField(laterHire, "hireDate", LocalDate.of(2020, 1, 1));
        Employee earlierHire = employee(2L, "먼저", devTeam);
        ReflectionTestUtils.setField(earlierHire, "hireDate", LocalDate.of(2018, 1, 1));
        Employee qaMember = employee(3L, "큐에이", qa);
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of(
                new LeaveBalanceService.PeriodBalance(qaMember, Y2024, balance(3L, "15", "0")),
                new LeaveBalanceService.PeriodBalance(laterHire, Y2024, balance(1L, "15", "0")),
                new LeaveBalanceService.PeriodBalance(earlierHire, Y2024, balance(2L, "15", "0"))));
        givenHolidays();
        givenApproved();

        // when: 2024년 보고서
        Sheet sheet = sheet(service.exportUsage(2024), 0);

        // then: 먼저 · 나중 · 큐에이, 팀 칸은 팀 이름, 개발팀 두 줄만 합침
        assertThat(summaryNames(sheet)).containsExactly("먼저", "나중", "큐에이");
        assertThat(cell(sheet, FIRST_ROW, 2)).isEqualTo("개발팀");
        assertThat(cell(sheet, FIRST_ROW + 2, 2)).isEqualTo("QA");
        assertThat(sheet.getMergedRegions()).contains(new CellRangeAddress(FIRST_ROW, FIRST_ROW + 1, 2, 2));
    }

    // 2026-10-27 사용자 요청: 양식의 옅은 아래 선만으로는 격자가 안 보여 표의 모든 칸에 상하좌우 가는 선(선 색은 아래 바깥 테두리
    // 테스트가 본다). 합친 칸(팀·사유·사용 기간)은 안쪽 칸까지 서식을 넣어야 바깥 테두리가 끊기지 않는다.
    @Test
    @DisplayName("표의 모든 칸은 상하좌우 가는 테두리다")
    void allTableCellsHaveThinBordersOnAllSides() throws IOException {
        // given: 같은 팀 둘(팀 칸 합침), 한 명은 7/1 연차, 경조사·공가·병가는 없음
        Department devTeam = department(1L, "개발팀", null, 0);
        Employee kaon = employee(1L, "가온", devTeam);
        Employee narae = employee(2L, "나래", devTeam);
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of(
                new LeaveBalanceService.PeriodBalance(kaon, Y2024, balance(1L, "15", "1")),
                new LeaveBalanceService.PeriodBalance(narae, Y2024, balance(2L, "15", "0"))));
        givenHolidays();
        givenApproved(request(kaon, annual, LocalDate.of(2024, 7, 1), LocalDate.of(2024, 7, 1), "1", "1"));

        // when: 2024년 보고서
        XSSFWorkbook wb = workbook(service.exportUsage(2024));
        Sheet summary = wb.getSheetAt(0);
        Sheet personal = wb.getSheetAt(1);

        // then: 요약 시트 머리줄·번호·합친 팀 칸 두 줄·남은 연차·사용일 칸(찬 칸, 빈 칸)
        int condolence = titleRow(summary, LeaveReportService.CONDOLENCE_TITLE);
        for (int[] at : new int[][] {{HEADER_ROW, B}, {HEADER_ROW, FIRST_DAY_COL}, {FIRST_ROW, B}, {FIRST_ROW, 2},
                {FIRST_ROW + 1, 2}, {FIRST_ROW + 1, REMAINING_COL}, {FIRST_ROW, FIRST_DAY_COL},
                {FIRST_ROW + 1, FIRST_DAY_COL + 24}, {condolence + 1, B}, {condolence + 2, B + 1},
                {condolence + 2, B + 5}}) {
            assertThat(borders(summary, at[0], at[1])).as("요약 %s", java.util.Arrays.toString(at)).containsOnly(BorderStyle.THIN);
        }
        // then: 직원 시트 기본 정보·요약·연차 사용 내역(합친 사유 칸 끝 K열)·내역 없음 표
        int sick = titleRow(personal, "병가 사용 내역  (0건 · 0일)");
        for (int[] at : new int[][] {{4, B}, {5, B + 9}, {8, B + 5}, {11, B + 9}, {12, B + 1}, {12, B + 9},
                {sick + 1, B + 2}, {sick + 2, B + 1}, {sick + 2, B + 7}}) {
            assertThat(borders(personal, at[0], at[1])).as("직원 %s", java.util.Arrays.toString(at)).containsOnly(BorderStyle.THIN);
        }
    }

    // 2026-10-27 사용자 요청: 표가 어디서 어디까지인지 구분되게 표(머리줄 ~ 마지막 줄)의 바깥 테두리만 조금 진한 선.
    // 안쪽 선 색은 "양식 표 디자인은 없애지 말라"는 결정으로 양식 그대로(표 줄 옅은 회색, 팀 묶음 끝 진한 회색, 머리줄 아래 남색,
    // 사용일 칸 파랑). 팀 묶음 끝 선은 바깥 테두리와 색이 같아, 표 마지막 줄이 아닌 팀 끝 줄로 따로 본다.
    @Test
    @DisplayName("표마다 바깥 테두리는 조금 진한 선이고 안쪽은 양식 선 그대로다")
    void tableOutlineIsDarkerAndInnerLinesMatchTemplate() throws IOException {
        // given: 개발팀 둘(가온은 7/1 연차) 뒤에 QA 한 명: 개발팀 끝 줄이 표의 마지막 줄이 아니다
        Department devTeam = department(1L, "개발팀", null, 0);
        Department qa = department(2L, "QA", null, 1);
        Employee kaon = employee(1L, "가온", devTeam);
        Employee narae = employee(2L, "나래", devTeam);
        Employee qaMember = employee(3L, "큐에이", qa);
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of(
                new LeaveBalanceService.PeriodBalance(kaon, Y2024, balance(1L, "15", "1")),
                new LeaveBalanceService.PeriodBalance(narae, Y2024, balance(2L, "15", "0")),
                new LeaveBalanceService.PeriodBalance(qaMember, Y2024, balance(3L, "15", "0"))));
        givenHolidays();
        givenApproved(request(kaon, annual, LocalDate.of(2024, 7, 1), LocalDate.of(2024, 7, 1), "1", "1"));

        // when: 2024년 보고서
        XSSFWorkbook wb = workbook(service.exportUsage(2024));
        Sheet summary = wb.getSheetAt(0);
        Sheet personal = wb.getSheetAt(1);
        String darkLine = "FF7F8FA6";
        String lightLine = "FFD5DCE6";
        int lastDay = FIRST_DAY_COL + 24;

        // then: 요약 표 네 모서리(머리줄 위·왼쪽, 마지막 줄 아래·오른쪽)는 진한 선, 안쪽 칸은 옅은 선
        assertThat(borderColors(summary, HEADER_ROW, B)).as("왼쪽 위 칸").containsExactly(darkLine, "FF0E1D36", darkLine, lightLine);
        assertThat(borderColors(summary, FIRST_ROW, B)).as("왼쪽 변").element(2).isEqualTo(darkLine);
        assertThat(borderColors(summary, FIRST_ROW + 2, lastDay)).as("오른쪽 아래 칸").containsExactly(
                "FF9FB8DE", darkLine, "FF9FB8DE", darkLine);
        assertThat(borderColors(summary, FIRST_ROW, 3)).as("안쪽 칸").containsOnly(lightLine);
        // then: 안쪽 선: 개발팀 끝 줄(표 중간) 아래만 진한 회색, 머리줄 아래 남색, 사용일 칸 파랑
        assertThat(borderColors(summary, FIRST_ROW + 1, 3)).as("팀 묶음 끝 줄").containsExactly(
                lightLine, darkLine, lightLine, lightLine);
        assertThat(borderColors(summary, FIRST_ROW + 1, 2)).as("합친 팀 칸 아래").element(1).isEqualTo(darkLine);
        assertThat(borderColors(summary, HEADER_ROW, 3)).element(1).isEqualTo("FF0E1D36");
        assertThat(borderColors(summary, FIRST_ROW, FIRST_DAY_COL)).containsOnly("FF9FB8DE");
        // then: 아래 경조사 표(내역 없음)도 머리줄 위·마지막 줄 아래가 진한 선
        int condolence = titleRow(summary, LeaveReportService.CONDOLENCE_TITLE);
        assertThat(borderColors(summary, condolence + 1, B + 2)).element(0).isEqualTo(darkLine);
        assertThat(borderColors(summary, condolence + 2, B + 5)).element(1).isEqualTo(darkLine);
        assertThat(borderColors(summary, condolence + 2, B + 5)).element(3).isEqualTo(darkLine);
        // then: 직원 시트 연차 사용 내역 표(12~13행, B~K): 머리줄 위·마지막 줄 아래·K열 오른쪽이 진한 선
        assertThat(borderColors(personal, 11, B + 4)).element(0).isEqualTo(darkLine);
        assertThat(borderColors(personal, 12, B + 4)).element(1).isEqualTo(darkLine);
        assertThat(borderColors(personal, 12, B + 9)).element(3).isEqualTo(darkLine);
        // then: 기본 정보 표(5~6행)·요약 표(8~9행) 바깥도 진한 선
        assertThat(borderColors(personal, 4, B)).element(0).isEqualTo(darkLine);
        assertThat(borderColors(personal, 5, B + 9)).element(3).isEqualTo(darkLine);
        assertThat(borderColors(personal, 8, B + 8)).element(1).isEqualTo(darkLine);
    }

    // 부서를 체크하면 그 부서 소속만, 사용자를 체크하면 그 사람도. 하위 부서는 화면이 체크해 보낸다(여기서 펼치지 않음).
    @Test
    @DisplayName("고른 부서 소속과 고른 사용자만 합쳐서 출력하고 직원 시트도 그 사람만 만든다")
    void exportsOnlySelectedDepartmentsAndUsersWithTheirSheets() throws IOException {
        // given: 개발팀(1) 가온, 하위 부서(2) 나래, 다른팀(3) 다솜
        Department devTeam = department(1L, "개발팀", null, 0);
        Department subDept = department(2L, "하위", devTeam, 0);
        Department otherTeam = department(3L, "다른팀", null, 1);
        Employee kaon = employee(1L, "가온", devTeam);
        Employee narae = employee(2L, "나래", subDept);
        Employee dasom = employee(3L, "다솜", otherTeam);
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of(
                new LeaveBalanceService.PeriodBalance(kaon, Y2024, balance(1L, "15", "0")),
                new LeaveBalanceService.PeriodBalance(narae, Y2024, balance(2L, "15", "0")),
                new LeaveBalanceService.PeriodBalance(dasom, Y2024, balance(3L, "15", "0"))));
        givenHolidays();
        givenApproved();

        // when: 개발팀과 다솜을 골라 2024년 보고서
        XSSFWorkbook wb = workbook(service.exportUsage(2024, List.of(1L), List.of(3L)));

        // then: 가온·다솜 두 줄, 시트는 요약 + "가온_개발팀" + "다솜_다른팀"
        assertThat(summaryNames(wb.getSheetAt(0))).containsExactly("가온", "다솜");
        assertThat(wb.getNumberOfSheets()).isEqualTo(3);
        assertThat(wb.getSheetName(1)).isEqualTo("가온_개발팀");
        assertThat(wb.getSheetName(2)).isEqualTo("다솜_다른팀");
    }

    // 경조사·공가·병가는 연차에서 빼지 않아 사용일 칸에 없으므로 아래 표로 따로 보여 준다(양식).
    // 그 직원의 연차 기간 안에 시작한 승인 휴가만, 시작일 순. 섞이기 쉬운 경조사·공가는 표를 나눈다.
    @Test
    @DisplayName("요약 시트 아래에 경조사 공가 병가 사용 내역을 시작일 순으로 쓰고 없으면 내역 없음이다")
    void listsCondolenceOfficialSickUsageBelowSummaryByStartDate() throws IOException {
        // given: 가온의 생일 오전 반차(5/8)·본인 결혼(3/4~8)·작년 결혼(2023-12-29)·예비군(6/3)
        Department devTeam = department(1L, "개발팀", null, 0);
        Employee kaon = employee(1L, "가온", devTeam);
        givenPeriodBalance(kaon, balance(1L, "15", "0"));
        givenHolidays();
        LeaveRequest birthdayLeave = request(kaon, condolenceType, LocalDate.of(2024, 5, 8), LocalDate.of(2024, 5, 8), "0.5", "0");
        birthdayLeave.attachSpecialRule(9L, "생일", new BigDecimal("0.5"));
        birthdayLeave.markHalfDay(HalfDayPart.AM);
        LeaveRequest weddingLeave = request(kaon, condolenceType, LocalDate.of(2024, 3, 4), LocalDate.of(2024, 3, 8), "5", "0");
        weddingLeave.attachSpecialRule(1L, "본인 결혼", new BigDecimal("5"));
        LeaveRequest lastYearLeave = request(kaon, condolenceType, LocalDate.of(2023, 12, 29), LocalDate.of(2023, 12, 29), "1", "0");
        lastYearLeave.attachSpecialRule(1L, "자녀 결혼", BigDecimal.ONE);
        LeaveRequest reservistLeave = request(kaon, publicDuty, LocalDate.of(2024, 6, 3), LocalDate.of(2024, 6, 3), "1", "0");
        reservistLeave.attachSpecialRule(5L, "예비군", BigDecimal.ONE);
        givenApproved(birthdayLeave, weddingLeave, lastYearLeave, reservistLeave);

        // when: 2024년 보고서
        Sheet sheet = sheet(service.exportUsage(2024), 0);

        // then: 경조사 표는 결혼·생일 두 줄(작년 것 없음), 공가 표는 예비군, 병가 표는 내역 없음
        int condolence = titleRow(sheet, LeaveReportService.CONDOLENCE_TITLE);
        assertThat(cells(sheet.getRow(condolence + 1)).subList(B, B + 6))
                .containsExactly("번호", "팀", "이름", "사유", "사용 기간", "일수");
        assertThat(cells(sheet.getRow(condolence + 2)).subList(B, B + 6))
                .containsExactly("1.0", "개발팀", "가온", "본인 결혼", "2024-03-04 ~ 2024-03-08", "5.0");
        assertThat(cells(sheet.getRow(condolence + 3)).subList(B, B + 6))
                .containsExactly("2.0", "개발팀", "가온", "생일 · 오전 반차", "2024-05-08", "0.5");
        int official = titleRow(sheet, LeaveReportService.OFFICIAL_TITLE);
        assertThat(official).as("경조사 표 마지막 줄 뒤 두 줄을 띄움").isEqualTo(condolence + 6);
        assertThat(cell(sheet, official + 2, B + 3)).isEqualTo("예비군");
        int sick = titleRow(sheet, LeaveReportService.SICK_TITLE);
        assertThat(cells(sheet.getRow(sick + 2)).subList(B, B + 2)).containsExactly("-", LeaveReportService.NONE);
    }

    // 휴직은 요약 시트에서도 한눈에 보이도록 병가 표 아래에 같은 모양의 표로 모은다. 고르는 기준은 개인 시트 "휴직 내역"과
    // 같다(연차 기간과 하루라도 겹치는 승인 휴직, 기간 전에 시작해 이어지는 것 포함). 일수는 휴직 화면처럼 전체 기간의 달력일 수,
    // 휴직 사유는 개인 사정이라 넣지 않는다(휴직 결정 9).
    @Test
    @DisplayName("요약 시트 병가 표 아래에 휴직 사용 내역을 종류 기간 달력일 수로 시작일 순으로 쓰고 사유는 넣지 않는다")
    void listsAbsencesBelowSickTableOnSummarySheet() throws IOException {
        // given: 개발팀 가온(전해부터 이어진 육아휴직, 다음 기간의 약정 휴직), QA 나래(9월 약정 휴직), 2024년 기간
        Department devTeam = department(1L, "개발팀", null, 0);
        Department qa = department(2L, "QA", null, 1);
        Employee kaon = employee(1L, "가온", devTeam);
        Employee narae = employee(2L, "나래", qa);
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of(
                new LeaveBalanceService.PeriodBalance(kaon, Y2024, balance(1L, "15", "0")),
                new LeaveBalanceService.PeriodBalance(narae, Y2024, balance(2L, "15", "0"))));
        givenHolidays();
        givenApproved();
        AbsenceType childcare = new AbsenceType("육아휴직", AbsenceCategory.STATUTORY, true, null, null, false, 0);
        AbsenceType contractual = new AbsenceType("약정 휴직", AbsenceCategory.CONTRACTUAL, false, null, null, true, 1);
        when(absenceRepository.findApprovedBetween(any(), any())).thenReturn(List.of(
                absence(narae, contractual, LocalDate.of(2024, 9, 2), LocalDate.of(2024, 9, 30)),
                absence(kaon, childcare, LocalDate.of(2023, 10, 1), LocalDate.of(2024, 3, 31)),
                absence(kaon, contractual, LocalDate.of(2025, 2, 3), LocalDate.of(2025, 2, 28))));

        // when: 2024년 보고서
        Sheet sheet = sheet(service.exportUsage(2024), 0);

        // then: 병가 표(내역 없음) 뒤 두 줄을 띄우고 휴직 표, 머리줄은 사유 자리에 종류
        int sick = titleRow(sheet, LeaveReportService.SICK_TITLE);
        int absence = titleRow(sheet, LeaveReportService.SUMMARY_ABSENCE_TITLE);
        assertThat(absence).as("병가 표 마지막 줄 뒤 두 줄을 띄움").isEqualTo(sick + 5);
        assertThat(cells(sheet.getRow(absence + 1)).subList(B, B + 6))
                .containsExactly("번호", "팀", "이름", "종류", "휴직 기간", "일수");
        // then: 시작일 순 두 줄(다음 기간 휴직 없음), 일수는 달력일 수(2023-10-01~2024-03-31 = 183일, 9월 2~30일 = 29일)
        assertThat(cells(sheet.getRow(absence + 2)).subList(B, B + 6))
                .containsExactly("1.0", "개발팀", "가온", "육아휴직", "2023-10-01 ~ 2024-03-31", "183.0");
        assertThat(cells(sheet.getRow(absence + 3)).subList(B, B + 6))
                .containsExactly("2.0", "QA", "나래", "약정 휴직", "2024-09-02 ~ 2024-09-30", "29.0");
        assertThat(sheet.getRow(absence + 4)).as("세 번째 줄 없음").isNull();
        // then: 휴직 사유("사유")는 어느 칸에도 없다
        assertThat(cells(sheet.getRow(absence + 2))).doesNotContain("사유");
        assertThat(cells(sheet.getRow(absence + 3))).doesNotContain("사유");
    }

    // 휴직이 없으면 다른 세 표처럼 "-" · "내역 없음" 한 줄이고, 표 바깥 테두리(진한 선)·칸 테두리(가는 선)도 같은 모양이다.
    @Test
    @DisplayName("요약 시트 휴직 사용 내역은 휴직이 없으면 내역 없음 한 줄이고 다른 표와 같은 테두리다")
    void summaryAbsenceTableShowsNoneRowWithSameBorders() throws IOException {
        // given: 휴직도 휴가도 없는 가온 한 명
        Department devTeam = department(1L, "개발팀", null, 0);
        Employee kaon = employee(1L, "가온", devTeam);
        givenPeriodBalance(kaon, balance(1L, "15", "0"));
        givenHolidays();
        givenApproved();

        // when: 2024년 보고서
        Sheet sheet = sheet(service.exportUsage(2024), 0);
        String darkLine = "FF7F8FA6";

        // then: 머리줄 아래 "-" · "내역 없음" 한 줄, 그 아래 줄 없음
        int absence = titleRow(sheet, LeaveReportService.SUMMARY_ABSENCE_TITLE);
        assertThat(cells(sheet.getRow(absence + 2)).subList(B, B + 6))
                .containsExactly("-", LeaveReportService.NONE, "", "", "", "");
        assertThat(sheet.getRow(absence + 3)).isNull();
        // then: 칸마다 가는 선, 머리줄 위·마지막 줄 아래·오른쪽 끝은 진한 바깥 테두리
        for (int[] at : new int[][] {{absence + 1, B}, {absence + 1, B + 5}, {absence + 2, B + 1}, {absence + 2, B + 5}}) {
            assertThat(borders(sheet, at[0], at[1])).as("휴직 표 %s", java.util.Arrays.toString(at))
                    .containsOnly(BorderStyle.THIN);
        }
        assertThat(borderColors(sheet, absence + 1, B + 2)).element(0).isEqualTo(darkLine);
        assertThat(borderColors(sheet, absence + 2, B + 5)).element(1).isEqualTo(darkLine);
        assertThat(borderColors(sheet, absence + 2, B + 5)).element(3).isEqualTo(darkLine);
    }

    // 개인 시트 위쪽은 양식의 기본 정보·요약 칸 그대로. 부서는 회사(최상위)를 뺀 경로, 다음 기산일은 기간 끝 다음 날.
    @Test
    @DisplayName("개인 시트는 기본 정보와 요약 수식을 양식 자리에 쓴다")
    void personalSheetWritesBasicInfoAndSummaryFormulas() throws IOException {
        // given: MLsoft > 연구소 > 개발팀, 직급 선임, 2020-03-02 입사, 부여 16·사용 1.5, 병가 2일
        Department rootDept = department(1L, "MLsoft", null, 0);
        Department lab = department(2L, "연구소", rootDept, 0);
        Department devTeam = department(3L, "개발팀", lab, 0);
        Employee choHyeonu = employee(1L, "조현우", devTeam);
        ReflectionTestUtils.setField(choHyeonu, "hireDate", LocalDate.of(2020, 3, 2));
        choHyeonu.assignPosition(new Position("선임", 0));
        LeavePeriodCalculator.Period period =
                new LeavePeriodCalculator.Period(2024, LocalDate.of(2024, 3, 2), LocalDate.of(2025, 3, 1));
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of(
                new LeaveBalanceService.PeriodBalance(choHyeonu, period, balance(1L, "16", "1.5"))));
        givenHolidays();
        givenApproved(request(choHyeonu, annual, LocalDate.of(2024, 4, 1), LocalDate.of(2024, 4, 1), "1", "1"),
                request(choHyeonu, halfDay, LocalDate.of(2024, 4, 2), LocalDate.of(2024, 4, 2), "0.5", "0.5"),
                request(choHyeonu, sickLeave, LocalDate.of(2024, 9, 10), LocalDate.of(2024, 9, 11), "2", "0"));

        // when: 2024년 보고서
        XSSFWorkbook wb = workbook(service.exportUsage(2024));
        Sheet sheet = wb.getSheetAt(1);

        // then: 시트 이름·제목, 기본 정보 줄(근속은 기준일 2024-12-31 까지)
        assertThat(sheet.getSheetName()).isEqualTo("조현우_개발팀");
        assertThat(cell(sheet, 1, B)).isEqualTo(LeaveReportService.PERSONAL_TITLE);
        assertThat(cells(sheet.getRow(4)).subList(B, B + 10)).containsExactly(
                "이름", "부서", "직급", "입사일", "근속", "기간 시작", "기간 종료", "다음 기산일", "부여 기준", "구분");
        assertThat(cells(sheet.getRow(5)).subList(B, B + 10)).containsExactly(
                "조현우", "연구소 > 개발팀", "선임", "2020-03-02", "4년 9개월", "2024-03-02", "2025-03-01", "2025-03-02",
                "입사일 기준", "4년차 정기 부여");
        // then: 요약 줄: 연차 16, 추가일 빈칸, 전체 16, 사용 1.5, 잔여 14.5, 사용률 1.5/16, 경조사 0, 공가 0, 병가 2
        assertThat(cells(sheet.getRow(8)).subList(B, B + 9)).containsExactly(
                "16.0", "", "16.0", "1.5", "14.5", "0.09375", "0.0", "0.0", "2.0");
        assertThat(sheet.getRow(8).getCell(B + 3).getCellFormula()).isEqualTo("SUM(G13:G14)");
    }

    // 개인 시트 연차 사용 내역은 날마다 한 줄. 반차·시간차는 날짜 서식에 표시를 붙이고, 기준일 뒤(예정)는 파란 굵게.
    // 시간구분(2026-10-28 사용자 결정)은 구분 바로 옆: 반차는 오전·오후, 시간차는 신청한 시각.
    @Test
    @DisplayName("개인 시트 연차 사용 내역은 날마다 요일 구분 시간구분 차감일수 신청일 승인일 사유를 쓰고 예정은 파란 글씨다")
    void personalSheetUsageRowsHaveDayDetailsAndFutureInBlue() throws IOException {
        // given: 올해 기간, 어제 오전 반차(사유 병원), 내일 10시부터 시간차 3시간
        Employee kimHaneul = employee(1L, "김하늘", null);
        LeavePeriodCalculator.Period period = new LeavePeriodCalculator.Period(TODAY.getYear(),
                TODAY.minusMonths(6), TODAY.plusMonths(6));
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of(
                new LeaveBalanceService.PeriodBalance(kimHaneul, period, balance(1L, "15", "0.875"))));
        givenHolidays();
        LeaveRequest yesterdayLeave = new LeaveRequest(kimHaneul, halfDay, TODAY.minusDays(1), TODAY.minusDays(1), new BigDecimal("0.5"),
                new BigDecimal("0.5"), TODAY.getYear(), "병원");
        yesterdayLeave.markHalfDay(HalfDayPart.AM);
        ReflectionTestUtils.setField(yesterdayLeave, "createdAt", Instant.parse("2024-01-01T01:00:00Z"));
        yesterdayLeave.approve(null, Instant.parse("2024-01-02T01:00:00Z"));
        LeaveRequest tomorrowLeave = request(kimHaneul, hourly, TODAY.plusDays(1), TODAY.plusDays(1), "0.375", "0.375");
        tomorrowLeave.markTime(LocalTime.of(10, 0), LocalTime.of(13, 0));
        givenApproved(yesterdayLeave, tomorrowLeave);

        // when: 올해 보고서
        Sheet sheet = sheet(service.exportUsage(TODAY.getYear()), 1);

        // then: 제목 "(2건)", 머리줄, 두 줄(사용일은 날짜 값에 "(반차)"·"(3h)"를 붙인 서식)
        assertThat(cell(sheet, 10, B)).isEqualTo("연차 사용 내역  (2건)");
        assertThat(cells(sheet.getRow(11)).subList(B, B + 9))
                .containsExactly("No", "사용일", "요일", "구분", "시간구분", "차감일수", "신청일", "승인일", "사유");
        assertThat(sheet.getRow(12).getCell(B + 1).getLocalDateTimeCellValue().toLocalDate())
                .isEqualTo(TODAY.minusDays(1));
        assertThat(cells(sheet.getRow(12)).subList(B + 2, B + 9)).containsExactly(
                dayOfWeek(TODAY.minusDays(1)), "반차", "오전", "0.5", "2024-01-01", "2024-01-02", "병원");
        assertThat(cells(sheet.getRow(13)).subList(B + 2, B + 6))
                .containsExactly(dayOfWeek(TODAY.plusDays(1)), "시간차", "10:00 ~ 13:00", "0.375");
        assertThat(sheet.getRow(12).getCell(B + 1).getCellStyle().getDataFormatString()).isEqualTo("yyyy\\-mm\\-dd\"(반차)\"");
        assertThat(sheet.getRow(13).getCell(B + 1).getCellStyle().getDataFormatString()).isEqualTo("yyyy\\-mm\\-dd\"(3h)\"");
        // then: 어제는 보통 글씨, 내일(예정)은 파란 굵은 글씨
        assertThat(font(sheet, 12, B + 1).getBold()).isFalse();
        assertThat(font(sheet, 13, B + 1).getBold()).isTrue();
        assertThat(font(sheet, 13, B + 1).getXSSFColor().getARGBHex()).isEqualTo("FF1F5FD6");
        // then: 시간구분 열은 시각 범위가 잘리지 않게 양식 너비 11 의 1.5배
        assertThat(sheet.getColumnWidth(B + 4)).isEqualTo((int) Math.round(16.5 * 256));
        // then: 사유는 J~K 를 합친다(시간구분 칸만큼 한 칸 줄어 표 너비는 그대로)
        assertThat(sheet.getMergedRegions()).contains(new CellRangeAddress(12, 12, B + 8, B + 9));
    }

    // 신청 창의 사유 칸은 여러 줄 입력이지만, 엑셀 사유 칸은 한 줄 높이 표다. 사용자 결정(2026-11-27, 재점검 F-L2):
    // 줄바꿈은 공백 하나로 바꿔 한 줄로 이어 붙인다(줄바꿈 서식을 켜지 않음).
    @Test
    @DisplayName("여러 줄로 쓴 휴가 사유는 엑셀에서 줄바꿈을 공백으로 바꿔 한 줄로 쓴다")
    void multiLineReasonBecomesOneLine() {
        // when & then: 줄바꿈(LF·CRLF, 빈 줄과 줄 끝 공백 포함)은 공백 하나, 앞뒤 공백은 지우고, 비면 "-"
        assertThat(LeaveReportService.oneLine("병원 진료\n오후 출근")).isEqualTo("병원 진료 오후 출근");
        assertThat(LeaveReportService.oneLine(" 가족 행사  \r\n\r\n  지방 이동 ")).isEqualTo("가족 행사 지방 이동");
        assertThat(LeaveReportService.oneLine("\n \n")).isEqualTo("-");
        assertThat(LeaveReportService.oneLine(null)).isEqualTo("-");
    }

    // 위 테스트는 한 줄로 바꾸는 규칙만 본다. 엑셀을 만들 때 사유 칸이 이 처리를 거치지 않으면 줄바꿈이 그대로 들어가므로,
    // 실제 보고서의 개인 시트 사유 칸으로 연결을 확인한다.
    @Test
    @DisplayName("보고서 개인 시트의 사유 칸에는 여러 줄 사유가 한 줄로 들어간다")
    void personalSheetReasonCellIsOneLine() throws IOException {
        // given: 올해 기간, 어제 오전 반차(사유 두 줄)
        Employee kimHaneul = employee(1L, "김하늘", null);
        LeavePeriodCalculator.Period period = new LeavePeriodCalculator.Period(TODAY.getYear(),
                TODAY.minusMonths(6), TODAY.plusMonths(6));
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of(
                new LeaveBalanceService.PeriodBalance(kimHaneul, period, balance(1L, "15", "0.5"))));
        givenHolidays();
        LeaveRequest leave = new LeaveRequest(kimHaneul, halfDay, TODAY.minusDays(1), TODAY.minusDays(1),
                new BigDecimal("0.5"), new BigDecimal("0.5"), TODAY.getYear(), "병원 진료\n오후 출근");
        leave.markHalfDay(HalfDayPart.AM);
        leave.approve(null, Instant.parse("2024-01-02T01:00:00Z"));
        givenApproved(leave);

        // when: 올해 보고서
        Sheet sheet = sheet(service.exportUsage(TODAY.getYear()), 1);

        // then: 연차 사용 내역 첫 줄의 사유는 줄바꿈 없이 공백 하나로 이어진다
        assertThat(cell(sheet, 12, B + 8)).isEqualTo("병원 진료 오후 출근");
    }

    // 2026-10-28 사용자 요청: 연차 사용 내역 "구분"은 연차·반차·시간차 셋만 쓴다. 예전에는 "종일", "오전반차",
    // "시간차(3h)"였다. 시간 수는 옆 사용일·차감일수 칸에 있고, 오전·오후·시각은 "시간구분" 칸에 따로 쓴다.
    @Test
    @DisplayName("연차 사용 내역 구분은 연차 반차 시간차 셋뿐이다")
    void usageKindIsOnlyAnnualHalfOrHourly() {
        // given: 같은 날의 종일·반차·시간차(3시간) 사용일
        LocalDate day = LocalDate.of(2026, 8, 20);

        // when & then: 오전·오후와 시간 수 없이 세 가지 이름만
        assertThat(new LeaveReportService.UsedDay(day, DayPortion.FULL, 0, BigDecimal.ONE, null).kind()).isEqualTo("연차");
        assertThat(new LeaveReportService.UsedDay(day, DayPortion.HALF, 0, new BigDecimal("0.5"), null).kind())
                .isEqualTo("반차");
        assertThat(new LeaveReportService.UsedDay(day, DayPortion.HOURLY, 3, new BigDecimal("0.375"), null).kind())
                .isEqualTo("시간차");
    }

    // 2026-10-28 사용자 결정 "시간구분": 종일 / 오전 / 오후 / "12:00 ~ 13:00". 시각을 저장하기 전(V21 전)의 시간차와
    // 오전·오후를 알 수 없는 반차도 빈칸이나 오류 없이 무언가 보여야 한다.
    @Test
    @DisplayName("연차 사용 내역 시간구분은 종일 오전 오후 시간차 시각이고 시각이 없으면 시간 수다")
    void usageTimeSlotIsFullAmPmOrTimeRangeElseHours() {
        // given: 종일 연차, 오후 반차 종류, 12시~13시 시간차, 시각 없는 예전 시간차 2시간, 오전·오후 없는 반차
        Employee kimHaneul = employee(1L, "김하늘", null);
        LocalDate day = LocalDate.of(2026, 8, 20);
        LeaveType afternoonHalf = type("HALF_PM", DayPortion.HALF, "0.5", AnnualDeductionMode.DEDUCT);
        LeaveRequest lunchLeave = request(kimHaneul, hourly, day, day, "0.125", "0.125");
        lunchLeave.markTime(LocalTime.of(12, 0), LocalTime.of(13, 0));
        LeaveRequest legacyLeave = request(kimHaneul, hourly, day, day, "0.25", "0.25");
        LeaveRequest unknownTimeLeave = request(kimHaneul, annual, day, day, "0.5", "0.5");

        // when & then: 종일, 오후, 시각 범위, "2시간", "-"
        assertThat(new LeaveReportService.UsedDay(day, DayPortion.FULL, 0, BigDecimal.ONE,
                request(kimHaneul, annual, day, day, "1", "1")).timeKind()).isEqualTo("종일");
        assertThat(new LeaveReportService.UsedDay(day, DayPortion.HALF, 0, new BigDecimal("0.5"),
                request(kimHaneul, afternoonHalf, day, day, "0.5", "0.5")).timeKind()).isEqualTo("오후");
        assertThat(new LeaveReportService.UsedDay(day, DayPortion.HOURLY, 1, new BigDecimal("0.125"), lunchLeave).timeKind())
                .isEqualTo("12:00 ~ 13:00");
        assertThat(new LeaveReportService.UsedDay(day, DayPortion.HOURLY, 2, new BigDecimal("0.25"), legacyLeave).timeKind())
                .isEqualTo("2시간");
        assertThat(new LeaveReportService.UsedDay(day, DayPortion.HALF, 0, new BigDecimal("0.5"), unknownTimeLeave).timeKind())
                .isEqualTo("-");
    }

    // 양식의 "구분": 기간 시작일에 근속 1년이 안 되면 월 단위로 생기는 연차, 아니면 근속 연차의 정기 부여.
    @Test
    @DisplayName("구분은 기간 시작일의 근속으로 1년 미만이면 월 단위 발생 아니면 N년차 정기 부여다")
    void grantKindIsMonthlyUnderOneYearElseNthYearGrant() {
        // given: 2024-03-02 ~ 2025-03-01 기간
        LeavePeriodCalculator.Period period =
                new LeavePeriodCalculator.Period(2024, LocalDate.of(2024, 3, 2), LocalDate.of(2025, 3, 1));

        // when & then: 2024-03-02 입사는 1년 미만, 2023-03-02 입사는 1년차, 2013-03-02 입사는 11년차, 입사일 없음은 "-"
        assertThat(LeaveReportService.grantKind(LocalDate.of(2024, 3, 2), period)).isEqualTo("1년 미만 · 월 단위 발생");
        assertThat(LeaveReportService.grantKind(LocalDate.of(2023, 3, 2), period)).isEqualTo("1년차 정기 부여");
        assertThat(LeaveReportService.grantKind(LocalDate.of(2013, 3, 2), period)).isEqualTo("11년차 정기 부여");
        assertThat(LeaveReportService.grantKind(null, period)).isEqualTo("-");
        assertThat(LeaveReportService.tenure(LocalDate.of(2015, 3, 2), LocalDate.of(2026, 10, 23))).isEqualTo("11년 7개월");
    }

    // 시트 이름은 31자까지이고 []:*?/\ 를 못 쓰며 겹치면 파일이 만들어지지 않는다(대소문자도 같게 본다).
    @Test
    @DisplayName("직원 시트 이름은 못 쓰는 글자를 바꾸고 겹치면 번호를 붙인다")
    void sheetNameReplacesInvalidCharsAndNumbersDuplicates() {
        // given: 같은 팀의 동명이인, 이름에 못 쓰는 글자
        Department devTeam = department(1L, "개발/팀", null, 0);
        Set<String> used = new HashSet<>(Set.of("2024"));

        // when: 세 사람의 시트 이름
        String a = LeaveReportService.uniqueSheetName(employee(1L, "김민수", devTeam), used);
        String b = LeaveReportService.uniqueSheetName(employee(2L, "김민수", devTeam), used);
        String c = LeaveReportService.uniqueSheetName(employee(3L, "A:B", null), used);

        // then: "/"·":" 는 "_", 두 번째 동명이인은 (2)
        assertThat(a).isEqualTo("김민수_개발_팀");
        assertThat(b).isEqualTo("김민수_개발_팀(2)");
        assertThat(c).isEqualTo("A_B_부서 없음");
    }

    // 2026-11-03 ZAP Z1: 이름에 "\r\n" 이 저장된 직원이 한 명이라도 있으면 시트 인쇄 영역을 만들다 파일 전체가 500 이었다.
    // 입력 검사(@SingleLine)가 생기기 전에 들어간 옛 값도 있으므로 리포트 쪽에서도 지워야 한다. DB 값은 바꾸지 않는다.
    @Test
    @DisplayName("이름이나 부서명에 줄바꿈 탭이 든 직원이 있어도 리포트 엑셀이 만들어진다")
    void buildsReportEvenWithNewlinesOrTabsInNames() throws IOException {
        // given: 이름에 CR·LF·NULL, 부서명에 탭이 이미 저장된 직원
        Department devTeam = department(1L, "개발\t팀", null, 0);
        Employee kimHaneul = employee(1L, "김\r\n\u0000하늘", devTeam);
        givenPeriodBalance(kimHaneul, balance(1L, "15", "0"));
        givenHolidays();
        givenApproved();

        // when: 2024년 보고서
        XSSFWorkbook wb = workbook(service.exportUsage(2024));

        // then: 직원 시트가 제어 문자를 뺀 이름으로 만들어진다
        assertThat(wb.getNumberOfSheets()).isEqualTo(2);
        assertThat(wb.getSheetAt(1).getSheetName()).isEqualTo("김하늘_개발팀");
        // then: 저장된 이름 자체는 그대로다(리포트는 읽기만 한다)
        assertThat(kimHaneul.getName()).isEqualTo("김\r\n\u0000하늘");
    }

    // 제어 문자는 CR·LF·탭만이 아니다. NULL(0x00)·DEL(0x7F)·C1 제어 문자(0x85 등)도 시트 이름에 남으면 안 된다.
    // 반대로 보이는 역슬래시는 엑셀이 못 쓰는 글자라 "_" 로 바뀌는 것이지 지워지는 것이 아니다.
    @Test
    @DisplayName("직원 시트 이름에서 보이지 않는 제어 문자는 모두 지운다")
    void sheetNameStripsInvisibleControlChars() {
        // given: NULL·DEL·C1(NEL) 이 든 이름, 보이는 "\t" 두 글자가 든 이름
        Set<String> used = new HashSet<>();

        // when: 두 사람의 시트 이름
        String a = LeaveReportService.uniqueSheetName(employee(1L, "가\u0000나\u007F다\u0085라", null), used);
        String b = LeaveReportService.uniqueSheetName(employee(2L, "마\\t바", null), used);

        // then: 제어 문자는 사라지고, 보이는 역슬래시는 "_" 로 바뀐다
        assertThat(a).isEqualTo("가나다라_부서 없음");
        assertThat(b).isEqualTo("마_t바_부서 없음");
    }

    // 양식은 25칸이지만 장기 사용자가 있으면 26번째 날부터 잘리면 안 된다. 번호·수식 범위도 함께 늘어야 한다.
    @Test
    @DisplayName("사용일이 25일보다 많으면 칸을 그만큼 늘린다")
    void widensUsageColumnsBeyond25Days() throws IOException {
        // given: 1월 1일 ~ 2월 9일 연차(근무일 30일)
        Employee choYuna = employee(1L, "최유나", null);
        givenPeriodBalance(choYuna, balance(1L, "30", "30"));
        givenHolidays();
        givenApproved(request(choYuna, annual, LocalDate.of(2024, 1, 1), LocalDate.of(2024, 2, 9), "30", "30"));

        // when: 2024년 보고서
        Sheet sheet = sheet(service.exportUsage(2024), 0);

        // then: 30번째 칸까지 번호·날짜(2/9)가 있고 사용 30
        assertThat(cell(sheet, HEADER_ROW, FIRST_DAY_COL + 29)).isEqualTo("30.0");
        assertThat(cell(sheet, FIRST_ROW, FIRST_DAY_COL + 29)).isEqualTo("2024-02-09");
        assertThat(cell(sheet, FIRST_ROW, USED_COL)).isEqualTo("30.0");
    }

    // 양식의 조건부 서식(반차 주황·시간차 보라·예정 파랑, 신입 이름 분홍, 남은 연차 음수 빨강)이 빠지면 한눈에 안 보인다.
    @Test
    @DisplayName("요약 시트에 양식의 조건부 서식 세 묶음을 넣는다")
    void summarySheetHasThreeConditionalFormattingGroups() throws IOException {
        // given: 직원 한 명
        givenPeriodBalance(employee(1L, "김하늘", null), balance(1L, "15", "0"));
        givenHolidays();
        givenApproved();

        // when: 2024년 보고서
        Sheet sheet = sheet(service.exportUsage(2024), 0);

        // then: 사용일(규칙 3개, 기준일 2024-12-31), 이름, 남은 연차
        var cf = sheet.getSheetConditionalFormatting();
        assertThat(cf.getNumConditionalFormattings()).isEqualTo(3);
        assertThat(cf.getConditionalFormattingAt(0).getNumberOfRules()).isEqualTo(3);
        assertThat(cf.getConditionalFormattingAt(0).getRule(2).getFormula1()).contains("DATE(2024,12,31)");
        assertThat(cf.getConditionalFormattingAt(1).getRule(0).getFormula1()).isEqualTo("$E7>EDATE(DATE(2024,12,31),-12)");
        assertThat(cf.getConditionalFormattingAt(2).getRule(0).getFormula1()).isEqualTo("$K7<0");
    }

    // 2026-10-27 사용자 요청: 색만 칠해 두면 뜻을 모른다. 요약 시트 아래에 색마다 견본 칸과 설명을 단다.
    // 견본 색이 조건부 서식 색과 다르면 안내가 틀리므로 같은 값인지도 본다.
    @Test
    @DisplayName("요약 시트 아래에 색마다 견본과 설명을 단다")
    void summarySheetHasColorLegendBelow() throws IOException {
        // given: 직원 한 명
        givenPeriodBalance(employee(1L, "김하늘", null), balance(1L, "15", "0"));
        givenHolidays();
        givenApproved();

        // when: 2024년 보고서
        Sheet sheet = sheet(service.exportUsage(2024), 0);

        // then: "* 색 안내" 줄 아래 다섯 줄, C열 견본 글자와 D열 설명
        int top = titleRow(sheet, LeaveReportService.COLOR_GUIDE_TITLE);
        assertThat(top).isGreaterThan(FIRST_ROW);
        for (int i = 0; i < LeaveReportService.COLOR_GUIDE.length; i++) {
            assertThat(cell(sheet, top + 1 + i, B + 1)).isEqualTo(LeaveReportService.COLOR_GUIDE[i][0]);
            assertThat(cell(sheet, top + 1 + i, B + 2)).isEqualTo(LeaveReportService.COLOR_GUIDE[i][1]);
        }
        // then: 견본 색은 조건부 서식과 같다(이름 연빨강·반차 주황·시간차 보라 바탕, 예정 파랑·음수 빨강 굵은 글씨)
        assertThat(fillColor(sheet, top + 1, B + 1)).isEqualTo("FFF8DADA");
        assertThat(fillColor(sheet, top + 2, B + 1)).isEqualTo("FFFFF4E5");
        assertThat(fillColor(sheet, top + 3, B + 1)).isEqualTo("FFE6D5F7");
        assertThat(font(sheet, top + 4, B + 1).getXSSFColor().getARGBHex()).isEqualTo("FF1F5FD6");
        assertThat(font(sheet, top + 4, B + 1).getBold()).isTrue();
        assertThat(font(sheet, top + 5, B + 1).getXSSFColor().getARGBHex()).isEqualTo("FFC62828");
        // then: 예정 설명은 "승인됐지만 아직 쓰지 않음"과 "이미 들어가 있음"을 말한다
        assertThat(LeaveReportService.COLOR_GUIDE[3][1]).contains("승인됐지만 아직 쓰지 않은").contains("이미 들어가 있습니다");
        // then: 아래 경조사 표는 색 안내 뒤에 온다
        assertThat(titleRow(sheet, LeaveReportService.CONDOLENCE_TITLE)).isGreaterThan(top + 5);
    }

    // 팀장은 아무것도 고르지 않으면 맡은 팀 전체다. 범위 밖 직원은 요약·직원 시트·아래 표 어디에도 나오면 안 된다.
    @Test
    @DisplayName("팀장 범위면 아무것도 고르지 않아도 맡은 팀 사람만 나온다")
    void teamLeadScopeShowsOnlyLedTeamsWithoutSelection() throws IOException {
        // given: 개발팀(1) 가온과 범위 밖 다른팀. 범위는 개발팀·가온
        Department devTeam = department(1L, "개발팀", null, 0);
        Employee kaon = employee(1L, "가온", devTeam);
        Employee otherTeam = employee(2L, "다른팀", null);
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of(
                new LeaveBalanceService.PeriodBalance(kaon, Y2024, balance(1L, "15", "0")),
                new LeaveBalanceService.PeriodBalance(otherTeam, Y2024, balance(2L, "15", "0"))));
        givenHolidays();
        givenApproved();

        // when: 고른 것 없이 팀장 범위로 2024년 보고서
        XSSFWorkbook wb = workbook(service.exportUsage(2024, List.of(), List.of(), new ReportScope(Set.of(1L), Set.of(1L))));

        // then: 요약에 가온만, 직원 시트도 가온 하나
        assertThat(summaryNames(wb.getSheetAt(0))).containsExactly("가온");
        assertThat(wb.getNumberOfSheets()).isEqualTo(2);
    }

    // 범위 밖 id 를 조용히 빼면, 고른 것이 모두 빠졌을 때 "아무것도 고르지 않음"이 되어 범위 전체가 나간다. 그래서 막는다.
    @Test
    @DisplayName("팀장이 범위 밖 부서나 사용자를 고르면 엑셀을 만들지 않고 403")
    void teamLeadSelectingOutOfScopeGets403WithoutExcel() {
        // given: 범위는 개발팀(1)·가온(1)
        ReportScope scope = new ReportScope(Set.of(1L), Set.of(1L));

        // when & then: 범위 밖 부서 3, 범위 밖 사용자 2 는 각각 FORBIDDEN 과 안내 문구
        assertThatThrownBy(() -> service.exportUsage(2024, List.of(3L), List.of(), scope))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN);
                    assertThat(ex.getMessage()).isEqualTo(LeaveReportService.OUT_OF_SCOPE);
                });
        assertThatThrownBy(() -> service.exportUsage(2024, List.of(1L), List.of(2L), scope))
                .isInstanceOf(BusinessException.class);
        // then: 엑셀 재료(잔액)를 읽지도 않았다
        verify(balanceService, never()).balancesAsOf(any(), anyBoolean(), anyBoolean());
    }

    // 휴직은 길어서 연차 기간 전에 시작해 이어지기도 한다. 시작일로만 고르면 기간 내내 휴직인 사람이 "내역 없음"이 되므로
    // 기간과 하루라도 겹치면 넣는다. 연차 계산 칸은 신청 때 종류 값(출근 인정 / 비율 차감)이다(휴직 결정 8·9).
    @Test
    @DisplayName("개인 시트 휴직 내역은 기간과 겹치는 휴직을 시작일 순으로 쓰고 기간 밖 휴직은 뺀다")
    void personalSheetListsAbsencesOverlappingPeriod() throws IOException {
        // given: 2024년 기간, 전해부터 이어진 육아휴직(출근 인정), 9월 약정 휴직(비율 차감), 다음 기간의 휴직
        Department devTeam = department(1L, "개발팀", null, 0);
        Employee kaon = employee(1L, "가온", devTeam);
        givenPeriodBalance(kaon, balance(1L, "15", "0"));
        givenHolidays();
        givenApproved();
        AbsenceType childcare = new AbsenceType("육아휴직", AbsenceCategory.STATUTORY, true, null, null, false, 0);
        AbsenceType contractual = new AbsenceType("약정 휴직", AbsenceCategory.CONTRACTUAL, false, null, null, true, 1);
        when(absenceRepository.findApprovedBetween(any(), any())).thenReturn(List.of(
                absence(kaon, contractual, LocalDate.of(2024, 9, 2), LocalDate.of(2024, 9, 30)),
                absence(kaon, childcare, LocalDate.of(2023, 10, 1), LocalDate.of(2024, 3, 31)),
                absence(kaon, contractual, LocalDate.of(2025, 2, 3), LocalDate.of(2025, 2, 28))));

        // when: 2024년 보고서
        Sheet sheet = sheet(service.exportUsage(2024), 1);

        // then: 병가 표 아래 휴직 내역 2건, 시작일 순, 승인일은 등록한 날
        int sick = titleRow(sheet, "병가 사용 내역  (0건 · 0일)");
        int absence = titleRow(sheet, "휴직 내역  (2건)");
        assertThat(absence).isGreaterThan(sick);
        assertThat(cells(sheet.getRow(absence + 1)).subList(B, B + 8))
                .containsExactly("No", "휴직 기간", "", "종류", "", "연차 계산", "신청일", "승인일");
        assertThat(cells(sheet.getRow(absence + 2)))
                .containsSubsequence("1.0", "2023-10-01 ~ 2024-03-31", "육아휴직", "출근 인정", "2023-09-19");
        assertThat(cells(sheet.getRow(absence + 3)))
                .containsSubsequence("2.0", "2024-09-02 ~ 2024-09-30", "약정 휴직", "비율 차감", "2024-08-21");
        // then: 기간 밖 휴직 줄은 없고 그 아래는 안내 줄
        assertThat(columnBTexts(sheet)).doesNotContain("3.0");
    }

    // --- helpers ---

    /** 인사관리자가 시작 열이틀 전에 직접 등록한(바로 승인) 휴직. */
    private static LeaveOfAbsence absence(Employee e, AbsenceType type, LocalDate start, LocalDate end) {
        Instant registered = start.minusDays(12).atStartOfDay(java.time.ZoneId.of("Asia/Seoul")).plusHours(9).toInstant();
        return LeaveOfAbsence.register(e, type, start, end, "사유", null, registered);
    }

    /** 보고 대상을 이 직원 한 명(2024년 1~12월 기간, 주어진 잔액)으로 둔다. */
    private void givenPeriodBalance(Employee e, LeaveBalance b) {
        when(balanceService.balancesAsOf(any(), eq(false), eq(false)))
                .thenReturn(List.of(new LeaveBalanceService.PeriodBalance(e, Y2024, b)));
    }

    /** 조회 기간의 공휴일을 주어진 날들로 둔다(없으면 공휴일 없음). */
    private void givenHolidays(LocalDate... dates) {
        when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any()))
                .thenReturn(java.util.Arrays.stream(dates).map(d -> new Holiday(d, "공휴일")).toList());
    }

    /** 조회 기간의 승인된 휴가를 주어진 것들로 둔다. */
    private void givenApproved(LeaveRequest... requests) {
        when(requestRepository.findApprovedBetween(any(), any())).thenReturn(List.of(requests));
    }

    /** 휴가 종류: 단위(종일·반차·시간차), 하루 차감 일수, 연차 차감 방식. */
    private static LeaveType type(String code, DayPortion portion, String deduct, AnnualDeductionMode mode) {
        return new LeaveType(code, code, new BigDecimal(deduct), true, portion, mode, "#000000", 0);
    }

    /** 승인된 휴가 신청(일수·차감 일수는 글자로 받는다). */
    private static LeaveRequest request(Employee e, LeaveType type, LocalDate start, LocalDate end,
                                        String days, String deducted) {
        LeaveRequest r = new LeaveRequest(e, type, start, end, new BigDecimal(days), new BigDecimal(deducted),
                start.getYear(), null);
        r.approve(null, Instant.now());
        return r;
    }

    /** 입사일 없는 직원(필요하면 테스트에서 넣는다). */
    private static Employee employee(Long id, String name, Department department) {
        Employee e = Employee.builder().email(name + "@company.com").passwordHash("h").name(name)
                .department(department).build();
        ReflectionTestUtils.setField(e, "id", id);
        return e;
    }

    /** 상위 부서·정렬 순서를 가진 부서. */
    private static Department department(Long id, String name, Department parent, int sortOrder) {
        Department d = new Department(name, parent, sortOrder);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    /** 2024년 잔액 행: 부여·사용 일수. */
    private static LeaveBalance balance(Long employeeId, String granted, String used) {
        LeaveBalance b = new LeaveBalance(employeeId, 2024);
        b.setGranted(new BigDecimal(granted));
        b.addUsed(new BigDecimal(used));
        return b;
    }

    /** 메모리의 엑셀이라 닫지 않고 읽는다(닫으면 시트를 더 읽을 수 없다). */
    @SuppressWarnings("resource")
    private static XSSFWorkbook workbook(byte[] xlsx) throws IOException {
        return new XSSFWorkbook(new ByteArrayInputStream(xlsx));
    }

    private static Sheet sheet(byte[] xlsx, int index) throws IOException {
        return workbook(xlsx).getSheetAt(index);
    }

    /** 요약 시트 직원 줄의 이름(위에서부터). 직원 줄 아래 빈 줄에서 멈춘다. */
    private static List<String> summaryNames(Sheet sheet) {
        List<String> names = new ArrayList<>();
        for (int r = FIRST_ROW; sheet.getRow(r) != null; r++) {
            names.add(cell(sheet, r, 3));
        }
        return names;
    }

    /** 제목이 title 인 표의 제목 줄 번호(없으면 -1). */
    private static int titleRow(Sheet sheet, String title) {
        for (int r = FIRST_ROW; r <= sheet.getLastRowNum(); r++) {
            Row row = sheet.getRow(r);
            if (row != null && title.equals(cellValue(row.getCell(B)))) {
                return r;
            }
        }
        return -1;
    }

    /** B열의 모든 글자(안내 줄 찾기용). */
    private static List<String> columnBTexts(Sheet sheet) {
        List<String> lines = new ArrayList<>();
        for (int r = 0; r <= sheet.getLastRowNum(); r++) {
            Row row = sheet.getRow(r);
            if (row != null) {
                lines.add(cellValue(row.getCell(B)));
            }
        }
        return lines;
    }

    /** 칸의 위·아래·왼쪽·오른쪽 테두리. */
    private static List<BorderStyle> borders(Sheet sheet, int row, int col) {
        var style = sheet.getRow(row).getCell(col).getCellStyle();
        return List.of(style.getBorderTop(), style.getBorderBottom(), style.getBorderLeft(), style.getBorderRight());
    }

    /** 칸의 위·아래·왼쪽·오른쪽 테두리 색(ARGB). */
    private static List<String> borderColors(Sheet sheet, int row, int col) {
        var style = (XSSFCellStyle) sheet.getRow(row).getCell(col).getCellStyle();
        return List.of(style.getTopBorderXSSFColor().getARGBHex(), style.getBottomBorderXSSFColor().getARGBHex(),
                style.getLeftBorderXSSFColor().getARGBHex(), style.getRightBorderXSSFColor().getARGBHex());
    }

    /** 칸의 바탕색(ARGB). */
    private static String fillColor(Sheet sheet, int row, int col) {
        return ((XSSFCellStyle) sheet.getRow(row).getCell(col).getCellStyle()).getFillForegroundXSSFColor()
                .getARGBHex();
    }

    private static XSSFFont font(Sheet sheet, int row, int col) {
        return ((XSSFCellStyle) sheet.getRow(row).getCell(col).getCellStyle()).getFont();
    }

    private static String dayOfWeek(LocalDate d) {
        return d.getDayOfWeek().getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.KOREAN);
    }

    /** 한 칸의 값(형식은 값() 참고). */
    private static String cell(Sheet sheet, int row, int col) {
        return cellValue(sheet.getRow(row).getCell(col));
    }

    /** 한 줄의 모든 칸 값(A열부터). */
    private static List<String> cells(Row row) {
        List<String> values = new ArrayList<>();
        for (int i = 0; i < row.getLastCellNum(); i++) {
            values.add(cellValue(row.getCell(i)));
        }
        return values;
    }

    /** 날짜 칸은 yyyy-MM-dd, 숫자 칸(수식은 계산해 둔 값)은 숫자 글자, 빈칸은 "". */
    private static String cellValue(Cell c) {
        if (c == null || c.getCellType() == CellType.BLANK) {
            return "";
        }
        CellType type = c.getCellType() == CellType.FORMULA ? c.getCachedFormulaResultType() : c.getCellType();
        if (type == CellType.NUMERIC) {
            return DateUtil.isCellDateFormatted(c)
                    ? c.getLocalDateTimeCellValue().toLocalDate().toString()
                    : String.valueOf(c.getNumericCellValue());
        }
        return c.getStringCellValue();
    }
}
