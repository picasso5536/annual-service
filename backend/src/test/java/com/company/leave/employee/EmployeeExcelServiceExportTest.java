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
import com.company.leave.position.Position;
import com.company.leave.position.PositionRepository;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Workbook;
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
 * 사용자 엑셀 내보내기({@link EmployeeExcelService}). 내보낸 파일을 그대로 다시 올릴 수 있어야 하므로 제목 행은 새 가져오기 양식과 같다.
 * <p>지키는 규칙: 사번 열은 없음, 동시 소속 부서와 겸직 권한은 한 칸에 쉼표로, 부서는 경로로 쓴다(이름이 같은 부서가 있어도
 * 다시 올리면 같은 부서로 들어가게), 관리 전용 계정(admin)은 넣지 않는다. 끝에 보기 전용 "상태" 칸(재직·휴직·퇴사,
 * docs/decisions/2026-11-17-leave-of-absence.md 결정 9; 가져오기는 이 칸을 읽지 않는다).
 * <p>근거: docs/policy/policy-overview.md 14장(계정과 보안).
 * <p>일괄 등록은 EmployeeExcelServiceImportTest.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("사용자 엑셀 내보내기")
class EmployeeExcelServiceExportTest {

    private static final String[] NEW_HEADERS =
            {"이메일", "이름", "부서명", "직급", "전화번호", "입사일(YYYY-MM-DD)", "권한", "상태"};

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

    /** 이름이 하나뿐인 "개발팀"(id 2) 부서와 "대리"(id 5) 직급을 기본으로 찾을 수 있게 둔다. */
    @BeforeEach
    void setUp() {
        excelService = new EmployeeExcelService(employeeService, departmentRepository, positionRepository,
                absenceLookup);
        Department devTeam = new Department("개발팀", null, 0);
        ReflectionTestUtils.setField(devTeam, "id", 2L);
        lenient().when(departmentRepository.findByName("개발팀")).thenReturn(List.of(devTeam));
        Position assistantManager = new Position("대리", 0);
        ReflectionTestUtils.setField(assistantManager, "id", 5L);
        lenient().when(positionRepository.findByName("대리")).thenReturn(Optional.of(assistantManager));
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
        try (Workbook wb = new XSSFWorkbook(new ByteArrayInputStream(excelService.export()))) {
            Row row = wb.getSheetAt(0).getRow(1);
            assertThat(row.getCell(2).getStringCellValue()).isEqualTo("1팀, 2팀");
            assertThat(row.getCell(6).getStringCellValue()).isEqualTo("인사관리자, 팀장");
        }
    }

    // 내보낸 파일을 그대로 다시 올릴 수 있어야 하므로, 내보내기 제목 행은 새 가져오기 양식과 같아야 한다.
    @Test
    @DisplayName("내보내기 양식에는 사번 열이 없다")
    void exportTemplateHasNoEmployeeNumberColumn() throws IOException {
        // given: 직원 한 명
        when(employeeService.search(any(), any())).thenReturn(new PageImpl<>(List.of(
                new EmployeeResponse(1L, "kim@company.com", "김철수", 2L, "개발팀", List.of(2L), null, "대리", "010-1111-2222",
                        LocalDate.of(2024, 3, 2), EmployeeStatus.ACTIVE, Role.EMPLOYEE, List.of(), false))));

        // when: 내보내기
        byte[] exported = excelService.export();

        // then: 제목 행이 새 양식과 같고, 3번째 칸이 부서
        try (Workbook wb = new XSSFWorkbook(new ByteArrayInputStream(exported))) {
            Row header = wb.getSheetAt(0).getRow(0);
            List<String> headers = new ArrayList<>();
            header.forEach(c -> headers.add(c.getStringCellValue()));
            assertThat(headers).containsExactly(NEW_HEADERS);
            assertThat(wb.getSheetAt(0).getRow(1).getCell(2).getStringCellValue()).isEqualTo("개발팀");
        }
    }

    // admin 은 사용자 엑셀에서 빠진다(정책 14장). 넣으면 그 파일을 다시 올릴 때 시스템 관리자 권한 제한에 걸린다.
    @Test
    @DisplayName("내보내기에는 관리 전용 계정을 넣지 않는다")
    void exportExcludesSystemAccount() throws IOException {
        // given: 관리 전용 계정과 일반 직원
        when(employeeService.search(any(), any())).thenReturn(new PageImpl<>(List.of(
                new EmployeeResponse(1L, "admin", "시스템관리자", 2L, "연구소", List.of(2L), null, null, null,
                        LocalDate.of(2023, 10, 6), EmployeeStatus.ACTIVE, Role.SYSTEM_ADMIN,
                        List.of(Role.SYSTEM_ADMIN), true),
                new EmployeeResponse(2L, "kim@company.com", "김철수", 2L, "개발팀", List.of(2L), null, "대리", null,
                        LocalDate.of(2024, 3, 2), EmployeeStatus.ACTIVE, Role.EMPLOYEE, List.of(), false))));

        // when & then: 제목 행 아래에 일반 직원 한 줄만 있다
        try (Workbook wb = new XSSFWorkbook(new ByteArrayInputStream(excelService.export()))) {
            assertThat(wb.getSheetAt(0).getLastRowNum()).isEqualTo(1);
            assertThat(wb.getSheetAt(0).getRow(1).getCell(0).getStringCellValue()).isEqualTo("kim@company.com");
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
                new EmployeeResponse(1L, "kim@company.com", "김철수", 2L, "개발팀", List.of(2L), null, "대리", null,
                        LocalDate.of(2024, 3, 2), EmployeeStatus.ACTIVE, Role.EMPLOYEE, List.of(), false))));

        // when & then: 부서 칸이 "연구소 › 개발팀"
        try (Workbook wb = new XSSFWorkbook(new ByteArrayInputStream(excelService.export()))) {
            assertThat(wb.getSheetAt(0).getRow(1).getCell(2).getStringCellValue()).isEqualTo("연구소 › 개발팀");
        }
    }

    // 휴직은 직원 상태가 아니라 기간 기록이라(휴직 결정 1), 상태 칸은 오늘 확정된 휴직 기간 안인지로 정한다.
    // 퇴사자는 휴직 기록이 남아 있어도 퇴사가 먼저다.
    @Test
    @DisplayName("상태 칸은 재직 휴직 퇴사를 쓰고 퇴사가 휴직보다 먼저다")
    void statusColumnShowsActiveOnAbsenceAndResigned() throws IOException {
        // given: 재직자, 오늘 휴직 중인 재직자, 휴직 기록이 오늘에 걸친 퇴사자
        when(employeeService.search(any(), any())).thenReturn(new PageImpl<>(List.of(
                employee(1L, "kim@company.com", EmployeeStatus.ACTIVE),
                employee(2L, "lee@company.com", EmployeeStatus.ACTIVE),
                employee(3L, "park@company.com", EmployeeStatus.RESIGNED))));
        when(absenceLookup.employeeIdsOnAbsenceToday()).thenReturn(Set.of(2L, 3L));

        // when & then: 상태 칸(8번째)이 재직 · 휴직 · 퇴사
        try (Workbook wb = new XSSFWorkbook(new ByteArrayInputStream(excelService.export()))) {
            assertThat(wb.getSheetAt(0).getRow(1).getCell(7).getStringCellValue()).isEqualTo("재직");
            assertThat(wb.getSheetAt(0).getRow(2).getCell(7).getStringCellValue()).isEqualTo("휴직");
            assertThat(wb.getSheetAt(0).getRow(3).getCell(7).getStringCellValue()).isEqualTo("퇴사");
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
}
