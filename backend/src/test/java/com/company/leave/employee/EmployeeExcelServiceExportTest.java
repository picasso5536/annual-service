package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import com.company.leave.absence.AbsenceStatusLookup;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.dto.EmployeeResponse;
import com.company.leave.excel.ExcelLook;
import com.company.leave.leave.TestClock;
import com.company.leave.position.Position;
import com.company.leave.position.PositionRepository;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 사용자 엑셀 내보내기({@link EmployeeExcelService}). 내보낸 파일을 그대로 다시 올릴 수 있어야 하므로 머리줄은 가져오기 양식과 같다.
 * <p>지키는 규칙: 사번 열은 없음, 동시 소속 부서와 겸직 권한은 한 칸에 쉼표로, 부서는 경로로 쓴다(이름이 같은 부서가 있어도
 * 다시 올리면 같은 부서로 들어가게), 관리 전용 계정(admin)은 넣지 않는다. 끝에 "상태"(재직·휴직·퇴사)와 "퇴사일"(퇴사자만) 칸
 * (docs/decisions/2026-11-17-leave-of-absence.md 결정 9, 2026-11-24 변경).
 * <p>모양은 연차현황표 엑셀과 같다(excel/ExcelLook, docs/decisions/2026-10-27-report-excel-format.md): A열·1행 비움,
 * 2행 제목, 3행 부제·기준일, 5행 남색 머리줄, 칸마다 가는 테두리, 화면 눈금선 보임·인쇄 안 함, 틀 고정·자동 필터 없음.
 * <p>근거: docs/policy/policy-overview.md 14장(계정과 보안).
 * <p>일괄 등록은 EmployeeExcelServiceImportTest, 제목 줄을 건너뛰는 읽기와 되올리기는 EmployeeExcelServiceLayoutTest.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("사용자 엑셀 내보내기")
class EmployeeExcelServiceExportTest {

    /** 내보내기 머리줄: 5행(0부터 4), B열부터 */
    private static final int HEADER_ROW = 4;
    private static final int FIRST_ROW = HEADER_ROW + 1;
    private static final int B = 1;
    private static final String[] HEADERS =
            {"이메일", "이름", "부서명", "직급", "전화번호", "입사일(YYYY-MM-DD)", "권한", "상태", "퇴사일(YYYY-MM-DD)"};

    @Mock
    private EmployeeService employeeService;
    @Mock
    private DepartmentRepository departmentRepository;
    @Mock
    private PositionRepository positionRepository;
    /** 따로 정하지 않으면 빈 집합(아무도 휴직 중이 아님) */
    @Mock
    private AbsenceStatusLookup absenceLookup;

    private EmployeeExcelService excelService;

    /** 이름이 하나뿐인 "개발팀"(id 2) 부서와 "대리"(id 5) 직급을 기본으로 찾을 수 있게 두고, 오늘은 고정 시계(2026-10-21). */
    @BeforeEach
    void setUp() {
        excelService = new EmployeeExcelService(employeeService, departmentRepository, positionRepository,
                absenceLookup, TestClock.CLOCK);
        Department devTeam = new Department("개발팀", null, 0);
        ReflectionTestUtils.setField(devTeam, "id", 2L);
        lenient().when(departmentRepository.findByName("개발팀")).thenReturn(List.of(devTeam));
        Position assistantManager = new Position("대리", 0);
        ReflectionTestUtils.setField(assistantManager, "id", 5L);
        lenient().when(positionRepository.findByName("대리")).thenReturn(Optional.of(assistantManager));
    }

    // 연차현황표와 나란히 열었을 때 같은 회사 문서로 보이게, 윗부분 자리·문구와 머리줄 위치를 맞춘다.
    // 머리줄이 5행으로 내려갔으므로 가져오기도 이 자리를 찾아야 한다(LayoutTest).
    @Test
    @DisplayName("내보내기는 연차현황표처럼 2행 제목 3행 기준일과 인원 5행 머리줄을 쓴다")
    void exportWritesTitleAsOfAndHeaderLikeReport() throws IOException {
        // given: 직원 두 명
        when(employeeService.search(any(), any())).thenReturn(new PageImpl<>(List.of(
                employee(1L, "kim@company.com", EmployeeStatus.ACTIVE),
                employee(2L, "lee@company.com", EmployeeStatus.ACTIVE))));

        // when: 내보내기
        try (XSSFWorkbook wb = workbook(excelService.export())) {
            Sheet sheet = wb.getSheetAt(0);

            // then: 시트 이름 "사용자", A열·1행 비움, B2 제목(16pt), B3 부제, J3 기준일·인원, B4 안내
            assertThat(sheet.getSheetName()).isEqualTo("사용자");
            assertThat(sheet.getRow(0).getCell(B)).as("1행은 비움").isNull();
            assertThat(sheet.getRow(1).getCell(B).getStringCellValue()).isEqualTo("사용자 목록");
            assertThat(wb.getFontAt(sheet.getRow(1).getCell(B).getCellStyle().getFontIndex()).getFontHeightInPoints())
                    .isEqualTo((short) 16);
            assertThat(sheet.getRow(2).getCell(B).getStringCellValue()).isEqualTo(ExcelLook.SUBTITLE);
            assertThat(sheet.getRow(2).getCell(B + HEADERS.length - 1).getStringCellValue())
                    .isEqualTo("기준일: 2026-10-21   인원: 2명");
            assertThat(sheet.getRow(3).getCell(B).getStringCellValue()).startsWith("* ");
            // then: 5행 머리줄이 B열부터 9칸, A열은 비움, 6행부터 직원
            assertThat(cells(sheet.getRow(HEADER_ROW))).containsExactly(HEADERS);
            assertThat(sheet.getRow(HEADER_ROW).getCell(0)).isNull();
            assertThat(sheet.getRow(FIRST_ROW).getCell(B).getStringCellValue()).isEqualTo("kim@company.com");
            assertThat(sheet.getLastRowNum()).isEqualTo(FIRST_ROW + 1);
        }
    }

    // 리포트와 같은 모양이어야 한다는 사용자 요청(2026-11-24). 남색 머리줄, 칸 테두리, 번갈아 칠한 줄, 날짜 서식,
    // 화면 눈금선(리포트와 같이 보임)·인쇄 설정이 빠지면 두 파일이 서로 다른 문서처럼 보인다.
    @Test
    @DisplayName("내보내기는 리포트와 같은 머리줄 색 테두리 날짜 서식 인쇄 설정을 쓴다")
    void exportUsesReportStylesBordersAndPrintSetup() throws IOException {
        // given: 직원 두 명(두 번째 줄은 옅은 회색 바탕)
        when(employeeService.search(any(), any())).thenReturn(new PageImpl<>(List.of(
                employee(1L, "kim@company.com", EmployeeStatus.ACTIVE),
                employee(2L, "lee@company.com", EmployeeStatus.ACTIVE))));

        // when: 내보내기
        try (XSSFWorkbook wb = workbook(excelService.export())) {
            XSSFSheet sheet = wb.getSheetAt(0);
            XSSFCellStyle header = (XSSFCellStyle) sheet.getRow(HEADER_ROW).getCell(B).getCellStyle();
            XSSFCellStyle first = (XSSFCellStyle) sheet.getRow(FIRST_ROW).getCell(B + 1).getCellStyle();
            XSSFCellStyle second = (XSSFCellStyle) sheet.getRow(FIRST_ROW + 1).getCell(B + 1).getCellStyle();

            // then: 머리줄은 남색 바탕·흰 굵은 글씨(맑은 고딕), 표 칸은 네 변 가는 선, 두 번째 줄만 옅은 회색 바탕
            assertThat(rgb(header.getFillForegroundColorColor().getRGB())).isEqualTo(ExcelLook.NAVY);
            assertThat(header.getFont().getBold()).isTrue();
            assertThat(header.getFont().getFontName()).isEqualTo("맑은 고딕");
            assertThat(first.getBorderTop()).isEqualTo(BorderStyle.THIN);
            assertThat(first.getBorderLeft()).isEqualTo(BorderStyle.THIN);
            assertThat(first.getFillForegroundColorColor()).isNull();
            assertThat(rgb(second.getFillForegroundColorColor().getRGB())).isEqualTo(ExcelLook.BAND);
            // then: 입사일은 날짜 값(yyyy-mm-dd 서식)
            Cell hire = sheet.getRow(FIRST_ROW).getCell(B + 5);
            assertThat(hire.getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(hire.getCellStyle().getDataFormatString()).isEqualTo(ExcelLook.DATE);
            assertThat(hire.getLocalDateTimeCellValue().toLocalDate()).isEqualTo(LocalDate.of(2024, 3, 2));
            // then: 화면 눈금선 보임·인쇄 안 함, 틀 고정·자동 필터 없음, A4 가로 1쪽 너비
            assertThat(sheet.isDisplayGridlines()).isTrue();
            assertThat(sheet.isPrintGridlines()).isFalse();
            assertThat(sheet.getPaneInformation()).isNull();
            assertThat(sheet.getCTWorksheet().isSetAutoFilter()).isFalse();
            assertThat(sheet.getPrintSetup().getLandscape()).isTrue();
            assertThat(sheet.getPrintSetup().getFitWidth()).isEqualTo((short) 1);
        }
    }

    // 내보낸 파일을 다시 올리면 같은 겸직·동시 소속이 되어야 한다. 부서 칸은 표시 이름(departmentName)이 아니라
    // 소속 부서 ID 목록을 경로로 바꿔 쓴다: 표시 이름을 대표 소속 "1팀" 하나로 둬, 그대로 옮겨 적으면 실패하게 한다.
    @Test
    @DisplayName("내보내기는 동시 소속과 겸직 권한을 쉼표로 쓴다")
    void exportWritesMembershipsAndRolesCommaSeparated() throws IOException {
        // given: 1팀·2팀을 맡은 인사관리자 겸 팀장(표시 이름은 대표 소속 1팀만)
        Department team1 = department(7L, "1팀", null);
        Department team2 = department(8L, "2팀", null);
        when(departmentRepository.findAllByOrderBySortOrderAscNameAsc()).thenReturn(List.of(team1, team2));
        when(employeeService.search(any(), any())).thenReturn(new PageImpl<>(List.of(
                new EmployeeResponse(1L, "kim@company.com", "김철수", 7L, "1팀", List.of(7L, 8L), null, "팀장", null,
                        LocalDate.of(2024, 3, 2), EmployeeStatus.ACTIVE, Role.HR_ADMIN,
                        List.of(Role.HR_ADMIN, Role.TEAM_LEAD), false))));

        // when & then: 부서 칸 "1팀, 2팀", 권한 칸 "인사관리자, 팀장"
        try (XSSFWorkbook wb = workbook(excelService.export())) {
            Row row = wb.getSheetAt(0).getRow(FIRST_ROW);
            assertThat(row.getCell(B + 2).getStringCellValue()).isEqualTo("1팀, 2팀");
            assertThat(row.getCell(B + 6).getStringCellValue()).isEqualTo("인사관리자, 팀장");
        }
    }

    // admin 은 사용자 엑셀에서 빠진다(정책 14장). 넣으면 그 파일을 다시 올릴 때 시스템 관리자 권한 제한에 걸린다.
    // 인원 수도 빠진 사람을 세지 않아야 한다.
    @Test
    @DisplayName("내보내기에는 관리 전용 계정을 넣지 않고 인원에도 세지 않는다")
    void exportExcludesSystemAccount() throws IOException {
        // given: 관리 전용 계정과 일반 직원
        when(employeeService.search(any(), any())).thenReturn(new PageImpl<>(List.of(
                new EmployeeResponse(1L, "admin", "시스템관리자", 2L, "연구소", List.of(2L), null, null, null,
                        LocalDate.of(2023, 10, 6), EmployeeStatus.ACTIVE, Role.SYSTEM_ADMIN,
                        List.of(Role.SYSTEM_ADMIN), true),
                employee(2L, "kim@company.com", EmployeeStatus.ACTIVE))));

        // when & then: 머리줄 아래에 일반 직원 한 줄만, 인원 1명
        try (XSSFWorkbook wb = workbook(excelService.export())) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getLastRowNum()).isEqualTo(FIRST_ROW);
            assertThat(sheet.getRow(FIRST_ROW).getCell(B).getStringCellValue()).isEqualTo("kim@company.com");
            assertThat(sheet.getRow(2).getCell(B + HEADERS.length - 1).getStringCellValue()).endsWith("인원: 1명");
        }
    }

    // 경로로 내보내야 이름이 같은 부서가 있어도 그 파일을 다시 올렸을 때 같은 부서로 들어간다.
    @Test
    @DisplayName("내보내기의 부서는 경로로 쓴다")
    void exportWritesDepartmentAsPath() throws IOException {
        // given: 연구소 › 개발팀 소속 직원
        Department lab = department(1L, "연구소", null);
        Department devTeam = department(2L, "개발팀", lab);
        when(departmentRepository.findAllByOrderBySortOrderAscNameAsc()).thenReturn(List.of(lab, devTeam));
        when(employeeService.search(any(), any())).thenReturn(new PageImpl<>(List.of(
                employee(1L, "kim@company.com", EmployeeStatus.ACTIVE))));

        // when & then: 부서 칸이 "연구소 › 개발팀"
        try (XSSFWorkbook wb = workbook(excelService.export())) {
            assertThat(wb.getSheetAt(0).getRow(FIRST_ROW).getCell(B + 2).getStringCellValue())
                    .isEqualTo("연구소 › 개발팀");
        }
    }

    // 휴직은 직원 상태가 아니라 기간 기록이라(휴직 결정 1), 상태 칸은 오늘 확정된 휴직 기간 안인지로 정한다.
    // 퇴사자는 휴직 기록이 남아 있어도 퇴사가 먼저고, 퇴사일 칸은 퇴사자만 채운다(다시 올리면 그 날짜로 퇴사 등록).
    @Test
    @DisplayName("상태 칸은 재직 휴직 퇴사를 쓰고 퇴사일은 퇴사자만 쓴다")
    void statusColumnShowsActiveOnAbsenceAndResignedWithResignedDate() throws IOException {
        // given: 재직자, 오늘 휴직 중인 재직자, 휴직 기록이 오늘에 걸친 퇴사자(2026-09-30 퇴사)
        when(employeeService.search(any(), any())).thenReturn(new PageImpl<>(List.of(
                employee(1L, "kim@company.com", EmployeeStatus.ACTIVE),
                employee(2L, "lee@company.com", EmployeeStatus.ACTIVE),
                employee(3L, "park@company.com", EmployeeStatus.RESIGNED))));
        when(absenceLookup.employeeIdsOnAbsenceToday()).thenReturn(Set.of(2L, 3L));
        when(employeeService.resignedDates(List.of(3L))).thenReturn(Map.of(3L, LocalDate.of(2026, 9, 30)));

        // when & then: 상태 칸이 재직 · 휴직 · 퇴사, 퇴사일은 퇴사자 줄에만 날짜 값
        try (XSSFWorkbook wb = workbook(excelService.export())) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(FIRST_ROW).getCell(B + 7).getStringCellValue()).isEqualTo("재직");
            assertThat(sheet.getRow(FIRST_ROW + 1).getCell(B + 7).getStringCellValue()).isEqualTo("휴직");
            assertThat(sheet.getRow(FIRST_ROW + 2).getCell(B + 7).getStringCellValue()).isEqualTo("퇴사");
            assertThat(sheet.getRow(FIRST_ROW).getCell(B + 8).getCellType()).isEqualTo(CellType.BLANK);
            assertThat(sheet.getRow(FIRST_ROW + 2).getCell(B + 8).getLocalDateTimeCellValue().toLocalDate())
                    .isEqualTo(LocalDate.of(2026, 9, 30));
        }
    }

    private static EmployeeResponse employee(Long id, String email, EmployeeStatus status) {
        return new EmployeeResponse(id, email, "직원" + id, 2L, "개발팀", List.of(2L), null, "대리", null,
                LocalDate.of(2024, 3, 2), status, Role.EMPLOYEE, List.of(), false);
    }

    /** 상위 부서를 가진 부서를 id 를 붙여 만든다(경로 계산용). */
    private static Department department(Long id, String name, Department parent) {
        Department d = new Department(name, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    private static XSSFWorkbook workbook(byte[] bytes) throws IOException {
        return new XSSFWorkbook(new ByteArrayInputStream(bytes));
    }

    /** 한 줄에서 값이 있는 칸의 글자를 왼쪽부터 */
    private static List<String> cells(Row row) {
        List<String> values = new ArrayList<>();
        row.forEach(c -> values.add(c.getStringCellValue()));
        return values;
    }

    private static int rgb(byte[] bytes) {
        return ((bytes[0] & 0xFF) << 16) | ((bytes[1] & 0xFF) << 8) | (bytes[2] & 0xFF);
    }

}
