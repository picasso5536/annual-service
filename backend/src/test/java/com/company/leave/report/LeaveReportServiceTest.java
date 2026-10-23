package com.company.leave.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 연차 현황 엑셀(연구소 연차현황표 양식): 기준일(올해는 오늘, 다른 해는 12월 31일)에 직원마다 쓰고 있던 연차 기간,
 * 부서별로 묶은 팀 칸, 그 기간에 쓴 날을 한 칸씩. 실제 엑셀 파일로 다시 읽어 확인한다.
 * <p>지키는 규칙: 받은 양식과 같은 자리·문구·색·너비, 연차처럼 차감하는 승인 휴가만(반차 (*), 시간차 (2h)), 부서 트리 순서 →
 * 부서 안은 입사일 순, 고른 부서·사용자만, 아래에 경조사·공가 사용 내역 표. 팀장은 맡은 팀(하위 포함) 범위 안만(2026-10-23).
 * <p>근거: docs/policy/policy-overview.md 12장(리포트), docs/decisions/2026-10-07-report.md.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("연차 현황 엑셀 보고서")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LeaveReportServiceTest {

    private static final LocalDate TODAY = LocalDate.now();
    /** 2024년: 1월 1일 ~ 12월 31일 기간. 3월 1일(금)은 공휴일 */
    private static final LeavePeriodCalculator.Period Y2024 =
            new LeavePeriodCalculator.Period(2024, LocalDate.of(2024, 1, 1), LocalDate.of(2024, 12, 31));
    /** A열은 비워 두고 B열부터 쓴다 */
    private static final int C = 1;
    /** 받은 양식처럼 5행 오른쪽에 사용일 번호, 6행에 기준일·확인필요·범례, 7행이 머리줄 */
    private static final int NUMBER_ROW = 4;
    private static final int INFO_ROW = 5;
    private static final int HEADER_ROW = 6;
    private static final int FIRST_DAY_COL = C + 10;

    @Mock private LeaveBalanceService balanceService;
    @Mock private LeaveRequestRepository requestRepository;
    @Mock private HolidayRepository holidayRepository;

    private LeaveReportService service;
    private final LeaveType 연차 = type("ANNUAL", DayPortion.FULL, "1.0", AnnualDeductionMode.DEDUCT);
    private final LeaveType 반차 = type("HALF_AM", DayPortion.HALF, "0.5", AnnualDeductionMode.DEDUCT);
    private final LeaveType 시간차 = type("HOURLY", DayPortion.HOURLY, "0.125", AnnualDeductionMode.DEDUCT);
    private final LeaveType 경조사 = type("CONDOLENCE", DayPortion.FULL, "0.0", AnnualDeductionMode.NONE);
    private final LeaveType 공가 = type("OFFICIAL", DayPortion.FULL, "0.0", AnnualDeductionMode.NONE);

    /** 잔액·휴가·공휴일 저장소는 가짜로, 근무일 계산은 실제 것으로 서비스를 만든다. */
    @BeforeEach
    void setUp() {
        service = new LeaveReportService(balanceService, requestRepository, holidayRepository, new WorkdayCalculator());
    }

    // 올해 보고서를 12월 31일 기준으로 뽑으면 아직 안 온 기간이 섞인다. 퇴사자도 그해 사용 기록이 있으므로 빼지 않는다.
    @Test
    void 올해_보고서는_오늘_기준이고_퇴사자도_포함해_조회한다() throws IOException {
        // given: 직원 없음
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of());

        // when: 올해 보고서
        Sheet sheet = 시트(service.exportUsage(TODAY.getYear()));

        // then: 오늘 기준으로 조회(퇴사자 제외 안 함), 시트 이름은 올해, 기준일 칸은 오늘
        verify(balanceService).balancesAsOf(TODAY, false, false);
        assertThat(sheet.getSheetName()).isEqualTo(String.valueOf(TODAY.getYear()));
        assertThat(칸(sheet, INFO_ROW, C)).isEqualTo(TODAY.toString());
    }

    // 지난해 보고서는 그해 마지막 날에 쓰고 있던 연차 기간을 보여야 한다(오늘 기준이면 다음 기간이 나온다).
    @Test
    void 다른_해_보고서는_그해_12월_31일_기준이다() throws IOException {
        // given: 직원 없음
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of());

        // when: 2024년 보고서
        Sheet sheet = 시트(service.exportUsage(2024));

        // then: 2024-12-31 기준 조회, 시트 이름 "2024", 기준일 칸 2024-12-31
        verify(balanceService).balancesAsOf(LocalDate.of(2024, 12, 31), false, false);
        assertThat(sheet.getSheetName()).isEqualTo("2024");
        assertThat(칸(sheet, INFO_ROW, C)).isEqualTo("2024-12-31");
    }

    // 회사가 쓰던 연구소 연차현황표 양식과 칸 위치가 같아야 기존 파일에 붙여 쓰거나 비교할 수 있다.
    @Test
    void 받은_양식처럼_A열과_1행은_비워_두고_B2부터_쓴다() throws IOException {
        // given: 직원 한 명, 휴가·공휴일 없음
        Employee 김하늘 = employee(1L, "김하늘", null);
        기간(김하늘, balance(1L, "15", "0"));
        공휴일();
        승인();

        // when: 2024년 보고서
        Sheet sheet = 시트(service.exportUsage(2024));

        // then: 1행 없음, 모든 행의 A열 빈칸, 2행은 B열부터, 첫 직원 이름은 머리줄 아래 C열, 틀 고정 없음
        assertThat(sheet.getRow(0)).isNull();
        for (int r = 1; r <= sheet.getLastRowNum(); r++) {
            Row row = sheet.getRow(r);
            assertThat(row == null ? "" : 값(row.getCell(0))).as("%d행 A열", r + 1).isEmpty();
        }
        assertThat(sheet.getRow(1).getFirstCellNum()).isEqualTo((short) C);
        assertThat(칸(sheet, HEADER_ROW + 1, C + 1)).isEqualTo("김하늘");
        assertThat(sheet.getPaneInformation()).as("양식처럼 틀 고정 없음").isNull();
    }

    // 안내 문구는 회사 양식 그대로 옮긴 것이라 한 글자(끝 공백 포함)도 바뀌면 안 된다.
    @Test
    void 맨_위_안내는_받은_양식과_같은_자리에_같은_문구로_쓴다() throws IOException {
        // given: 직원 없음
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of());

        // when: 2024년 보고서
        Sheet sheet = 시트(service.exportUsage(2024));

        // then: 아래 줄마다 문구·서식·합친 칸이 양식과 같다
        // 2행: 굵은 14pt 안내, B~J 합침
        assertThat(글자(sheet, 1, C)).isEqualTo("근속이 1년 미만인 경우 연차 관리 유념해주기 바랍니다.");
        XSSFFont noticeFont = ((XSSFCellStyle) sheet.getRow(1).getCell(C).getCellStyle()).getFont();
        assertThat(noticeFont.getBold()).isTrue();
        assertThat(noticeFont.getFontHeightInPoints()).isEqualTo((short) 14);
        // 3행: 분홍(F4CCCC) 칸, B~J 합침
        XSSFColor pink = ((XSSFCellStyle) sheet.getRow(2).getCell(C).getCellStyle()).getFillForegroundColorColor();
        assertThat(pink.getARGBHex()).isEqualTo("FFF4CCCC");
        // 4~5행: 안내 두 줄(4행은 B~J 합침)
        assertThat(글자(sheet, 3, C))
                .isEqualTo("* 3년이상 근무한 사람은 2년당 1개의 추가 연차가 발생함 (3년 => 16개, 5년 => 17개)");
        assertThat(글자(sheet, 4, C)).isEqualTo(
                "* 2019년 변경사항 : 신입의 경우 1개월 만근시 1개의 연차가 주어지고, 1년 만근하면 15개가 추가로 주어집니다. ");
        // 6행: B 기준일, I 확인필요(빨강), L 반차 범례, M 시간차 범례
        assertThat(칸(sheet, INFO_ROW, C)).isEqualTo("2024-12-31");
        assertThat(칸(sheet, INFO_ROW, C + 7)).isEqualTo("확인필요");
        assertThat(((XSSFCellStyle) sheet.getRow(INFO_ROW).getCell(C + 7).getCellStyle()).getFont().getXSSFColor()
                .getARGBHex()).isEqualTo("FFFF0000");
        assertThat(칸(sheet, INFO_ROW, FIRST_DAY_COL)).isEqualTo("반차 : (*)");
        assertThat(칸(sheet, INFO_ROW, FIRST_DAY_COL + 1)).isEqualTo("시간차 : (2h)");
        assertThat(sheet.getMergedRegions()).contains(
                new CellRangeAddress(1, 1, C, C + 8),
                new CellRangeAddress(2, 2, C, C + 8),
                new CellRangeAddress(3, 3, C, C + 8));
    }

    // 색·너비는 받은 양식 값을 그대로 옮겼다. 팀 칸만은 부서 경로가 길어 양식보다 넓을 수 있다.
    @Test
    void 칸_색과_열_너비_행_높이는_받은_양식과_같다() throws IOException {
        // given: 직원 한 명, 6월 3일 연차 하루
        Employee 김하늘 = employee(1L, "김하늘", null);
        기간(김하늘, balance(1L, "15", "0"));
        공휴일();
        승인(request(김하늘, 연차, LocalDate.of(2024, 6, 3), LocalDate.of(2024, 6, 3), "1", "1"));

        // when: 2024년 보고서
        Sheet sheet = 시트(service.exportUsage(2024));

        // then: 머리줄·칸별 채우기 색, 열 너비, 기본 행 높이가 양식 값과 같다
        int row = HEADER_ROW + 1;
        assertThat(채움(sheet, HEADER_ROW, C)).isEqualTo("FF6FA8DC");
        assertThat(채움(sheet, HEADER_ROW, FIRST_DAY_COL)).isEqualTo("FF6FA8DC");
        assertThat(채움(sheet, row, C)).isEqualTo("FFFFFFFF");           // 번호
        assertThat(채움(sheet, row, C + 3)).isEqualTo("FFEAD1DC");       // 사용
        assertThat(채움(sheet, row, C + 8)).isEqualTo("FF00FFFF");       // 남은 연차
        assertThat(채움(sheet, row, C + 9)).isEqualTo("FFF3F3F3");       // 사용 기간
        assertThat(채움(sheet, row, FIRST_DAY_COL)).isEqualTo("FFCFE2F3");     // 사용일(날짜)
        assertThat(채움(sheet, row, FIRST_DAY_COL + 1)).isEqualTo("FFCFE2F3"); // 사용일(빈칸)
        assertThat(sheet.getColumnWidth(0)).isEqualTo(Math.round(7.25f * 256));
        assertThat(sheet.getColumnWidth(C)).isEqualTo(14 * 256);
        assertThat(sheet.getColumnWidth(C + 9)).isEqualTo(Math.round(22.14f * 256));
        assertThat(sheet.getColumnWidth(FIRST_DAY_COL)).isEqualTo(Math.round(14.5f * 256));
        assertThat(sheet.getColumnWidth(FIRST_DAY_COL + 40)).isEqualTo(Math.round(12.63f * 256));
        assertThat(sheet.getColumnWidth(C + 2)).as("팀 칸은 양식보다 좁지 않다")
                .isGreaterThanOrEqualTo(Math.round(7.88f * 256));
        assertThat(sheet.getDefaultRowHeightInPoints()).isEqualTo(15.75f);
    }

    // 직원이 없어도 머리줄과 사용일 50칸은 양식대로 나와야 한다(빈 보고서도 같은 모양).
    @Test
    void 머리줄은_양식_순서이고_사용일은_번호를_붙인_50칸이다() throws IOException {
        // given: 직원 없음
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of());

        // when: 2024년 보고서
        Sheet sheet = 시트(service.exportUsage(2024));

        // then: 머리줄 11칸 순서, 사용일 번호 1~50, "사용일" 머리칸은 50칸 합침, 직원 줄 없음
        assertThat(칸들(sheet.getRow(HEADER_ROW)).subList(C, C + 11)).containsExactly(
                "번호", "이름", "팀", "사용", "입사일", "연차", "추가일", "전체 연차", "남은 연차", "사용 기간", "사용일");
        assertThat(칸(sheet, NUMBER_ROW, FIRST_DAY_COL)).isEqualTo("1.0");
        assertThat(칸(sheet, NUMBER_ROW, FIRST_DAY_COL + 49)).isEqualTo("50.0");
        assertThat(sheet.getMergedRegions()).contains(
                new CellRangeAddress(HEADER_ROW, HEADER_ROW, FIRST_DAY_COL, FIRST_DAY_COL + 49));
        assertThat(이름들(sheet)).isEmpty();
    }

    // 여러 날 휴가는 주말·공휴일을 빼고 근무일만 한 칸씩 써야 한다. 사용 합계는 칸에 쓴 값(반차 0.5, 시간차 0.25)의 합이다.
    @Test
    void 사용일은_종일은_날짜_반차는_별표_시간차는_시간으로_쓰고_사용은_칸_합계다() throws IOException {
        // given: 2/29~3/4 연차(3/1 공휴일), 6/3 시간차 2시간, 5/8 반차. 신청 순서와 날짜 순서가 다르다
        Employee 김하늘 = employee(1L, "김하늘", null);
        기간(김하늘, balance(1L, "15", "0"));
        공휴일(LocalDate.of(2024, 3, 1));
        승인(
                // 목~월: 3/1 공휴일, 주말을 빼면 2/29·3/4 두 칸
                request(김하늘, 연차, LocalDate.of(2024, 2, 29), LocalDate.of(2024, 3, 4), "2", "2"),
                request(김하늘, 시간차, LocalDate.of(2024, 6, 3), LocalDate.of(2024, 6, 3), "0.25", "0.25"),
                request(김하늘, 반차, LocalDate.of(2024, 5, 8), LocalDate.of(2024, 5, 8), "0.5", "0.5"));

        // when: 2024년 보고서
        Sheet sheet = 시트(service.exportUsage(2024));

        // then: 날짜 순으로 네 칸(반차 (*), 시간차 (2h)), 다섯째 칸은 빈칸, 사용 2.75
        int row = HEADER_ROW + 1;
        assertThat(칸들(sheet.getRow(row)).subList(FIRST_DAY_COL, FIRST_DAY_COL + 5)).containsExactly(
                "2024-02-29", "2024-03-04", "2024-05-08(*)", "2024-06-03(2h)", "");
        assertThat(칸(sheet, row, C + 3)).isEqualTo("2.75");
    }

    // 정책 12장: 연차·반차·시간차의 승인 사용만, 기간은 직원마다 자기 연차 기간. 기산일에 걸친 휴가는 이번 기간 날만 센다
    // (지난 기간 날을 넣으면 두 기간 보고서에 같은 날이 두 번 나온다).
    @Test
    void 연차처럼_차감하지_않는_종류와_연차_기간_밖의_날은_넣지_않는다() throws IOException {
        // given: 입사일 기준 기간(2024-04-01 ~ 2025-03-31) 직원, 경조사 2일, 기산일에 걸친 연차(3/29·4/1), 다른 직원 연차
        Employee 박서준 = employee(1L, "박서준", null);
        LeavePeriodCalculator.Period 입사일기준 =
                new LeavePeriodCalculator.Period(2024, LocalDate.of(2024, 4, 1), LocalDate.of(2025, 3, 31));
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of(
                new LeaveBalanceService.PeriodBalance(박서준, 입사일기준, balance(1L, "15", "0"))));
        공휴일();
        승인(
                request(박서준, 경조사, LocalDate.of(2024, 5, 2), LocalDate.of(2024, 5, 3), "2", "0"),
                // 기산일을 걸친 휴가: 3/29(금)는 지난 기간, 4/1(월)만 이번 기간
                request(박서준, 연차, LocalDate.of(2024, 3, 29), LocalDate.of(2024, 4, 1), "2", "2"),
                // 다른 직원(리포트 대상 아님)
                request(employee(9L, "대상아님", null), 연차, LocalDate.of(2024, 6, 3), LocalDate.of(2024, 6, 3), "1", "1"));

        // when: 2024년 보고서
        Sheet sheet = 시트(service.exportUsage(2024));

        // then: 4/1 한 칸만, 사용 1.0, 사용 기간은 그 직원의 기간
        int row = HEADER_ROW + 1;
        assertThat(칸들(sheet.getRow(row)).subList(FIRST_DAY_COL, FIRST_DAY_COL + 2)).containsExactly("2024-04-01", "");
        assertThat(칸(sheet, row, C + 3)).isEqualTo("1.0");
        assertThat(칸(sheet, row, C + 9)).isEqualTo("2024.04.01 ~ 2025.03.31");
    }

    // 남은 연차는 시스템 잔여(부여 + 이월 칸 − 사용 − 소멸)를 그대로 써야 화면 잔액과 맞는다. 당겨쓴 연차로 음수가 되어도
    // 0 으로 바꾸지 않는다(정책 3장, docs/decisions/2026-10-13-negative-leave-repayment.md).
    @Test
    void 포상이_없으면_추가일은_빈칸_전체는_부여_남은_연차는_시스템_잔여이고_음수도_그대로다() throws IOException {
        // given: 2021-07-05 입사, 부여 15·이월 칸 1·사용 17 → 잔여 −1, 휴가 기록 없음
        Employee 이도윤 = employee(1L, "이도윤", null);
        ReflectionTestUtils.setField(이도윤, "hireDate", LocalDate.of(2021, 7, 5));
        LeaveBalance b = balance(1L, "15", "17");
        b.setCarriedOver(new BigDecimal("1"));
        기간(이도윤, b);
        공휴일();
        승인();

        // when: 2024년 보고서
        Sheet sheet = 시트(service.exportUsage(2024));

        // then: 번호 1·이름·부서 없음·사용 0·입사일·연차 15·추가일 빈칸·전체 15·남은 −1·기간
        int row = HEADER_ROW + 1;
        assertThat(칸들(sheet.getRow(row)).subList(C, C + 10)).containsExactly(
                "1.0", "이도윤", "부서 없음", "0.0", "2021.07.05", "15.0", "", "15.0", "-1.0",
                "2024.01.01 ~ 2024.12.31");
    }

    // 일반 포상(2026-10-23)은 비어 있던 "추가일" 열에 들어가고 전체 연차·남은 연차에 더해진다.
    @Test
    void 일반_포상은_추가일에_쓰고_전체_연차와_남은_연차에_더한다() throws IOException {
        // given: 부여 15·포상 2·사용 3 → 잔여 14
        Employee 이도윤 = employee(1L, "이도윤", null);
        ReflectionTestUtils.setField(이도윤, "hireDate", LocalDate.of(2021, 7, 5));
        LeaveBalance b = balance(1L, "15", "3");
        b.addAwarded(new BigDecimal("2"));
        기간(이도윤, b);
        공휴일();
        승인();

        // when: 2024년 보고서
        Sheet sheet = 시트(service.exportUsage(2024));

        // then: 연차 15·추가일 2·전체 17·남은 14
        assertThat(칸들(sheet.getRow(HEADER_ROW + 1)).subList(C + 5, C + 9))
                .containsExactly("15.0", "2.0", "17.0", "14.0");
    }

    // 날짜 서식 칸은 프로그램에 따라 45383 같은 숫자로 보인다. 어디서 열어도 같은 글자가 보이게 글자 칸으로 쓴다.
    @Test
    void 입사일_사용일_기준일은_날짜_서식을_모르는_프로그램에서도_보이게_글자로_쓴다() throws IOException {
        // given: 2018-05-20 입사, 2024-04-01 연차
        Employee 이도윤 = employee(1L, "이도윤", null);
        ReflectionTestUtils.setField(이도윤, "hireDate", LocalDate.of(2018, 5, 20));
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of(
                new LeaveBalanceService.PeriodBalance(이도윤, Y2024, balance(1L, "15", "1"))));
        공휴일();
        승인(request(이도윤, 연차, LocalDate.of(2024, 4, 1), LocalDate.of(2024, 4, 1), "1", "1"));

        // when: 2024년 보고서
        Sheet sheet = 시트(service.exportUsage(2024));

        // then: 입사일·사용일·기준일 칸이 모두 글자(STRING) 칸
        Row row = sheet.getRow(HEADER_ROW + 1);
        assertThat(row.getCell(C + 4).getCellType()).isEqualTo(CellType.STRING);
        assertThat(row.getCell(C + 4).getStringCellValue()).isEqualTo("2018.05.20");
        assertThat(row.getCell(FIRST_DAY_COL).getCellType()).isEqualTo(CellType.STRING);
        assertThat(row.getCell(FIRST_DAY_COL).getStringCellValue()).isEqualTo("2024-04-01");
        assertThat(sheet.getRow(INFO_ROW).getCell(C).getCellType()).isEqualTo(CellType.STRING);
    }

    // 조회 순서와 상관없이 부서 트리 순서(상위 → 하위, 같은 층은 정렬 순서)로 묶고, 부서 없는 직원은 맨 뒤다.
    // 같은 부서가 이어지는 줄만 팀 칸을 합친다(한 사람뿐인 부서는 합치지 않음).
    @Test
    void 부서_트리_순서로_정렬하고_부서_경로를_쓰며_같은_부서는_팀_칸을_합친다() throws IOException {
        // given: MLsoft › 연구소 › 개발팀(나래·가온)·기획팀(하윤), MLsoft 직속 대표, 부서 없는 무소속. 조회 순서는 뒤섞임
        Department 회사 = department(1L, "MLsoft", null, 0);
        Department 연구소 = department(2L, "연구소", 회사, 0);
        Department 개발팀 = department(3L, "개발팀", 연구소, 0);
        Department 기획팀 = department(4L, "기획팀", 연구소, 1);
        Employee 하윤 = employee(1L, "하윤", 기획팀);
        Employee 나래 = employee(2L, "나래", 개발팀);
        Employee 가온 = employee(3L, "가온", 개발팀);
        Employee 무소속 = employee(4L, "무소속", null);
        Employee 대표 = employee(5L, "대표", 회사);
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of(
                new LeaveBalanceService.PeriodBalance(무소속, Y2024, balance(4L, "15", "0")),
                new LeaveBalanceService.PeriodBalance(하윤, Y2024, balance(1L, "15", "0")),
                new LeaveBalanceService.PeriodBalance(나래, Y2024, balance(2L, "15", "0")),
                new LeaveBalanceService.PeriodBalance(대표, Y2024, balance(5L, "15", "0")),
                new LeaveBalanceService.PeriodBalance(가온, Y2024, balance(3L, "15", "0"))));
        공휴일();
        승인();

        // when: 2024년 보고서
        Sheet sheet = 시트(service.exportUsage(2024));

        // then: 대표 → 개발팀(가온·나래) → 기획팀 → 무소속(번호 5), 팀 칸은 부서 경로, 개발팀 두 줄만 합침
        int first = HEADER_ROW + 1;
        assertThat(이름들(sheet)).containsExactly("대표", "가온", "나래", "하윤", "무소속");
        assertThat(칸(sheet, first, C + 2)).isEqualTo("MLsoft");
        assertThat(칸(sheet, first + 1, C + 2)).isEqualTo("MLsoft › 연구소 › 개발팀");
        assertThat(칸(sheet, first + 3, C + 2)).isEqualTo("MLsoft › 연구소 › 기획팀");
        assertThat(칸(sheet, first + 4, C + 2)).isEqualTo("부서 없음");
        assertThat(칸(sheet, first + 4, C)).isEqualTo("5.0");
        assertThat(sheet.getMergedRegions())
                .contains(new CellRangeAddress(first + 1, first + 2, C + 2, C + 2))
                .noneMatch(m -> m.getFirstColumn() == C + 2 && m.getFirstRow() != first + 1);
    }

    // 정렬 기준이 둘(부서 순서가 먼저, 그 안에서 입사일)이라 섞이기 쉽다. 입사일이 같거나 없는 경계도 순서가 정해져 있어야 한다.
    @Test
    void 같은_부서_안에서는_입사일이_빠른_순이고_같으면_이름순_입사일_없으면_뒤다() throws IOException {
        // given: 개발팀 가람(2023)·나비(입사일 없음)·라온(2020)·다온(2020), 기획팀 고참(2010)
        Department 연구소 = department(1L, "연구소", null, 0);
        Department 개발팀 = department(2L, "개발팀", 연구소, 0);
        Department 기획팀 = department(3L, "기획팀", 연구소, 1);
        Employee 가람 = employee(1L, "가람", 개발팀);
        Employee 나비 = employee(2L, "나비", 개발팀);
        Employee 라온 = employee(3L, "라온", 개발팀);
        Employee 다온 = employee(4L, "다온", 개발팀);
        Employee 고참 = employee(5L, "고참", 기획팀);
        ReflectionTestUtils.setField(가람, "hireDate", LocalDate.of(2023, 1, 2));
        ReflectionTestUtils.setField(라온, "hireDate", LocalDate.of(2020, 3, 2));
        ReflectionTestUtils.setField(다온, "hireDate", LocalDate.of(2020, 3, 2));
        ReflectionTestUtils.setField(고참, "hireDate", LocalDate.of(2010, 1, 4)); // 가장 빨라도 부서 순서가 먼저
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of(
                new LeaveBalanceService.PeriodBalance(가람, Y2024, balance(1L, "15", "0")),
                new LeaveBalanceService.PeriodBalance(고참, Y2024, balance(5L, "15", "0")),
                new LeaveBalanceService.PeriodBalance(나비, Y2024, balance(2L, "15", "0")),
                new LeaveBalanceService.PeriodBalance(라온, Y2024, balance(3L, "15", "0")),
                new LeaveBalanceService.PeriodBalance(다온, Y2024, balance(4L, "15", "0"))));
        공휴일();
        승인();

        // when: 2024년 보고서
        Sheet sheet = 시트(service.exportUsage(2024));

        // then: 개발팀 다온·라온(같은 날 → 이름순)·가람·나비(입사일 없음), 그다음 기획팀 고참
        assertThat(이름들(sheet)).containsExactly("다온", "라온", "가람", "나비", "고참");
    }

    // 화면이 상위 체크 때 하위를 함께 체크해 보내고, 사용자는 하위를 하나씩 해제할 수 있다. 서버가 하위를 다시 펼치면
    // 해제한 부서가 되살아난다(docs/decisions/2026-10-07-report.md 1장).
    @Test
    void 고른_부서_소속과_고른_사용자만_합쳐서_출력하고_하위_부서는_따로_펼치지_않는다() throws IOException {
        // given: 연구소(소장) › 개발팀(개발), 기획팀(기획·다른기획)
        Department 연구소 = department(1L, "연구소", null, 0);
        Department 개발팀 = department(2L, "개발팀", 연구소, 0);
        Department 기획팀 = department(3L, "기획팀", null, 1);
        Employee 소장 = employee(1L, "소장", 연구소);
        Employee 개발 = employee(2L, "개발", 개발팀);
        Employee 기획 = employee(3L, "기획", 기획팀);
        Employee 다른기획 = employee(4L, "다른기획", 기획팀);
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of(
                new LeaveBalanceService.PeriodBalance(소장, Y2024, balance(1L, "15", "0")),
                new LeaveBalanceService.PeriodBalance(개발, Y2024, balance(2L, "15", "0")),
                new LeaveBalanceService.PeriodBalance(기획, Y2024, balance(3L, "15", "0")),
                new LeaveBalanceService.PeriodBalance(다른기획, Y2024, balance(4L, "15", "0"))));
        공휴일();
        승인();

        // when: 연구소(하위 개발팀은 체크 안 함) + 기획 한 명
        Sheet sheet = 시트(service.exportUsage(2024, List.of(1L), List.of(3L)));

        // then: 소장과 기획만(개발·다른기획 없음)
        assertThat(이름들(sheet)).containsExactly("소장", "기획");
    }

    // 경조사 표도 위 표와 같은 대상·같은 해만 보여야 한다. 작년 12월에 시작한 휴가, 고르지 않은 직원, 연차가 섞이면 안 된다.
    // 반차 규정(생일)은 오전·오후를 함께 적는다.
    @Test
    void 연차_현황표_아래_세_줄을_띄우고_그해_승인된_경조사_규정_휴가를_고른_대상만_시작일_순으로_쓴다() throws IOException {
        // given: 가온의 생일 오전 반차(5/8)·본인 결혼(3/4~8)·작년 생일(2023-12-29)·연차, 고르지 않은 다른팀 직원의 결혼
        Department 개발팀 = department(1L, "개발팀", null, 0);
        Employee 가온 = employee(1L, "가온", 개발팀);
        Employee 다른팀 = employee(2L, "다른팀", null);
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of(
                new LeaveBalanceService.PeriodBalance(가온, Y2024, balance(1L, "15", "0")),
                new LeaveBalanceService.PeriodBalance(다른팀, Y2024, balance(2L, "15", "0"))));
        공휴일();
        LeaveRequest 생일 = request(가온, 경조사, LocalDate.of(2024, 5, 8), LocalDate.of(2024, 5, 8), "0.5", "0");
        생일.attachSpecialRule(9L, "생일", new BigDecimal("0.5"));
        생일.markHalfDay(HalfDayPart.AM);
        LeaveRequest 결혼 = request(가온, 경조사, LocalDate.of(2024, 3, 4), LocalDate.of(2024, 3, 8), "5", "0");
        결혼.attachSpecialRule(1L, "본인 결혼", new BigDecimal("5"));
        LeaveRequest 작년_생일 = request(가온, 경조사, LocalDate.of(2023, 12, 29), LocalDate.of(2023, 12, 29), "0.5", "0");
        작년_생일.attachSpecialRule(9L, "생일", new BigDecimal("0.5"));
        LeaveRequest 다른팀_결혼 = request(다른팀, 경조사, LocalDate.of(2024, 6, 3), LocalDate.of(2024, 6, 7), "5", "0");
        다른팀_결혼.attachSpecialRule(1L, "본인 결혼", new BigDecimal("5"));
        승인(생일, 결혼, 작년_생일, 다른팀_결혼,
                request(가온, 연차, LocalDate.of(2024, 7, 1), LocalDate.of(2024, 7, 1), "1", "1"));

        // when: 개발팀만 골라 2024년 보고서
        Sheet sheet = 시트(service.exportUsage(2024, List.of(1L), List.of()));

        // then: 직원 줄 뒤 빈 줄 3개 다음에 제목, 머리줄, 결혼(시작일 빠름)·생일 두 줄뿐
        int title = 경조사_제목_줄(sheet);
        int lastEmployeeRow = HEADER_ROW + 이름들(sheet).size();
        assertThat(title).as("빈 줄 3개 뒤 제목").isEqualTo(lastEmployeeRow + 4);
        assertThat(칸들(sheet.getRow(title + 1)).subList(C, C + 10)).containsExactly(
                "번호", "이름", "부서", "경조사 규정", "", "", "사용일", "", "", "일수");
        assertThat(칸들(sheet.getRow(title + 2)).subList(C, C + 10)).containsExactly(
                "1.0", "가온", "개발팀", "본인 결혼", "", "", "2024-03-04 ~ 2024-03-08", "", "", "5.0");
        assertThat(칸들(sheet.getRow(title + 3)).subList(C, C + 10)).containsExactly(
                "2.0", "가온", "개발팀", "생일 · 오전 반차", "", "", "2024-05-08", "", "", "0.5");
        assertThat(sheet.getRow(title + 4)).as("작년에 시작한 휴가·고르지 않은 직원·연차는 없음").isNull();
    }

    // 공가(예비군 등)는 경조사와 같은 규정 구조라 섞이기 쉽다. 표를 나눠 각각 자기 종류만 보여야 한다(정책 12장).
    @Test
    void 경조사_표_아래_세_줄을_띄우고_같은_모양으로_공가_사용_내역을_쓴다() throws IOException {
        // given: 가온의 본인 결혼(경조사)과 예비군(공가)
        Department 개발팀 = department(1L, "개발팀", null, 0);
        Employee 가온 = employee(1L, "가온", 개발팀);
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of(
                new LeaveBalanceService.PeriodBalance(가온, Y2024, balance(1L, "15", "0"))));
        공휴일();
        LeaveRequest 결혼 = request(가온, 경조사, LocalDate.of(2024, 3, 4), LocalDate.of(2024, 3, 8), "5", "0");
        결혼.attachSpecialRule(1L, "본인 결혼", new BigDecimal("5"));
        LeaveRequest 예비군 = request(가온, 공가, LocalDate.of(2024, 4, 15), LocalDate.of(2024, 4, 15), "1", "0");
        예비군.attachSpecialRule(6L, "예비군", new BigDecimal("1"));
        승인(결혼, 예비군);

        // when: 2024년 보고서
        Sheet sheet = 시트(service.exportUsage(2024));

        // then: 경조사 표에는 결혼만, 그 마지막 줄 뒤 빈 줄 3개 다음에 공가 표(머리줄 "공가 규정"), 예비군 한 줄
        int condolence = 제목_줄(sheet, "경조사 사용 내역");
        assertThat(칸들(sheet.getRow(condolence + 2)).subList(C, C + 4)).as("경조사 표에는 공가가 없다")
                .containsExactly("1.0", "가온", "개발팀", "본인 결혼");
        assertThat(sheet.getRow(condolence + 3)).isNull();
        int official = 제목_줄(sheet, "공가 사용 내역");
        assertThat(official).as("경조사 표 마지막 줄 뒤 빈 줄 3개").isEqualTo(condolence + 2 + 4);
        assertThat(칸들(sheet.getRow(official + 1)).subList(C, C + 10)).containsExactly(
                "번호", "이름", "부서", "공가 규정", "", "", "사용일", "", "", "일수");
        assertThat(칸들(sheet.getRow(official + 2)).subList(C, C + 10)).containsExactly(
                "1.0", "가온", "개발팀", "예비군", "", "", "2024-04-15", "", "", "1.0");
    }

    // 표가 통째로 빠지면 "공가 없음"인지 "출력 오류"인지 알 수 없다. 비어 있어도 제목과 안내 한 줄을 쓴다.
    @Test
    void 공가가_없으면_없다고_한_줄_쓴다() throws IOException {
        // given: 직원·휴가 없음
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of());

        // when: 2024년 보고서
        Sheet sheet = 시트(service.exportUsage(2024));

        // then: 경조사 표(안내 한 줄) 뒤 같은 간격에 공가 표, 그 아래 "없습니다" 안내
        int official = 제목_줄(sheet, "공가 사용 내역");
        assertThat(official).isEqualTo(제목_줄(sheet, "경조사 사용 내역") + 2 + 4);
        assertThat(칸(sheet, official + 2, C)).isEqualTo("해당 연도에 승인된 공가가 없습니다.");
    }

    // 공가와 같은 이유: 비어 있어도 표 제목과 안내 한 줄을 남긴다.
    @Test
    void 경조사_휴가가_없으면_없다고_한_줄_쓴다() throws IOException {
        // given: 직원·휴가 없음
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of());

        // when: 2024년 보고서
        Sheet sheet = 시트(service.exportUsage(2024));

        // then: 경조사 제목이 있고, 머리줄 아래에 "없습니다" 안내
        int title = 경조사_제목_줄(sheet);
        assertThat(title).isPositive();
        assertThat(칸(sheet, title + 2, C)).isEqualTo("해당 연도에 승인된 경조사 휴가가 없습니다.");
    }

    // 부서를 하나도 고르지 않은 것을 "전체"로 보면 사용자 한 명만 고른 요청에 전원이 나온다.
    @Test
    void 사용자만_고르면_그_사용자만_나온다() throws IOException {
        // given: 직원 가·나
        Employee 가 = employee(1L, "가", null);
        Employee 나 = employee(2L, "나", null);
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of(
                new LeaveBalanceService.PeriodBalance(가, Y2024, balance(1L, "15", "0")),
                new LeaveBalanceService.PeriodBalance(나, Y2024, balance(2L, "15", "0"))));
        공휴일();
        승인();

        // when: 부서 없이 사용자 "나"만 골라 보고서
        Sheet sheet = 시트(service.exportUsage(2024, List.of(), List.of(2L)));

        // then: "나"만 나온다
        assertThat(이름들(sheet)).containsExactly("나");
    }

    // --- 팀장 범위(2026-10-23 사용자 요청: 팀장도 맡은 팀 범위로 리포트) ---

    // 팀장이 아무것도 고르지 않으면 "전체"가 아니라 "맡은 팀 전체"여야 한다. 아래 경조사 표도 같은 범위다.
    @Test
    void 팀장_범위면_아무것도_고르지_않아도_맡은_팀_사람만_나오고_경조사_표도_같다() throws IOException {
        // given: 개발팀(1) 가온과 범위 밖 다른팀, 둘 다 본인 결혼 경조사. 범위는 개발팀·가온
        Department 개발팀 = department(1L, "개발팀", null, 0);
        Employee 가온 = employee(1L, "가온", 개발팀);
        Employee 다른팀 = employee(2L, "다른팀", null);
        when(balanceService.balancesAsOf(any(), eq(false), eq(false))).thenReturn(List.of(
                new LeaveBalanceService.PeriodBalance(가온, Y2024, balance(1L, "15", "0")),
                new LeaveBalanceService.PeriodBalance(다른팀, Y2024, balance(2L, "15", "0"))));
        공휴일();
        LeaveRequest 가온_결혼 = request(가온, 경조사, LocalDate.of(2024, 3, 4), LocalDate.of(2024, 3, 8), "5", "0");
        가온_결혼.attachSpecialRule(1L, "본인 결혼", new BigDecimal("5"));
        LeaveRequest 다른팀_결혼 = request(다른팀, 경조사, LocalDate.of(2024, 6, 3), LocalDate.of(2024, 6, 7), "5", "0");
        다른팀_결혼.attachSpecialRule(1L, "본인 결혼", new BigDecimal("5"));
        승인(가온_결혼, 다른팀_결혼);

        // when: 고른 것 없이 팀장 범위로 2024년 보고서
        Sheet sheet = 시트(service.exportUsage(2024, List.of(), List.of(), new ReportScope(Set.of(1L), Set.of(1L))));

        // then: 연차 현황표에 가온만, 경조사 표에도 가온의 결혼 한 줄만
        assertThat(이름들(sheet)).containsExactly("가온");
        int title = 경조사_제목_줄(sheet);
        assertThat(칸(sheet, title + 2, C + 1)).isEqualTo("가온");
        assertThat(sheet.getRow(title + 3)).as("범위 밖 다른팀의 경조사는 없음").isNull();
    }

    // 범위 밖 id 를 조용히 빼면, 고른 것이 모두 빠졌을 때 "아무것도 고르지 않음"이 되어 범위 전체가 나간다. 그래서 막는다.
    @Test
    void 팀장이_범위_밖_부서나_사용자를_고르면_엑셀을_만들지_않고_403() {
        // given: 범위는 개발팀(1)·가온(1)
        ReportScope 범위 = new ReportScope(Set.of(1L), Set.of(1L));

        // when & then: 범위 밖 부서 3, 범위 밖 사용자 2 는 각각 FORBIDDEN 과 안내 문구
        assertThatThrownBy(() -> service.exportUsage(2024, List.of(3L), List.of(), 범위))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN);
                    assertThat(ex.getMessage()).isEqualTo(LeaveReportService.OUT_OF_SCOPE);
                });
        assertThatThrownBy(() -> service.exportUsage(2024, List.of(1L), List.of(2L), 범위))
                .isInstanceOf(BusinessException.class);
        // then: 엑셀 재료(잔액)를 읽지도 않았다
        verify(balanceService, never()).balancesAsOf(any(), anyBoolean(), anyBoolean());
    }

    // 양식은 50칸이지만 장기 사용자가 있으면 51번째 날부터 잘리면 안 된다. 번호 줄도 함께 늘어야 한다.
    @Test
    void 사용일이_50일보다_많으면_칸을_그만큼_늘린다() throws IOException {
        // given: 1월 1일 ~ 3월 29일 연차(근무일 65일)
        Employee 최유나 = employee(1L, "최유나", null);
        기간(최유나, balance(1L, "60", "0"));
        공휴일();
        // 2024-01-01(월) ~ 2024-03-29(금): 주말을 빼면 65일
        승인(request(최유나, 연차, LocalDate.of(2024, 1, 1), LocalDate.of(2024, 3, 29), "65", "65"));

        // when: 2024년 보고서
        Sheet sheet = 시트(service.exportUsage(2024));

        // then: 65번째 칸까지 번호·날짜(3/29)가 있고 사용 합계 65
        assertThat(칸(sheet, NUMBER_ROW, FIRST_DAY_COL + 64)).isEqualTo("65.0");
        assertThat(칸(sheet, HEADER_ROW + 1, FIRST_DAY_COL + 64)).isEqualTo("2024-03-29");
        assertThat(칸(sheet, HEADER_ROW + 1, C + 3)).isEqualTo("65.0");
    }

    // --- helpers ---

    /** 보고 대상을 이 직원 한 명(2024년 1~12월 기간, 주어진 잔액)으로 둔다. */
    private void 기간(Employee e, LeaveBalance b) {
        when(balanceService.balancesAsOf(any(), eq(false), eq(false)))
                .thenReturn(List.of(new LeaveBalanceService.PeriodBalance(e, Y2024, b)));
    }

    /** 조회 기간의 공휴일을 주어진 날들로 둔다(없으면 공휴일 없음). */
    private void 공휴일(LocalDate... dates) {
        when(holidayRepository.findByDateBetweenOrderByDateAsc(any(), any()))
                .thenReturn(java.util.Arrays.stream(dates).map(d -> new Holiday(d, "공휴일")).toList());
    }

    /** 조회 기간의 승인된 휴가를 주어진 것들로 둔다. */
    private void 승인(LeaveRequest... requests) {
        when(requestRepository.findApprovedBetween(any(), any())).thenReturn(List.of(requests));
    }

    /** 휴가 종류: 단위(종일·반차·시간차), 하루 차감 일수, 연차 차감 여부. */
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
    private static Sheet 시트(byte[] xlsx) throws IOException {
        return new XSSFWorkbook(new ByteArrayInputStream(xlsx)).getSheetAt(0);
    }

    /** 글자 칸의 값. */
    private static String 글자(Sheet sheet, int row, int col) {
        return sheet.getRow(row).getCell(col).getStringCellValue();
    }

    /** 직원 줄의 이름(위에서부터). 연차 현황표 아래 빈 줄에서 멈춘다(그 아래는 경조사 표). */
    private static List<String> 이름들(Sheet sheet) {
        List<String> names = new ArrayList<>();
        for (int r = HEADER_ROW + 1; sheet.getRow(r) != null; r++) {
            names.add(칸(sheet, r, C + 1));
        }
        return names;
    }

    /** 경조사 표 제목 줄 번호(없으면 -1). */
    private static int 경조사_제목_줄(Sheet sheet) {
        return 제목_줄(sheet, "경조사 사용 내역");
    }

    /** 제목이 title 인 표의 제목 줄 번호(없으면 -1). */
    private static int 제목_줄(Sheet sheet, String title) {
        for (int r = HEADER_ROW + 1; r <= sheet.getLastRowNum(); r++) {
            Row row = sheet.getRow(r);
            if (row != null && title.equals(값(row.getCell(C)))) {
                return r;
            }
        }
        return -1;
    }

    /** 칸 채우기 색(ARGB). */
    private static String 채움(Sheet sheet, int row, int col) {
        return ((XSSFCellStyle) sheet.getRow(row).getCell(col).getCellStyle()).getFillForegroundColorColor().getARGBHex();
    }

    /** 한 칸의 값(형식은 값() 참고). */
    private static String 칸(Sheet sheet, int row, int col) {
        return 값(sheet.getRow(row).getCell(col));
    }

    /** 한 줄의 모든 칸 값(A열부터). */
    private static List<String> 칸들(Row row) {
        List<String> values = new ArrayList<>();
        for (int i = 0; i < row.getLastCellNum(); i++) {
            values.add(값(row.getCell(i)));
        }
        return values;
    }

    /** 날짜 칸은 yyyy-MM-dd, 숫자 칸은 숫자 글자, 빈칸은 "". */
    private static String 값(Cell c) {
        if (c == null || c.getCellType() == CellType.BLANK) {
            return "";
        }
        if (c.getCellType() == CellType.NUMERIC) {
            return DateUtil.isCellDateFormatted(c)
                    ? c.getLocalDateTimeCellValue().toLocalDate().toString()
                    : String.valueOf(c.getNumericCellValue());
        }
        return c.getStringCellValue();
    }
}
