package com.company.leave.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

import com.company.leave.absence.AbsenceStatusLookup;
import com.company.leave.department.domain.Department;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.dto.EmployeeRequests;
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
 * 사용자 엑셀 일괄 등록({@link EmployeeExcelService}). 사번 열은 없어졌고, 예전 양식(사번 열 포함)도 그 열만 건너뛰고 읽는다.
 * <p>지키는 규칙: 권한·부서 칸은 쉼표로 여러 개, 이름이 같은 부서가 여럿이면 경로를 요구, 화면 등록과 같은 입력 검사,
 * 시스템 관리자 권한은 올릴 수 없음, 한 번에 2000명, 깨진 파일·DB 오류 원문은 화면에 내보내지 않음,
 * 비밀번호가 걸린 파일(내보낸 파일 그대로)은 암호를 풀고 올리라고 안내(2026-10-30, docs/decisions/2026-10-30-encrypted-excel-export.md),
 * 수식 칸은 엑셀이 저장해 둔 결과로 읽음(2026-11-24 최종 점검 L2).
 * <p>근거: docs/policy/policy-overview.md 14장(계정과 보안), 오류 분석 BUG-M8(시트 없는 파일),
 * SEC-L23 후속(라이브러리 오류 원문 숨김, 커밋 11e4d40).
 * 상태·퇴사일 칸과 제목 줄(머리줄 찾기)은 EmployeeExcelServiceStatusImportTest·EmployeeExcelServiceLayoutTest.
 * <p>내보내기는 EmployeeExcelServiceExportTest.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("사용자 엑셀 일괄 등록")
class EmployeeExcelServiceImportTest {

    /** 올린 관리자(퇴사 줄의 퇴사 처리에 넘긴다) */
    private static final Long ACTOR_ID = 99L;
    private static final String[] NEW_HEADERS =
            {"이메일", "이름", "부서명", "직급", "전화번호", "입사일(YYYY-MM-DD)", "권한"};
    private static final String[] LEGACY_HEADERS =
            {"이메일", "이름", "사번", "부서명", "직급", "전화번호", "입사일(YYYY-MM-DD)", "권한(콤마)"};

    @Mock
    private EmployeeService employeeService;
    @Mock
    private DepartmentRepository departmentRepository;
    @Mock
    private PositionRepository positionRepository;

    private EmployeeExcelService excelService;

    /** 이름이 하나뿐인 "개발팀"(id 2) 부서와 "대리"(id 5) 직급을 기본으로 찾을 수 있게 둔다. */
    @BeforeEach
    void setUp() {
        excelService = new EmployeeExcelService(employeeService, departmentRepository, positionRepository,
                AbsenceStatusLookup.none());
        Department devTeam = new Department("개발팀", null, 0);
        ReflectionTestUtils.setField(devTeam, "id", 2L);
        lenient().when(departmentRepository.findByName("개발팀")).thenReturn(List.of(devTeam));
        Position assistantManager = new Position("대리", 0);
        ReflectionTestUtils.setField(assistantManager, "id", 5L);
        lenient().when(positionRepository.findByName("대리")).thenReturn(Optional.of(assistantManager));
    }

    // 직급은 시스템 관리 › 직급 목록에 있는 이름만 받는다(2026-10-27 사용자 결정: 모르는 이름을 목록에 자동으로 넣지 않는다).
    @Test
    @DisplayName("목록에 없는 직급은 그 줄을 오류로 알린다")
    void reportsRowErrorForPositionNotInList() throws IOException {
        // given: 직급 칸이 목록에 없는 "인턴"인 줄과 정상 줄
        when(positionRepository.findByName("인턴")).thenReturn(Optional.empty());
        byte[] file = workbookBytes(NEW_HEADERS,
                new String[] {"intern@company.com", "박인턴", "개발팀", "인턴", "", "2024-03-02", ""},
                new String[] {"kim@company.com", "김철수", "개발팀", " 대리 ", "", "2024-03-02", ""});

        // when: 일괄 등록
        EmployeeExcelService.ImportResult result = excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file));

        // then: 첫 줄만 오류(직급 이름 안내), 둘째 줄은 공백을 빼고 "대리"로 등록
        assertThat(result.created()).isEqualTo(1);
        assertThat(result.errors()).singleElement().asString().contains("2행").contains("등록되지 않은 직급입니다: 인턴");
        assertThat(createRequests()).singleElement().extracting(EmployeeRequests.Create::positionId).isEqualTo(5L);
    }

    // 사번 열을 뺀 뒤 열 위치가 한 칸씩 당겨졌으므로, 칸마다 제자리 값을 읽는지 하나씩 확인한다.
    @Test
    @DisplayName("새 양식은 사번 없이 각 열을 읽어 등록한다")
    void newTemplateReadsColumnsWithoutEmployeeNumber() throws IOException {
        // given: 새 양식 한 행, 권한 칸에 예전처럼 두 개
        byte[] file = workbookBytes(NEW_HEADERS,
                new String[] {"kim@company.com", "김철수", "개발팀", "대리", "010-1111-2222", "2024-03-02", "EMPLOYEE,TEAM_LEAD"});

        // when: 일괄 등록
        EmployeeExcelService.ImportResult result = excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file));

        // then: 한 명 등록, 칸마다 값이 맞고 권한은 팀장(사원은 줄이 없어 빠진다)
        assertThat(result.created()).isEqualTo(1);
        assertThat(result.errors()).isEmpty();
        EmployeeRequests.Create req = createRequests().get(0);
        assertThat(req.email()).isEqualTo("kim@company.com");
        assertThat(req.name()).isEqualTo("김철수");
        assertThat(req.departmentIds()).containsExactly(2L);
        assertThat(req.positionId()).isEqualTo(5L);
        assertThat(req.phone()).isEqualTo("010-1111-2222");
        assertThat(req.hireDate()).isEqualTo(LocalDate.of(2024, 3, 2));
        assertThat(req.roles()).containsExactly(Role.TEAM_LEAD);
    }

    // 2026-10-23 매핑 테이블: 겸직(인사관리자 + 팀장)을 한 칸에 쉼표로 적는다. 사원은 줄이 없어 목록에서 빠진다.
    @Test
    @DisplayName("권한 칸은 쉼표로 여러 개를 받고 한글 이름도 읽으며 사원은 빠진다")
    void roleColumnAcceptsCommaSeparatedAndKoreanNamesDroppingEmployee() {
        // when & then: 빈 칸은 권한 없음(사원), 영문·한글 이름, 여러 개는 모두(높은 순 아님, 적은 순서), 모르는 이름은 거부
        assertThat(EmployeeExcelService.parseRoles(null)).isEmpty();
        assertThat(EmployeeExcelService.parseRoles("TEAM_LEAD")).containsExactly(Role.TEAM_LEAD);
        assertThat(EmployeeExcelService.parseRoles("인사관리자")).containsExactly(Role.HR_ADMIN);
        assertThat(EmployeeExcelService.parseRoles("인사관리자, 팀장")).containsExactly(Role.HR_ADMIN, Role.TEAM_LEAD);
        assertThat(EmployeeExcelService.parseRoles("EMPLOYEE, HR_ADMIN, TEAM_LEAD"))
                .containsExactly(Role.HR_ADMIN, Role.TEAM_LEAD);
        assertThatThrownBy(() -> EmployeeExcelService.parseRoles("부장"))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getMessage()).contains("알 수 없는 권한"));
    }

    // 2026-10-23 사용자 결정: 여러 팀을 맡은 팀장은 부서명 칸에 "1팀, 2팀"처럼 쉼표로 적는다. 칸을 따로 만들지 않는다.
    @Test
    @DisplayName("부서명 칸에 쉼표로 여러 부서를 적으면 모두 넘긴다")
    void passesAllCommaSeparatedDepartments() throws IOException {
        // given: 1팀(id 7)·2팀(id 8), 두 팀을 맡는 팀장 한 행
        when(departmentRepository.findByName("1팀")).thenReturn(List.of(department(7L, "1팀", null)));
        when(departmentRepository.findByName("2팀")).thenReturn(List.of(department(8L, "2팀", null)));
        byte[] file = workbookBytes(NEW_HEADERS,
                new String[] {"lead@company.com", "박팀장", "1팀, 2팀", "", "", "2024-01-02", "팀장"});

        // when: 일괄 등록
        EmployeeExcelService.ImportResult result = excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file));

        // then: 두 부서를 적은 순서대로, 권한은 팀장으로 넘긴다
        assertThat(result.errors()).isEmpty();
        EmployeeRequests.Create req = createRequests().get(0);
        assertThat(req.departmentIds()).containsExactly(7L, 8L);
        assertThat(req.roles()).containsExactly(Role.TEAM_LEAD);
    }

    // 예전에 내려받아 둔 양식으로 올리면 열이 한 칸 밀려 부서 칸에 사번이 들어가는 일을 막는다.
    @Test
    @DisplayName("사번 열이 있는 예전 양식은 사번만 건너뛰고 나머지를 같게 읽는다")
    void legacyTemplateSkipsEmployeeNumberColumnAndReadsRest() throws IOException {
        // given: 3번째 열이 "사번"인 예전 양식 한 행
        byte[] file = workbookBytes(LEGACY_HEADERS,
                new String[] {"kim@company.com", "김철수", "E001", "개발팀", "대리", "010-1111-2222", "2024-03-02", "EMPLOYEE"});

        // when: 일괄 등록
        EmployeeExcelService.ImportResult result = excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file));

        // then: 사번 뒤 칸들이 새 양식과 같은 자리 값으로 읽힌다
        assertThat(result.created()).isEqualTo(1);
        EmployeeRequests.Create req = createRequests().get(0);
        assertThat(req.departmentIds()).containsExactly(2L);
        assertThat(req.positionId()).isEqualTo(5L);
        assertThat(req.phone()).isEqualTo("010-1111-2222");
        assertThat(req.hireDate()).isEqualTo(LocalDate.of(2024, 3, 2));
        assertThat(req.roles()).isEmpty();
    }

    // 일괄 등록은 행마다 따로 저장한다. 한 행 실패로 전체가 롤백되던 문제(서비스 Javadoc 참고)가 다시 생기지 않게 한다.
    @Test
    @DisplayName("실패한 행은 오류로 모으고 나머지 행은 등록한다")
    void collectsFailedRowsAsErrorsAndRegistersRest() throws IOException {
        // given: 입사일이 빈 행과 정상 행
        byte[] file = workbookBytes(NEW_HEADERS,
                new String[] {"bad@company.com", "입사일없음", "", "", "", "", ""},
                new String[] {"ok@company.com", "정상", "", "", "", "2024-01-02", ""});

        // when: 일괄 등록
        EmployeeExcelService.ImportResult result = excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file));

        // then: 정상 행만 등록되고 오류는 "2행"으로 하나
        assertThat(result.created()).isEqualTo(1);
        assertThat(result.errors()).singleElement().asString().startsWith("2행");
        verify(employeeService).create(any());
    }

    // 오류 분석 BUG-M8: 시트가 하나도 없는 파일은 getSheetAt(0) 에서 500 이 났다.
    @Test
    @DisplayName("시트가 없는 엑셀 파일은 500이 아니라 양식 안내로 거부한다")
    void rejectsWorkbookWithoutSheetWithTemplateGuideNot500() throws IOException {
        // given: 시트가 없는 빈 xlsx
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (org.apache.poi.xssf.usermodel.XSSFWorkbook empty = new org.apache.poi.xssf.usermodel.XSSFWorkbook()) {
            empty.write(out);
        }

        // when & then: 양식에 입력해 올리라는 입력 오류
        assertThatThrownBy(() -> excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(out.toByteArray())))
                .isInstanceOf(com.company.leave.common.exception.BusinessException.class)
                .hasMessage("엑셀 파일에 시트가 없습니다. 내려받은 양식에 입력해 올려 주세요.");
    }

    // SEC-L23 후속: POI 오류 원문에는 서버 임시 파일 경로 등이 들어 있어 화면에 보이면 안 된다(원문은 서버 로그에만).
    @Test
    @DisplayName("파일을 읽다 라이브러리 오류가 나면 원문 대신 일반 안내를 보인다")
    void showsGenericMessageInsteadOfLibraryErrorWhileReading() {
        // given: 읽으면 서버 경로가 담긴 오류를 던지는 입력
        java.io.InputStream broken = new java.io.InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("ZIP entry size is too large or invalid: C:\\Temp\\poi-sxssf-123.tmp");
            }
        };

        // when & then: 경로 없이 .xlsx 인지 확인하라는 일반 안내
        assertThatThrownBy(() -> excelService.importFrom(ACTOR_ID, broken))
                .isInstanceOf(com.company.leave.common.exception.BusinessException.class)
                .hasMessage("엑셀 파일을 읽을 수 없습니다. .xlsx 파일인지 확인해 주세요.");
    }

    // 예전에는 이름만 보고 아무 "개발팀"에나 넣어 엉뚱한 부서·결재 팀장으로 등록될 수 있었다(정책 14장).
    @Test
    @DisplayName("이름이 같은 부서가 여럿이면 아무 데나 넣지 않고 경로로 적어 달라고 한다")
    void asksForPathWhenSeveralDepartmentsShareName() throws IOException {
        // given: 연구소·사업부 아래 같은 이름 "개발팀" 둘, 이름만 적은 행과 "›"·">" 경로로 적은 행
        Department lab = department(1L, "연구소", null);
        Department division = department(5L, "사업부", null);
        Department labDevTeam = department(2L, "개발팀", lab);
        Department divisionDevTeam = department(6L, "개발팀", division);
        when(departmentRepository.findByName("개발팀")).thenReturn(List.of(labDevTeam, divisionDevTeam));
        when(departmentRepository.findAllByOrderBySortOrderAscNameAsc())
                .thenReturn(List.of(lab, division, labDevTeam, divisionDevTeam));
        byte[] file = workbookBytes(NEW_HEADERS,
                new String[] {"a@company.com", "가", "개발팀", "", "", "2024-01-02", ""},
                new String[] {"b@company.com", "나", "사업부 › 개발팀", "", "", "2024-01-02", ""},
                new String[] {"c@company.com", "다", "연구소>개발팀", "", "", "2024-01-02", ""});

        // when: 일괄 등록
        EmployeeExcelService.ImportResult result = excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file));

        // then: 이름만 적은 2행은 후보 경로를 보여 주며 거부, 경로로 적은 두 행은 각각 맞는 부서로 등록
        assertThat(result.errors()).singleElement().asString()
                .startsWith("2행: 이름이 같은 부서가 여러 개입니다(")
                .contains("연구소 › 개발팀").contains("사업부 › 개발팀");
        assertThat(createRequests()).extracting(EmployeeRequests.Create::departmentIds)
                .containsExactly(List.of(6L), List.of(2L));
    }

    // 엑셀 경로로 화면 검사(@Email·@Size)를 건너뛰면 DB 오류나 잘못된 데이터가 들어간다. 서비스에 넘기기 전에 막아야 한다.
    // 라이브러리 원문을 숨기면서 우리가 쓴 행별 안내까지 일반 문구로 바뀌면 사용자가 무엇을 고칠지 모르므로, 행 번호와 고칠 내용이
    // 담긴 우리 문구가 그대로 와야 한다.
    @Test
    @DisplayName("화면 등록과 같은 입력 검사를 하고 칸 이름으로 알린다")
    void validatesLikeScreenRegistrationAndNamesColumn() throws IOException {
        // given: 이메일 형식 오류, 전화번호 31자(한도 30자이고 번호 모양도 아님), 날짜 형식 오류 세 행
        byte[] file = workbookBytes(NEW_HEADERS,
                new String[] {"홍길동", "이메일아님", "", "", "", "2024-01-02", ""},
                new String[] {"long@company.com", "전화초과", "", "", "0".repeat(31), "2024-01-02", ""},
                new String[] {"date@company.com", "날짜틀림", "", "", "", "2024/01/02", ""});

        // when: 일괄 등록
        EmployeeExcelService.ImportResult result = excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file));

        // then: 아무도 등록하지 않고 행마다 칸 이름으로 알린다(전화번호는 고칠 방법이 든 형식 안내 하나만). 서비스 등록은 부르지 않는다
        assertThat(result.created()).isZero();
        assertThat(result.errors()).containsExactly(
                "2행: 이메일 형식이 아닙니다.",
                "3행: 전화번호는 010-1234-5678 또는 01012345678처럼 숫자로 입력하세요.",
                "4행: 입사일 형식이 올바르지 않습니다(예: 2024-03-01): 2024/01/02");
        verify(employeeService, never()).create(any());
    }

    // 2026-11-03 ZAP Z1: 이름에 줄바꿈이 저장되면 리포트 엑셀이 500 이었다. 엑셀 셀 안 줄바꿈(Alt+Enter)으로도 같은 값이
    // 들어올 수 있으므로 일괄 등록도 막아야 하고, 안내는 "이름이 비어 있거나 100자를 넘습니다"가 아니라 진짜 까닭이어야 한다.
    @Test
    @DisplayName("셀 안 줄바꿈이나 탭이 든 이름 전화번호는 그 행을 칸 이름과 함께 오류로 알린다")
    void reportsRowWithColumnNameForLineBreakOrTabInNameOrPhone() throws IOException {
        // given: 이름 칸 가운데 줄바꿈, 전화번호 칸 가운데 탭, 정상 행
        byte[] file = workbookBytes(NEW_HEADERS,
                new String[] {"hong@company.com", "홍\n길동", "", "", "", "2024-01-02", ""},
                new String[] {"tab@company.com", "탭전화", "", "", "010\t1111", "2024-01-02", ""},
                new String[] {"kim@company.com", "김철수", "", "", "", "2024-01-02", ""});

        // when: 일괄 등록
        EmployeeExcelService.ImportResult result = excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file));

        // then: 정상 행만 등록하고, 앞의 두 행은 칸 이름이 든 문장으로 알린다(탭이 든 전화번호는 번호 모양 안내로, 2026-11-05~)
        assertThat(result.created()).isEqualTo(1);
        assertThat(result.errors()).containsExactly(
                "2행: 이름에는 줄바꿈이나 탭 같은 보이지 않는 글자를 쓸 수 없습니다.",
                "3행: 전화번호는 010-1234-5678 또는 01012345678처럼 숫자로 입력하세요.");
        assertThat(createRequests()).singleElement().extracting(EmployeeRequests.Create::name).isEqualTo("김철수");
    }

    // SQL 문·제약 이름 같은 DB 내부 정보가 화면에 보이지 않게 한다.
    @Test
    @DisplayName("DB 오류 문구는 화면에 내보내지 않는다")
    void doesNotExposeDbErrorMessage() throws IOException {
        // given: 첫 행은 이메일 중복(무결성 위반), 둘째 행은 그 밖의 DB 오류로 등록 실패
        when(employeeService.create(any())).thenThrow(
                new org.springframework.dao.DataIntegrityViolationException("insert into employees ... uq_employees_email"))
                .thenThrow(new IllegalStateException("could not execute statement [insert into employees (...)]"));
        byte[] file = workbookBytes(NEW_HEADERS,
                new String[] {"dup@company.com", "중복", "", "", "", "2024-01-02", ""},
                new String[] {"err@company.com", "오류", "", "", "", "2024-01-02", ""});

        // when: 일괄 등록
        EmployeeExcelService.ImportResult result = excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file));

        // then: 원문 대신 우리가 쓴 안내만 남는다
        assertThat(result.errors()).containsExactly(
                "2행: 이미 등록된 이메일이거나 값이 너무 깁니다.",
                "3행: 등록하지 못했습니다. 입력 값을 확인해 주세요.");
    }

    // 엑셀에서 날짜를 입력하면 글자가 아니라 날짜 서식 숫자 칸이 된다. 글자만 읽으면 대부분의 실제 파일이 실패한다.
    @Test
    @DisplayName("엑셀 날짜 서식 칸의 입사일도 읽는다")
    void readsHireDateFromExcelDateFormattedCell() throws IOException {
        // given: 입사일 칸이 yyyy-mm-dd 서식의 날짜 칸인 파일
        byte[] file;
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("사용자");
            writeRow(sheet.createRow(0), NEW_HEADERS);
            Row row = sheet.createRow(1);
            writeRow(row, new String[] {"kim@company.com", "김철수", "", "", "", "", ""});
            org.apache.poi.ss.usermodel.CellStyle dateStyle = wb.createCellStyle();
            dateStyle.setDataFormat(wb.getCreationHelper().createDataFormat().getFormat("yyyy-mm-dd"));
            row.getCell(5).setCellValue(LocalDate.of(2024, 3, 2));
            row.getCell(5).setCellStyle(dateStyle);
            wb.write(out);
            file = out.toByteArray();
        }

        // when: 일괄 등록
        EmployeeExcelService.ImportResult result = excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file));

        // then: 오류 없이 2024-03-02 로 읽는다
        assertThat(result.errors()).isEmpty();
        assertThat(createRequests().get(0).hireDate()).isEqualTo(LocalDate.of(2024, 3, 2));
    }

    /** 상위 부서를 가진 부서를 id 를 붙여 만든다(경로 계산용). */
    private static Department department(Long id, String name, Department parent) {
        Department d = new Department(name, parent, 0);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    // --- 시스템 관리자 권한·인원 한도·엑셀 아닌 파일: 파일 전체를 거부하는 경우 ---

    // 시스템 관리자 권한은 admin 계정에만 줄 수 있다. 앞선 정상 행이 이미 저장된 뒤 거부되면 반쪽 등록이 되므로,
    // 파일 전체를 먼저 검사해 한 명도 등록하지 않아야 한다. 공백·여러 권한 사이에 섞여 있어도 찾아야 한다.
    @Test
    @DisplayName("시스템 관리자 권한이 뒤쪽 행에 있어도 아무 직원도 등록하지 않고 400으로 거부한다")
    void rejectsWholeImportWith400WhenLaterRowHasSystemAdminRole() throws IOException {
        // given: 정상 행 뒤에 " HR_ADMIN, SYSTEM_ADMIN " 권한 행
        byte[] file = workbookBytes(NEW_HEADERS,
                new String[] {"ok@company.com", "정상", "", "", "", "2024-01-02", "EMPLOYEE"},
                new String[] {"bad@company.com", "권한상승", "", "", "", "2024-01-02", " HR_ADMIN, SYSTEM_ADMIN "});

        // when & then: 400 SYSTEM_ADMIN_ROLE_RESTRICTED, 아무도 등록하지 않음
        assertForbiddenRoles(file);
    }

    // 사번 열 때문에 권한 칸 위치가 다른 예전 양식에서도 검사가 빠지면 안 된다.
    @Test
    @DisplayName("예전 양식의 시스템 관리자 권한도 거부한다")
    void legacyTemplateAlsoRejectsSystemAdminRole() throws IOException {
        // given: 예전 양식, 권한 칸에 SYSTEM_ADMIN
        byte[] file = workbookBytes(LEGACY_HEADERS,
                new String[] {"bad@company.com", "권한상승", "E001", "", "", "", "2024-01-02", "SYSTEM_ADMIN"});

        // when & then: 400 SYSTEM_ADMIN_ROLE_RESTRICTED, 아무도 등록하지 않음
        assertForbiddenRoles(file);
    }

    // 행 수에 한도가 없으면 큰 파일 하나로 서버를 오래 붙잡을 수 있다(사용자 엑셀 등록 과다 행 막기, 커밋 8fed798).
    // 한도를 넘으면 일부만 등록하지 않고 전부 거부해야 다시 올릴 때 중복이 생기지 않는다.
    @Test
    @DisplayName("한 번에 받는 인원을 넘으면 아무도 등록하지 않고 나눠 올리라고 한다")
    void registersNobodyAndAsksToSplitWhenOverRowLimit() throws IOException {
        // given: 한도(2000명)보다 한 명 많은 행
        String[][] rows = new String[EmployeeExcelService.MAX_IMPORT_ROWS + 1][];
        for (int i = 0; i < rows.length; i++) {
            rows[i] = new String[] {"u" + i + "@company.com", "직원", "", "", "", "2024-01-02", ""};
        }
        byte[] file = workbookBytes(NEW_HEADERS, rows);

        // when & then: 입력 오류 "2000명까지", 아무도 등록하지 않음
        assertThatThrownBy(() -> excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file)))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                    assertThat(ex.getMessage()).contains("2000명까지");
                });
        verify(employeeService, never()).create(any());
    }

    // CSV 등을 올리면 POI 런타임 예외로 500 이 났다. 사용자가 고칠 수 있는 입력 오류(400)여야 한다.
    @Test
    @DisplayName("엑셀이 아닌 파일은 서버 오류가 아니라 입력 오류로 알린다")
    void reportsNonExcelFileAsInputErrorNotServerError() {
        // given: CSV 글자
        byte[] notExcel = "이메일,이름\nuser@company.com,홍길동".getBytes(java.nio.charset.StandardCharsets.UTF_8);

        // when & then: INVALID_INPUT
        assertThatThrownBy(() -> excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(notExcel)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
    }

    // 내보낸 파일에는 비밀번호가 걸려 있다(2026-10-30). 그대로 고쳐 올리면 "xlsx 인지 확인" 같은 엉뚱한 안내 대신
    // 암호를 풀고 올리라는 안내가 나와야 한다(여기서 암호를 받아 풀지는 않는다).
    @Test
    @DisplayName("비밀번호가 걸린 파일은 암호를 풀고 올리라고 알린다")
    void asksToRemovePasswordFromProtectedFile() throws Exception {
        // given: 정상 행이 든 엑셀에 비밀번호를 건 파일
        byte[] file = com.company.leave.excel.ExcelEncryption.encrypt(workbookBytes(NEW_HEADERS,
                new String[] {"kim@company.com", "김철수", "개발팀", "", "", "2024-03-02", ""}), "Abc23defGHJk");

        // when & then: INVALID_INPUT, 암호를 풀라는 안내
        assertThatThrownBy(() -> excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file)))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                    assertThat(ex.getMessage()).isEqualTo(EmployeeExcelService.ENCRYPTED_FILE);
                });
        // then: 아무도 등록하지 않았다
        verify(employeeService, never()).create(any());
    }

    // --- 도우미 ---

    /** 시스템 관리자 권한 제한(400)으로 거부되고 아무도 등록되지 않았는지 확인한다. */
    private void assertForbiddenRoles(byte[] file) {
        assertThatThrownBy(() -> excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file)))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.SYSTEM_ADMIN_ROLE_RESTRICTED);
                    assertThat(ex.getErrorCode().status().value()).isEqualTo(400);
                });
        verify(employeeService, never()).create(any());
    }

    /** 서비스에 넘어간 등록 요청을 순서대로 꺼낸다(한 번 이상 불렸어야 한다). */
    // 엑셀에서 이름을 =C6&D6 처럼 수식으로 만든 파일을 올리면, 예전에는 수식 글자 "C6&D6" 가 이름으로 저장되고 수식으로 만든
    // 입사일은 "형식이 아닙니다"로 막혔다(2026-11-24 최종 점검 L2). 엑셀이 저장해 둔 결과를 읽어야 한다.
    @Test
    @DisplayName("수식 칸은 수식 글자가 아니라 엑셀이 저장해 둔 결과로 읽는다")
    void readsCachedResultOfFormulaCells() throws IOException {
        // given: 이름 칸은 =H2&I2 (저장된 결과 "홍길동"), 입사일 칸은 =DATE(2024,3,2) (저장된 결과 날짜, 날짜 서식)
        byte[] file;
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("사용자");
            writeRow(sheet.createRow(0), NEW_HEADERS);
            Row row = sheet.createRow(1);
            writeRow(row, new String[] {"hong@company.com", "", "개발팀", "대리", "", "", ""});
            row.createCell(7).setCellValue("홍");
            row.createCell(8).setCellValue("길동");
            org.apache.poi.ss.usermodel.Cell name = row.getCell(1);
            name.setCellFormula("H2&I2");
            name.setCellValue("홍길동");
            org.apache.poi.ss.usermodel.CellStyle dateStyle = wb.createCellStyle();
            dateStyle.setDataFormat(wb.getCreationHelper().createDataFormat().getFormat("yyyy-mm-dd"));
            org.apache.poi.ss.usermodel.Cell hireDate = row.getCell(5);
            hireDate.setCellFormula("DATE(2024,3,2)");
            hireDate.setCellValue(LocalDate.of(2024, 3, 2));
            hireDate.setCellStyle(dateStyle);
            wb.write(out);
            file = out.toByteArray();
        }

        // when: 일괄 등록
        EmployeeExcelService.ImportResult result = excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file));

        // then: 오류 없이 한 명, 이름은 "홍길동", 입사일은 2024-03-02
        assertThat(result.errors()).isEmpty();
        EmployeeRequests.Create req = createRequests().get(0);
        assertThat(req.name()).isEqualTo("홍길동");
        assertThat(req.hireDate()).isEqualTo(LocalDate.of(2024, 3, 2));
    }

    // 전화번호는 재직자끼리 겹치지 않는다(UI 테스트 S03-03). 같은 파일의 두 줄이 같은 번호면 어느 줄과 겹쳤는지 행 번호로 알린다.
    // 하이픈 위치만 다른 것도 같은 번호이고, 앞줄이 저장된 뒤라 뒷줄만 오류다.
    @Test
    @DisplayName("파일 안에서 전화번호가 같은 뒷줄은 앞줄 행 번호와 함께 오류로 알린다")
    void reportsLaterRowWithSamePhoneInFile() throws IOException {
        // given: 2행과 3행이 하이픈만 다른 같은 번호
        byte[] file = workbookBytes(NEW_HEADERS,
                new String[] {"kim@company.com", "김철수", "개발팀", "", "010-1234-5678", "2024-03-02", ""},
                new String[] {"lee@company.com", "이영희", "개발팀", "", "01012345678", "2024-03-02", ""});

        // when: 일괄 등록
        EmployeeExcelService.ImportResult result = excelService.importFrom(ACTOR_ID, new ByteArrayInputStream(file));

        // then: 2행만 등록, 3행은 "3행: 2행과 전화번호가 같습니다…"
        assertThat(result.created()).isEqualTo(1);
        assertThat(result.errors()).containsExactly(
                "3행: 2행과 전화번호가 같습니다. 전화번호는 재직 중인 사람마다 달라야 합니다.");
        assertThat(createRequests()).singleElement().extracting(EmployeeRequests.Create::email)
                .isEqualTo("kim@company.com");
    }

    private List<EmployeeRequests.Create> createRequests() {
        ArgumentCaptor<EmployeeRequests.Create> captor = ArgumentCaptor.forClass(EmployeeRequests.Create.class);
        verify(employeeService, org.mockito.Mockito.atLeastOnce()).create(captor.capture());
        return captor.getAllValues();
    }

    /** 제목 행과 데이터 행을 모두 글자 칸으로 쓴 xlsx 를 만든다. */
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

    /** 한 행에 값을 왼쪽부터 글자 칸으로 채운다. */
    private static void writeRow(Row row, String[] values) {
        for (int i = 0; i < values.length; i++) {
            row.createCell(i).setCellValue(values[i]);
        }
    }
}
