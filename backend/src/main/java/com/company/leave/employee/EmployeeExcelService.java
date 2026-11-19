package com.company.leave.employee;

import com.company.leave.absence.AbsenceStatusLookup;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.common.validation.PhoneNumber;
import com.company.leave.common.validation.SingleLine;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.dto.EmployeeRequests;
import com.company.leave.employee.dto.EmployeeSearchCondition;
import com.company.leave.excel.ExcelEncryption;
import com.company.leave.position.Position;
import com.company.leave.position.PositionRepository;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.poifs.filesystem.FileMagic;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * 사용자 엑셀 내보내기/가져오기.
 */
@Service
@RequiredArgsConstructor
public class EmployeeExcelService {

    private static final Logger log = LoggerFactory.getLogger(EmployeeExcelService.class);

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final String[] HEADERS =
            {"이메일", "이름", "부서명", "직급", "전화번호", "입사일(YYYY-MM-DD)", "권한", "상태"};
    /** 상태 칸의 휴직(오늘 확정된 휴직 기간 안). 재직·퇴사는 {@link EmployeeStatus#label()} */
    static final String ON_ABSENCE = "휴직";
    /** 부서 경로 구분(내보내기). 가져오기는 "›" 와 ">" 둘 다 받는다 */
    static final String PATH_SEPARATOR = " › ";
    /** 사번 기능 삭제 전 양식: 3번째 열이 "사번". 이 열은 건너뛰고 읽는다. */
    private static final String LEGACY_EMPLOYEE_NO_HEADER = "사번";
    /** 일괄 등록 한 번에 받는 최대 인원(빈 행 제외) */
    static final int MAX_IMPORT_ROWS = 2000;
    /** 파일 안 항목 하나를 풀었을 때 최대 크기. 2000행 시트도 수 MB 라 넉넉하다 */
    private static final long MAX_ENTRY_BYTES = 20L * 1024 * 1024;
    /** 압축 비율 하한(POI 기본값과 같음): 이보다 많이 줄어든 항목은 폭탄으로 본다 */
    private static final double MIN_INFLATE_RATIO = 0.01;
    /** 비밀번호가 걸린 파일을 올렸을 때의 안내 */
    static final String ENCRYPTED_FILE = "비밀번호가 걸린 엑셀 파일은 올릴 수 없습니다. 엑셀에서 파일을 열고 "
            + "파일 › 정보 › 통합 문서 보호 › 암호 설정에서 암호를 지워 저장한 뒤 다시 올려 주세요.";

    private final EmployeeService employeeService;
    private final DepartmentRepository departmentRepository;
    /** 직급 이름 → 직급(V32) */
    private final PositionRepository positionRepository;
    /** 상태 칸의 휴직(오늘 확정된 휴직 기간 안인 직원) */
    private final AbsenceStatusLookup absenceLookup;
    /** 화면 등록과 같은 입력 검사(@Email·@Size 등). 행마다 서비스에 넘기기 전에 확인한다 */
    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
    private final DataFormatter formatter = new DataFormatter();

    /** 현재 사용자 목록을 엑셀로 내보낸다. */
    @Transactional(readOnly = true)
    public byte[] export() {
        var employees = employeeService.search(
                new EmployeeSearchCondition(null, null, null), Pageable.ofSize(10_000));
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("사용자");
            Row header = sheet.createRow(0);
            for (int i = 0; i < HEADERS.length; i++) {
                header.createCell(i).setCellValue(HEADERS[i]);
            }
            int r = 1;
            Map<Long, String> paths = departmentPaths();
            Set<Long> onAbsence = absenceLookup.employeeIdsOnAbsenceToday();
            // 관리 전용 계정(admin)은 내보내지 않는다. 다시 올리면 시스템 관리자 권한 제한에 걸린다
            for (var e : employees.getContent().stream().filter(x -> !x.systemAccount()).toList()) {
                Row row = sheet.createRow(r++);
                row.createCell(0).setCellValue(e.email());
                row.createCell(1).setCellValue(e.name());
                // 부서는 경로로(상위 › 하위): 이름이 같은 부서가 여럿이어도 다시 올리면 같은 부서로 들어간다.
                // 팀장이 여러 팀을 맡으면 쉼표로 함께 적는다(2026-10-23 사용자 결정)
                String departments = e.departmentIds().stream().map(id -> paths.getOrDefault(id, ""))
                        .filter(StringUtils::hasText).collect(Collectors.joining(", "));
                row.createCell(2).setCellValue(StringUtils.hasText(departments) ? departments : orEmpty(e.departmentName()));
                row.createCell(3).setCellValue(orEmpty(e.position()));
                row.createCell(4).setCellValue(orEmpty(e.phone()));
                row.createCell(5).setCellValue(e.hireDate() != null ? e.hireDate().toString() : "");
                // 권한도 쉼표로(예: "인사관리자, 팀장"). 줄이 없으면 사원
                row.createCell(6).setCellValue(e.roles().isEmpty() ? Role.EMPLOYEE.label()
                        : e.roles().stream().map(Role::label).collect(Collectors.joining(", ")));
                // 상태: 재직 · 휴직(오늘 확정된 휴직 기간 안) · 퇴사. 보기 전용이라 가져오기에서는 읽지 않는다
                // (docs/decisions/2026-11-17-leave-of-absence.md 결정 9)
                row.createCell(7).setCellValue(statusLabel(e.status(), onAbsence.contains(e.id())));
            }
            for (int i = 0; i < HEADERS.length; i++) {
                sheet.autoSizeColumn(i);
            }
            wb.write(out);
            return out.toByteArray();
        } catch (IOException ex) {
            // 라이브러리(POI) 원문은 화면에 내보내지 않고 서버 로그에만(자동 작업 L23 과 같은 기준)
            log.error("사용자 엑셀 만들기 실패", ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                    "엑셀 파일을 만들지 못했습니다. 자세한 내용은 서버 로그를 확인하세요.");
        }
    }

    /** 상태 칸: 퇴사가 먼저(퇴사자는 휴직 기록이 남아 있어도 퇴사), 재직 중 오늘 휴직이면 휴직 */
    static String statusLabel(EmployeeStatus status, boolean onAbsenceToday) {
        if (status == EmployeeStatus.RESIGNED) {
            return EmployeeStatus.RESIGNED.label();
        }
        return onAbsenceToday ? ON_ABSENCE : EmployeeStatus.ACTIVE.label();
    }

    /**
     * 엑셀 파일로 사용자를 일괄 등록한다.
     * <p>여기에 @Transactional 을 걸지 않는다: 걸면 행마다 호출하는 {@code employeeService.create()}
     * (@Transactional)가 같은 트랜잭션에 합류해, 한 행이라도 실패하면 트랜잭션이 rollback-only 로
     * 표시되어 커밋 시 전체가 UnexpectedRollbackException 으로 실패한다. 트랜잭션을 두지 않으면
     * 각 create() 가 독립 트랜잭션으로 실행되어, 실패한 행만 롤백되고 나머지는 정상 등록된다.
     * <p>제목 행의 3번째 열이 "사번"인 예전 양식은 그 열을 건너뛰고 읽는다(사번 값은 버림).
     * <p>내보낸 파일 마지막의 "상태" 칸(재직·휴직·퇴사)은 읽지 않는다. 올린 사람은 늘 재직으로 등록된다.
     */
    public ImportResult importFrom(InputStream in) {
        List<String> errors = new ArrayList<>();
        int created = 0;
        int rowNum = 1;
        int shift = 0; // 예전 양식이면 1: 이름 뒤 열을 한 칸씩 밀어 읽는다
        try (Workbook wb = open(in)) {
            // 시트가 하나도 없는 파일은 getSheetAt(0) 이 IllegalArgumentException 으로 500 이었다(오류 분석 M8)
            if (wb.getNumberOfSheets() == 0) {
                throw new BusinessException(ErrorCode.INVALID_INPUT, "엑셀 파일에 시트가 없습니다. 내려받은 양식에 입력해 올려 주세요.");
            }
            Sheet sheet = wb.getSheetAt(0);
            // 금지 권한은 파일 전체를 등록 전에 검사한다. 앞선 정상 행도 저장하지 않고 400으로 거부.
            Row header = sheet.getRow(0);
            int roleColumn = header != null && LEGACY_EMPLOYEE_NO_HEADER.equals(cell(header, 2)) ? 7 : 6;
            int dataRows = 0;
            for (Row row : sheet) {
                if (row.getRowNum() == 0 || !StringUtils.hasText(cell(row, 0))) {
                    continue;
                }
                if (++dataRows > MAX_IMPORT_ROWS) {
                    throw new BusinessException(ErrorCode.INVALID_INPUT,
                            "한 번에 " + MAX_IMPORT_ROWS + "명까지 등록할 수 있습니다. 파일을 나눠서 올려 주세요.");
                }
                String roles = cell(row, roleColumn);
                if (StringUtils.hasText(roles) && Arrays.stream(roles.split(",")).map(String::trim)
                        .anyMatch(t -> Role.SYSTEM_ADMIN.name().equalsIgnoreCase(t) || Role.SYSTEM_ADMIN.label().equals(t))) {
                    throw new BusinessException(ErrorCode.SYSTEM_ADMIN_ROLE_RESTRICTED);
                }
            }
            for (Row row : sheet) {
                if (row.getRowNum() == 0) {
                    shift = LEGACY_EMPLOYEE_NO_HEADER.equals(cell(row, 2)) ? 1 : 0;
                    continue; // header
                }
                rowNum = row.getRowNum() + 1;
                String email = cell(row, 0);
                if (!StringUtils.hasText(email)) {
                    continue; // 빈 행 skip
                }
                try {
                    EmployeeRequests.Create req = new EmployeeRequests.Create(
                            email,
                            cell(row, 1),
                            resolveDepartmentIds(cell(row, 2 + shift)),
                            resolvePositionId(cell(row, 3 + shift)),
                            cell(row, 4 + shift),
                            parseDate(row.getCell(5 + shift)),
                            parseRoles(cell(row, 6 + shift)));
                    validate(req);
                    employeeService.create(req);
                    created++;
                } catch (BusinessException ex) {
                    errors.add(rowNum + "행: " + ex.getMessage());
                } catch (DataIntegrityViolationException ex) {
                    errors.add(rowNum + "행: 이미 등록된 이메일이거나 값이 너무 깁니다.");
                } catch (RuntimeException ex) {
                    // DB·내부 오류 문구(SQL 등)는 화면에 내보내지 않는다
                    log.warn("엑셀 가져오기 {}행 실패", rowNum, ex);
                    errors.add(rowNum + "행: 등록하지 못했습니다. 입력 값을 확인해 주세요.");
                }
            }
        } catch (IOException ex) {
            // 행별 안내(errors)는 우리가 쓴 문구라 그대로 두고, 파일을 읽다 난 라이브러리 원문만 로그로(open() 과 같은 문구)
            log.warn("엑셀 파일 읽기 실패", ex);
            throw new BusinessException(ErrorCode.INVALID_INPUT, "엑셀 파일을 읽을 수 없습니다. .xlsx 파일인지 확인해 주세요.");
        }
        return new ImportResult(created, errors);
    }

    /**
     * 올린 파일을 연다. xlsx 는 zip 이라 5MB 파일도 풀면 수백 MB 가 될 수 있어(압축 폭탄) 압축을 풀 때 크기를 막는다.
     * POI 가 그런 파일이나 xlsx 가 아닌 파일을 만나면 런타임 예외를 던지므로 그것도 입력 오류로 알린다.
     */
    private static Workbook open(InputStream in) throws IOException {
        ZipSecureFile.setMinInflateRatio(MIN_INFLATE_RATIO);
        ZipSecureFile.setMaxEntrySize(MAX_ENTRY_BYTES);
        // 내보내기 파일에는 비밀번호가 걸려 있다(2026-10-30). 그 파일을 고쳐 그대로 올리면 xlsx 가 아니라 옛 오피스 상자(OLE2)라
        // "읽을 수 없습니다"만 보였다. 암호 걸린 파일이면 풀고 올리라고 알린다(여기서 암호를 받아 풀지는 않는다)
        InputStream checked = FileMagic.prepareToCheckMagic(in);
        if (FileMagic.valueOf(checked) == FileMagic.OLE2) {
            if (ExcelEncryption.isEncrypted(checked.readAllBytes())) {
                throw new BusinessException(ErrorCode.INVALID_INPUT, ENCRYPTED_FILE);
            }
            throw new BusinessException(ErrorCode.INVALID_INPUT, "엑셀 파일을 읽을 수 없습니다. .xlsx 파일인지 확인해 주세요.");
        }
        try {
            return new XSSFWorkbook(checked);
        } catch (RuntimeException ex) {
            log.warn("엑셀 파일 열기 실패", ex);
            throw new BusinessException(ErrorCode.INVALID_INPUT, "엑셀 파일을 읽을 수 없습니다. .xlsx 파일인지 확인해 주세요.");
        }
    }

    /**
     * 부서 칸: 쉼표로 여러 부서(팀장이 여러 팀을 맡을 때, 예: "1팀, 2팀"). 사원은 하나만 적는다(서비스가 검사).
     */
    /**
     * 직급 칸: 시스템 설정 › 직급 목록의 이름과 같아야 한다(앞뒤 공백 무시). 비우면 직급 없음.
     * 목록에 없으면 그 줄은 오류(2026-10-27 사용자 결정: 자동으로 목록에 넣지 않는다).
     */
    private Long resolvePositionId(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String name = value.trim();
        return positionRepository.findByName(name)
                .map(Position::getId)
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_INPUT,
                        "등록되지 않은 직급입니다: " + name + " (시스템 설정 › 직급에서 먼저 추가해 주세요)"));
    }

    private List<Long> resolveDepartmentIds(String value) {
        if (!StringUtils.hasText(value)) {
            return List.of();
        }
        return Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .map(this::resolveDepartmentId)
                .toList();
    }

    /**
     * 부서 하나: 이름(그 이름이 하나뿐일 때) 또는 경로("연구소 › 개발팀", "연구소 > 개발팀").
     * 이름이 같은 부서가 여럿이면 아무 데나 넣지 않고 경로로 적어 달라고 알린다.
     */
    private Long resolveDepartmentId(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String text = value.trim();
        if (text.contains("›") || text.contains(">")) {
            String wanted = normalizePath(text);
            return departmentPaths().entrySet().stream()
                    .filter(e -> normalizePath(e.getValue()).equals(wanted))
                    .map(Map.Entry::getKey)
                    .findFirst()
                    .orElseThrow(() -> new BusinessException(ErrorCode.DEPARTMENT_NOT_FOUND,
                            "부서를 찾을 수 없습니다: " + text));
        }
        List<Department> found = departmentRepository.findByName(text);
        if (found.isEmpty()) {
            throw new BusinessException(ErrorCode.DEPARTMENT_NOT_FOUND, "부서를 찾을 수 없습니다: " + text);
        }
        if (found.size() > 1) {
            Map<Long, String> paths = departmentPaths();
            throw new BusinessException(ErrorCode.INVALID_INPUT, "이름이 같은 부서가 여러 개입니다("
                    + found.stream().map(d -> paths.getOrDefault(d.getId(), d.getName()))
                            .collect(Collectors.joining(", "))
                    + "). 부서 칸에 경로로 적어 주세요(예: 연구소 › 개발팀).");
        }
        return found.get(0).getId();
    }

    /** 부서 id → 경로("상위 › 하위"). 상위가 끊기거나 순환이 있어도 멈춘다. */
    private Map<Long, String> departmentPaths() {
        Map<Long, Department> byId = new HashMap<>();
        departmentRepository.findAllByOrderBySortOrderAscNameAsc().forEach(d -> byId.put(d.getId(), d));
        Map<Long, String> paths = new HashMap<>();
        for (Department d : byId.values()) {
            List<String> names = new ArrayList<>();
            Set<Long> seen = new HashSet<>();
            for (Department cur = d; cur != null && seen.add(cur.getId());
                    cur = cur.getParentId() == null ? null : byId.get(cur.getParentId())) {
                names.add(0, cur.getName());
            }
            paths.put(d.getId(), String.join(PATH_SEPARATOR, names));
        }
        return paths;
    }

    private static String normalizePath(String path) {
        return Arrays.stream(path.split("[›>]")).map(String::trim).collect(Collectors.joining("›"));
    }

    /** 화면 등록과 같은 입력 검사. 어긋나면 칸 이름으로 알린다. */
    private void validate(EmployeeRequests.Create req) {
        Set<ConstraintViolation<EmployeeRequests.Create>> violations = validator.validate(req);
        if (violations.isEmpty()) {
            return;
        }
        // 전화번호 형식이 틀리면 그 안내 하나만(30자 넘음·탭은 모두 형식 위반이기도 해서 같은 칸 안내가 겹친다)
        boolean phoneFormat = violations.stream()
                .anyMatch(v -> v.getConstraintDescriptor().getAnnotation() instanceof PhoneNumber);
        String message = violations.stream()
                .filter(v -> !phoneFormat || !"phone".equals(v.getPropertyPath().toString())
                        || v.getConstraintDescriptor().getAnnotation() instanceof PhoneNumber)
                .map(EmployeeExcelService::rowMessage)
                .sorted()
                .distinct()
                .collect(Collectors.joining(", "));
        throw new BusinessException(ErrorCode.INVALID_INPUT, message + ".");
    }

    /** 검사 위반 하나의 행 안내(끝 마침표 없이, 모아서 한 번만 붙인다). */
    private static String rowMessage(ConstraintViolation<?> v) {
        // 셀 안 줄바꿈(Alt+Enter)·탭: "이름에는 줄바꿈이나 탭 같은 … 쓸 수 없습니다" 처럼 칸 이름이 든 검사 문구를 그대로
        // 전화번호 형식도 "010-1234-5678 처럼" 고칠 방법이 든 문구를 그대로
        if (v.getConstraintDescriptor().getAnnotation() instanceof SingleLine
                || v.getConstraintDescriptor().getAnnotation() instanceof PhoneNumber) {
            return v.getMessage().replaceFirst("\\.$", "");
        }
        return switch (v.getPropertyPath().toString()) {
            case "email" -> "이메일 형식이 아닙니다";
            case "name" -> "이름이 비어 있거나 100자를 넘습니다";
            case "phone" -> "전화번호는 30자까지입니다";
            case "hireDate" -> "입사일이 비어 있습니다";
            default -> v.getPropertyPath() + " 값이 올바르지 않습니다";
        };
    }

    /** 입사일 칸: 글자(2024-03-01) 또는 엑셀 날짜 서식 칸. */
    private LocalDate parseDate(Cell c) {
        if (c != null && c.getCellType() == CellType.NUMERIC && DateUtil.isCellDateFormatted(c)) {
            return c.getLocalDateTimeCellValue().toLocalDate();
        }
        String s = c == null ? null : formatter.formatCellValue(c).trim();
        if (!StringUtils.hasText(s)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "입사일이 비어 있습니다.");
        }
        try {
            return LocalDate.parse(s, DATE_FMT);
        } catch (DateTimeParseException ex) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "입사일 형식이 올바르지 않습니다(예: 2024-03-01): " + s);
        }
    }

    /**
     * 권한 칸: 쉼표로 여러 개(EMPLOYEE·TEAM_LEAD·HR_ADMIN 또는 사원·팀장·인사관리자, 예: "인사관리자, 팀장").
     * 비우면 사원. 사원은 줄이 없어 목록에서 뺀다(2026-10-23 매핑 테이블).
     */
    static List<Role> parseRoles(String s) {
        if (!StringUtils.hasText(s)) {
            return List.of();
        }
        return Arrays.stream(s.split(","))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .map(EmployeeExcelService::roleOf)
                .filter(r -> r != Role.EMPLOYEE)
                .distinct()
                .toList();
    }

    private static Role roleOf(String token) {
        for (Role r : Role.values()) {
            if (r.name().equalsIgnoreCase(token) || r.label().equals(token)) {
                return r;
            }
        }
        throw new BusinessException(ErrorCode.INVALID_INPUT, "알 수 없는 권한입니다: " + token);
    }

    private String cell(Row row, int idx) {
        Cell c = row.getCell(idx);
        if (c == null) {
            return null;
        }
        // 화면에 보이는 그대로 읽는다(숫자 칸의 서식, 수식 결과 포함)
        String text = formatter.formatCellValue(c).trim();
        return text.isEmpty() ? null : text;
    }

    private String orEmpty(String s) {
        return s == null ? "" : s;
    }

    public record ImportResult(int created, List<String> errors) {
    }
}
