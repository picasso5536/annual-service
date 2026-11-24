package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.absence.AbsenceStatusLookup;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.dto.EmployeeRequests;
import com.company.leave.employee.dto.EmployeeResponse;
import com.company.leave.leave.TestClock;
import com.company.leave.position.Position;
import com.company.leave.position.PositionRepository;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 사용자 엑셀 가져오기의 머리줄 찾기({@link EmployeeExcelService}). 내보내기가 연차현황표처럼 제목 줄을 위에 두고 B열부터 쓰게 되어
 * (2026-11-24 사용자 요청 "제목 줄 넣기"), 가져오기는 위쪽 10줄·A~C열에서 첫 칸이 "이메일"인 줄을 머리줄로 찾고 그 아래만 읽는다.
 * <p>지키는 규칙: 내보낸 파일은 그대로 다시 올릴 수 있다(되올리기), 1행 머리줄·A열 시작인 예전 양식도 읽는다, 오류의 행 번호는
 * 엑셀에 보이는 행 번호다, 머리줄 위 제목·안내 줄은 시스템 관리자 권한 검사를 포함해 자료로 읽지 않는다, 머리줄이 없으면
 * 아무도 등록하지 않고 안내한다.
 * <p>근거: docs/decisions/2026-10-27-report-excel-format.md(리포트 모양), docs/policy/policy-overview.md 14장.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("사용자 엑셀 머리줄 찾기")
class EmployeeExcelServiceLayoutTest {

    private static final Long ACTOR_ID = 99L;
    private static final String[] OLD_HEADERS =
            {"이메일", "이름", "부서명", "직급", "전화번호", "입사일(YYYY-MM-DD)", "권한"};

    @Mock
    private EmployeeService employeeService;
    @Mock
    private DepartmentRepository departmentRepository;
    @Mock
    private PositionRepository positionRepository;
    @Mock
    private AbsenceStatusLookup absenceLookup;

    private EmployeeExcelService excelService;

    /** "개발팀"(id 2) 부서와 "대리"(id 5) 직급을 찾을 수 있게 두고, 오늘은 고정 시계(2026-10-21). */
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

    // 내려받은 파일을 고쳐 다시 올리는 것이 일괄 등록의 주된 쓰임이다. 제목 줄이 생기고 날짜가 날짜 값이 된 뒤에도
    // 오류 없이 같은 값으로 읽혀야 하고, 퇴사자는 퇴사일 그대로 퇴사자로 등록되어야 한다.
    @Test
    @DisplayName("내보낸 파일을 그대로 올리면 제목 줄을 건너뛰고 오류 없이 등록한다")
    void exportedFileImportsBackWithoutErrors() throws IOException {
        // given: 재직자(팀장)와 2026-09-30 퇴사자를 내보낸 파일
        when(employeeService.search(any(), any())).thenReturn(new PageImpl<>(List.of(
                new EmployeeResponse(1L, "kim@company.com", "김철수", 2L, "개발팀", List.of(2L), 5L, "대리",
                        "010-1111-2222", LocalDate.of(2024, 3, 2), EmployeeStatus.ACTIVE, Role.TEAM_LEAD,
                        List.of(Role.TEAM_LEAD), false),
                new EmployeeResponse(2L, "park@company.com", "박영희", 2L, "개발팀", List.of(2L), null, null, null,
                        LocalDate.of(2023, 1, 9), EmployeeStatus.RESIGNED, Role.EMPLOYEE, List.of(), false))));
        when(employeeService.resignedDates(List.of(2L))).thenReturn(Map.of(2L, LocalDate.of(2026, 9, 30)));
        byte[] exported = excelService.export();

        // when: 그 파일을 일괄 등록
        EmployeeExcelService.ImportResult result = excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(exported));

        // then: 오류 없이 두 명(그중 퇴사 한 명), 재직자는 칸마다 내보낸 값 그대로
        assertThat(result.errors()).isEmpty();
        assertThat(result.created()).isEqualTo(2);
        assertThat(result.resigned()).isEqualTo(1);
        ArgumentCaptor<EmployeeRequests.Create> active = ArgumentCaptor.forClass(EmployeeRequests.Create.class);
        verify(employeeService).create(active.capture());
        assertThat(active.getValue()).extracting(EmployeeRequests.Create::email, EmployeeRequests.Create::name,
                        EmployeeRequests.Create::departmentIds, EmployeeRequests.Create::positionId,
                        EmployeeRequests.Create::phone, EmployeeRequests.Create::hireDate, EmployeeRequests.Create::roles)
                .containsExactly("kim@company.com", "김철수", List.of(2L), 5L, "010-1111-2222",
                        LocalDate.of(2024, 3, 2), List.of(Role.TEAM_LEAD));
        // then: 퇴사자는 퇴사일(날짜 칸) 그대로 퇴사자로 등록
        verify(employeeService).createResigned(eq(ACTOR_ID), any(), eq(LocalDate.of(2026, 9, 30)));
    }

    // 오류 안내의 행 번호로 사용자가 엑셀에서 그 줄을 찾는다. 머리줄이 5행으로 내려간 새 양식에서도 엑셀 행 번호여야 한다.
    @Test
    @DisplayName("제목 줄이 있는 양식의 오류도 엑셀에 보이는 행 번호로 알린다")
    void reportsRealExcelRowNumbersInTitledLayout() throws IOException {
        // given: 2행 제목, 5행 머리줄(B열부터), 6행 정상, 7행 목록에 없는 직급
        when(positionRepository.findByName("인턴")).thenReturn(Optional.empty());
        byte[] file = sheetBytes(sheet -> {
            write(sheet, 1, 1, "사용자 목록");
            write(sheet, 4, 1, OLD_HEADERS);
            write(sheet, 5, 1, "kim@company.com", "김철수", "개발팀", "대리", "", "2024-03-02", "");
            write(sheet, 6, 1, "intern@company.com", "박인턴", "개발팀", "인턴", "", "2024-03-02", "");
        });

        // when: 일괄 등록
        EmployeeExcelService.ImportResult result = excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file));

        // then: 6행은 등록, 7행만 오류("7행:")
        assertThat(result.created()).isEqualTo(1);
        assertThat(result.errors()).singleElement().asString().startsWith("7행: ").contains("등록되지 않은 직급입니다: 인턴");
    }

    // 1행에 머리줄, A열부터 쓰던 예전 양식(직접 만든 파일 포함)도 계속 읽혀야 한다. 행 번호도 그대로다.
    @Test
    @DisplayName("1행 머리줄 A열 시작인 예전 양식도 그대로 읽는다")
    void oldLayoutWithHeaderInFirstRowStillImports() throws IOException {
        // given: 1행 머리줄, 2행 정상, 3행 이름 없음
        byte[] file = sheetBytes(sheet -> {
            write(sheet, 0, 0, OLD_HEADERS);
            write(sheet, 1, 0, "kim@company.com", "김철수", "개발팀", "대리", "", "2024-03-02", "");
            write(sheet, 2, 0, "lee@company.com", "", "개발팀", "", "", "2024-03-02", "");
        });

        // when: 일괄 등록
        EmployeeExcelService.ImportResult result = excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file));

        // then: 한 명 등록, 3행 오류
        assertThat(result.created()).isEqualTo(1);
        assertThat(result.errors()).singleElement().asString().startsWith("3행: ");
    }

    // 시스템 관리자 권한 검사는 파일 전체를 먼저 훑는다. 그때 머리줄 위 제목·안내 줄까지 자료로 보면, 권한 칸 자리에
    // "시스템관리자"라는 글이 있는 제목 줄 때문에 정상 파일이 통째로 거부된다.
    @Test
    @DisplayName("머리줄 위 제목 줄은 권한 검사를 포함해 자료로 읽지 않는다")
    void titleRowsAboveHeaderAreNeverReadAsData() throws IOException {
        // given: 2행 첫 칸에 제목, 권한 칸 자리(H열)에 "시스템관리자"; 5행 머리줄, 6행 정상
        byte[] file = sheetBytes(sheet -> {
            write(sheet, 1, 1, "사용자 목록");
            write(sheet, 1, 7, "시스템관리자");
            write(sheet, 4, 1, OLD_HEADERS);
            write(sheet, 5, 1, "kim@company.com", "김철수", "개발팀", "대리", "", "2024-03-02", "사원");
        });

        // when: 일괄 등록
        EmployeeExcelService.ImportResult result = excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file));

        // then: 거부 없이 한 명만 등록(제목 줄은 등록 시도도 하지 않음)
        assertThat(result.errors()).isEmpty();
        assertThat(result.created()).isEqualTo(1);
    }

    // 머리줄을 지운 파일을 그대로 읽으면 첫 직원 줄을 머리줄로 버리거나 칸을 잘못 읽는다. 아무도 등록하지 않고 고칠 방법을 알린다.
    @Test
    @DisplayName("머리줄을 찾지 못하면 아무도 등록하지 않고 안내한다")
    void rejectsFileWithoutHeaderRow() throws IOException {
        // given: 머리줄 없이 직원 줄만 있는 파일
        byte[] file = sheetBytes(sheet ->
                write(sheet, 0, 0, "kim@company.com", "김철수", "개발팀", "대리", "", "2024-03-02", ""));

        // when & then: INVALID_INPUT 머리글 줄 안내, 등록 없음
        assertThatThrownBy(() -> excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file)))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                    assertThat(ex.getMessage()).isEqualTo(EmployeeExcelService.HEADER_NOT_FOUND);
                });
        verify(employeeService, never()).create(any());
    }

    // --- 도우미 ---

    private interface SheetWriter {
        void write(Sheet sheet);
    }

    private static byte[] sheetBytes(SheetWriter writer) throws IOException {
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            writer.write(wb.createSheet("사용자"));
            wb.write(out);
            return out.toByteArray();
        }
    }

    /** r 행 c 열부터 오른쪽으로 글자 칸을 채운다(0부터). */
    private static void write(Sheet sheet, int r, int c, String... values) {
        Row row = sheet.getRow(r) != null ? sheet.getRow(r) : sheet.createRow(r);
        for (int i = 0; i < values.length; i++) {
            row.createCell(c + i).setCellValue(values[i]);
        }
    }
}
