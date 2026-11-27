package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.company.leave.absence.AbsenceStatusLookup;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.dto.EmployeeRequests;
import com.company.leave.leave.TestClock;
import com.company.leave.position.Position;
import com.company.leave.position.PositionRepository;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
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
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 사용자 엑셀 일괄 등록의 "상태"·"퇴사일" 칸({@link EmployeeExcelService}).
 * <p>지키는 규칙(docs/decisions/2026-11-17-leave-of-absence.md 결정 9, 2026-11-24 변경): 상태가 비거나 재직이면 재직,
 * 휴직이면 재직으로 등록하고 결과에 안내 한 줄(휴직 기간은 휴직 관리에서 따로 등록), 퇴사면 퇴사자로 등록(화면 퇴사 처리와 같은
 * 서비스 경로, 퇴사일이 비면 오늘). 알 수 없는 상태·퇴사일 형식 오류·재직 줄의 퇴사일은 그 줄만 오류.
 * 머리줄에 상태·퇴사일 칸이 없는 예전 파일(사번 양식 포함)은 지금처럼 모두 재직으로 읽는다.
 * <p>퇴사일 날짜 범위(입사일 전·오늘 뒤)와 메일을 보내지 않는 것은 EmployeeServiceResignTest 의 "퇴사자로 등록".
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("사용자 엑셀 상태 칸 등록")
class EmployeeExcelServiceStatusImportTest {

    private static final Long ACTOR_ID = 99L;
    private static final String[] HEADERS = {"이메일", "이름", "부서명", "직급", "전화번호", "입사일(YYYY-MM-DD)", "권한",
            "상태", "퇴사일(YYYY-MM-DD)"};

    @Mock
    private EmployeeService employeeService;
    @Mock
    private DepartmentRepository departmentRepository;
    @Mock
    private PositionRepository positionRepository;

    private EmployeeExcelService excelService;

    /** "개발팀"(id 2) 부서와 "대리"(id 5) 직급을 찾을 수 있게 둔다. */
    @BeforeEach
    void setUp() {
        excelService = new EmployeeExcelService(employeeService, departmentRepository, positionRepository,
                AbsenceStatusLookup.none(), TestClock.CLOCK);
        Department devTeam = new Department("개발팀", null, 0);
        ReflectionTestUtils.setField(devTeam, "id", 2L);
        lenient().when(departmentRepository.findByName("개발팀")).thenReturn(List.of(devTeam));
        Position assistantManager = new Position("대리", 0);
        ReflectionTestUtils.setField(assistantManager, "id", 5L);
        lenient().when(positionRepository.findByName("대리")).thenReturn(Optional.of(assistantManager));
    }

    // 퇴사자 기록을 옮겨 올 때 퇴사 줄이 재직자로 들어가면 퇴사자에게 임시 비밀번호 메일이 가고 라이선스 인원도 찬다.
    // 퇴사 줄은 재직 등록(create)이 아니라 퇴사자 등록(createResigned)으로, 적힌 퇴사일과 올린 관리자를 넘긴다.
    @Test
    @DisplayName("상태가 퇴사인 줄은 적힌 퇴사일로 퇴사자 등록을 한다")
    void resignedRowIsRegisteredAsResignedWithItsDate() throws IOException {
        // given: 퇴사 줄(퇴사일 2026-09-30)과 재직 줄
        byte[] file = workbookBytes(HEADERS,
                new String[] {"park@company.com", "박영희", "개발팀", "대리", "", "2023-01-09", "", "퇴사", "2026-09-30"},
                new String[] {"kim@company.com", "김철수", "개발팀", "대리", "", "2024-03-02", "", "재직", ""});

        // when: 일괄 등록
        EmployeeExcelService.ImportResult result = excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file));

        // then: 두 명 등록(퇴사 1명), 퇴사 줄은 퇴사자 등록, 재직 줄은 보통 등록
        assertThat(result.errors()).isEmpty();
        assertThat(result.created()).isEqualTo(2);
        assertThat(result.resigned()).isEqualTo(1);
        ArgumentCaptor<EmployeeRequests.Create> resigned = ArgumentCaptor.forClass(EmployeeRequests.Create.class);
        verify(employeeService).createResigned(eq(ACTOR_ID), resigned.capture(), eq(LocalDate.of(2026, 9, 30)));
        assertThat(resigned.getValue().email()).isEqualTo("park@company.com");
        ArgumentCaptor<EmployeeRequests.Create> active = ArgumentCaptor.forClass(EmployeeRequests.Create.class);
        verify(employeeService).create(active.capture());
        assertThat(active.getValue().email()).isEqualTo("kim@company.com");
    }

    // 퇴사일을 모르는 사람도 옮길 수 있게 빈 칸을 받는다. 날짜는 서비스가 정한다(화면 퇴사 처리처럼 오늘, 서울).
    @Test
    @DisplayName("퇴사일 칸이 비면 날짜 없이 넘겨 오늘로 퇴사 처리하게 한다")
    void blankResignedDateIsPassedAsNullForToday() throws IOException {
        // given: 퇴사일이 빈 퇴사 줄
        byte[] file = workbookBytes(HEADERS,
                new String[] {"park@company.com", "박영희", "개발팀", "", "", "2023-01-09", "", "퇴사", ""});

        // when: 일괄 등록
        EmployeeExcelService.ImportResult result = excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file));

        // then: 오류 없이 퇴사일 null 로 퇴사자 등록
        assertThat(result.errors()).isEmpty();
        verify(employeeService).createResigned(eq(ACTOR_ID), any(), isNull());
    }

    // 틀린 값을 재직으로 넘기거나 날짜를 짐작하면 퇴사자가 재직자로 남는다. 그 줄만 오류로 알리고 나머지는 등록한다.
    @Test
    @DisplayName("잘못된 퇴사일 알 수 없는 상태 재직 줄의 퇴사일은 그 줄만 오류로 알린다")
    void reportsRowErrorsForBadResignedDateUnknownStatusAndDateOnActiveRow() throws IOException {
        // given: 퇴사일 형식 오류, 상태 "정직", 재직인데 퇴사일, 정상 줄
        byte[] file = workbookBytes(HEADERS,
                new String[] {"a@company.com", "가", "개발팀", "", "", "2023-01-09", "", "퇴사", "2026/09/30"},
                new String[] {"b@company.com", "나", "개발팀", "", "", "2023-01-09", "", "정직", ""},
                new String[] {"c@company.com", "다", "개발팀", "", "", "2023-01-09", "", "재직", "2026-09-30"},
                new String[] {"d@company.com", "라", "개발팀", "", "", "2023-01-09", "", "", ""});

        // when: 일괄 등록
        EmployeeExcelService.ImportResult result = excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file));

        // then: 2~4행 오류(이유가 보임), 5행만 재직 등록, 퇴사자 등록은 없음
        assertThat(result.errors()).containsExactly(
                "2행: 퇴사일 형식이 올바르지 않습니다(예: 2024-03-01): 2026/09/30",
                "3행: 알 수 없는 상태입니다: 정직 (재직 · 휴직 · 퇴사 중 하나를 적거나 비워 두세요)",
                "4행: 퇴사일은 상태가 퇴사인 줄에만 적습니다.");
        assertThat(result.created()).isEqualTo(1);
        verify(employeeService, never()).createResigned(any(), any(), any());
    }

    // 휴직은 직원 상태가 아니라 기간 기록이다(휴직 결정 1). 엑셀 한 칸으로 기간을 알 수 없으니 재직으로 만들고,
    // 휴직은 따로 등록하라고 결과에 한 줄로 알린다.
    @Test
    @DisplayName("상태가 휴직인 줄은 재직으로 등록하고 휴직은 따로 등록하라고 안내한다")
    void onAbsenceRowIsRegisteredActiveWithNotice() throws IOException {
        // given: 휴직 줄
        byte[] file = workbookBytes(HEADERS,
                new String[] {"lee@company.com", "이민수", "개발팀", "", "", "2023-01-09", "", "휴직", ""});

        // when: 일괄 등록
        EmployeeExcelService.ImportResult result = excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file));

        // then: 재직 등록 한 명, 안내 한 줄
        verify(employeeService).create(any());
        assertThat(result.resigned()).isZero();
        assertThat(result.notices()).containsExactly(EmployeeExcelService.ABSENCE_NOTICE.formatted(1));
    }

    // 상태 칸이 생기기 전 파일, 사번 열이 있는 더 예전 파일은 머리줄에 상태가 없다. 그 자리에 다른 값이 있어도 읽지 않는다.
    @Test
    @DisplayName("상태 칸이 없는 예전 파일과 사번 양식은 모두 재직으로 읽는다")
    void oldFilesWithoutStatusColumnStayActive() throws IOException {
        // given: 상태 칸 없는 양식(8번째 칸에 메모), 사번 양식
        byte[] withoutStatus = workbookBytes(
                new String[] {"이메일", "이름", "부서명", "직급", "전화번호", "입사일(YYYY-MM-DD)", "권한", "메모"},
                new String[] {"kim@company.com", "김철수", "개발팀", "", "", "2024-03-02", "", "퇴사"});
        byte[] legacy = workbookBytes(
                new String[] {"이메일", "이름", "사번", "부서명", "직급", "전화번호", "입사일(YYYY-MM-DD)", "권한(콤마)"},
                new String[] {"lee@company.com", "이민수", "E001", "개발팀", "", "", "2024-03-02", ""});

        // when: 두 파일을 차례로 등록
        excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(withoutStatus));
        excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(legacy));

        // then: 둘 다 재직 등록, 퇴사자 등록 없음
        verify(employeeService, org.mockito.Mockito.times(2)).create(any());
        verify(employeeService, never()).createResigned(any(), any(), any());
    }

    // 전화번호는 재직·퇴사와 상관없이 사람마다 다르다(UI 테스트 S03-03 사용자 결정). 처음에는 퇴사 줄을 비교하지 않아
    // 같은 파일의 퇴사 줄과 재직 줄이 같은 번호로 들어갔다. 퇴사 줄도 파일 안 비교에 넣고, 뒷줄이 퇴사여도 막는다.
    @Test
    @DisplayName("파일 안에서 퇴사 줄과 전화번호가 같은 줄도 앞줄 행 번호와 함께 오류로 알린다")
    void reportsSamePhoneBetweenResignedAndActiveRows() throws IOException {
        // given: 2행 퇴사자와 3행 재직자가 같은 번호, 4행 재직자와 5행 퇴사자가 하이픈만 다른 같은 번호
        byte[] file = workbookBytes(HEADERS,
                new String[] {"park@company.com", "박영희", "개발팀", "", "010-1111-2222", "2023-01-09", "", "퇴사", "2026-09-30"},
                new String[] {"kim@company.com", "김철수", "개발팀", "", "010-1111-2222", "2024-03-02", "", "재직", ""},
                new String[] {"lee@company.com", "이민수", "개발팀", "", "010-3333-4444", "2024-03-02", "", "재직", ""},
                new String[] {"choi@company.com", "최지은", "개발팀", "", "01033334444", "2023-01-09", "", "퇴사", ""});

        // when: 일괄 등록
        EmployeeExcelService.ImportResult result = excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file));

        // then: 2행·4행만 등록, 3행·5행은 앞줄 행 번호와 함께 "사람마다 달라야 합니다"
        assertThat(result.created()).isEqualTo(2);
        assertThat(result.errors()).containsExactly(
                "3행: 2행과 전화번호가 같습니다. 전화번호는 사람마다 달라야 합니다.",
                "5행: 4행과 전화번호가 같습니다. 전화번호는 사람마다 달라야 합니다.");
        verify(employeeService).createResigned(eq(ACTOR_ID), any(), eq(LocalDate.of(2026, 9, 30)));
        verify(employeeService).create(any());
    }

    /** 1행 머리줄과 데이터 행을 모두 글자 칸으로 쓴 xlsx(예전 양식 자리). */
    private static byte[] workbookBytes(String[] headers, String[]... rows) throws IOException {
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("사용자");
            writeRow(sheet.createRow(0), headers);
            for (int i = 0; i < rows.length; i++) {
                writeRow(sheet.createRow(i + 1), rows[i]);
            }
            wb.write(out);
            return out.toByteArray();
        }
    }

    private static void writeRow(Row row, String[] values) {
        for (int i = 0; i < values.length; i++) {
            row.createCell(i).setCellValue(values[i]);
        }
    }
}
