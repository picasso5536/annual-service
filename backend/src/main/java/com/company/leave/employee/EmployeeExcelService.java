package com.company.leave.employee;

import com.company.leave.absence.AbsenceStatusLookup;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.common.validation.PhoneNumber;
import com.company.leave.common.validation.PhoneNumbers;
import com.company.leave.common.validation.SingleLine;
import com.company.leave.department.domain.Department;
import com.company.leave.department.repository.DepartmentRepository;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.dto.EmployeeRequests;
import com.company.leave.employee.dto.EmployeeResponse;
import com.company.leave.employee.dto.EmployeeSearchCondition;
import com.company.leave.excel.ExcelEncryption;
import com.company.leave.excel.ExcelLook;
import com.company.leave.position.Position;
import com.company.leave.position.PositionRepository;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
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
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.poifs.filesystem.FileMagic;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * 사용자 엑셀 내보내기/가져오기.
 * <p>내보내기는 연차현황표 엑셀과 같은 모양({@link ExcelLook}): A열·1행은 비우고, 2행 제목 "사용자 목록", 3행 부제와
 * "기준일 · 인원", 4행 안내, 5행 머리줄(B~J열), 6행부터 한 줄에 한 명. 시트 이름은 "사용자".
 * <p>가져오기는 위쪽 {@value #HEADER_SCAN_ROWS}줄 안에서 첫 칸(A~C열)이 "이메일"인 줄을 머리줄로 찾고 그 다음 줄부터 읽는다.
 * 그래서 내보낸 파일(제목 줄 있음, B열부터)과 예전 양식(1행 머리줄, A열부터), 사번 열이 있는 더 예전 양식을 모두 읽는다.
 */
@Service
public class EmployeeExcelService {

    private static final Logger log = LoggerFactory.getLogger(EmployeeExcelService.class);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ISO_LOCAL_DATE;
    static final String EMAIL_HEADER = "이메일";
    static final String STATUS_HEADER = "상태";
    static final String RESIGNED_DATE_HEADER = "퇴사일(YYYY-MM-DD)";
    static final String[] HEADERS = {EMAIL_HEADER, "이름", "부서명", "직급", "전화번호", "입사일(YYYY-MM-DD)", "권한",
            STATUS_HEADER, RESIGNED_DATE_HEADER};
    static final String SHEET_NAME = "사용자";
    static final String TITLE = "사용자 목록";
    static final String NOTE = "* 이 파일은 고쳐서 엑셀 등록에 그대로 올릴 수 있습니다(파일 비밀번호를 지워 저장한 뒤). "
            + "상태가 퇴사인 줄은 퇴사자로 등록되고 계정 안내 메일이 가지 않습니다. 퇴사일이 비면 올린 날로 합니다.";
    /** 내보내기 머리줄 위치(0부터): 2행 제목, 3행 부제·기준일, 4행 안내, 5행 머리줄 */
    static final int HEADER_ROW = 4;
    /** 가져오기가 머리줄을 찾는 위쪽 줄 수와 첫 칸 범위(A~C열) */
    static final int HEADER_SCAN_ROWS = 10;
    private static final int HEADER_SCAN_COLS = 3;
    static final String HEADER_NOT_FOUND = "머리글 줄(이메일 · 이름 · 부서명 …)을 찾을 수 없습니다. 내려받은 양식처럼 첫 칸이 "
            + "\"이메일\"인 머리글 줄을 위쪽 " + HEADER_SCAN_ROWS + "줄 안에 두고 올려 주세요.";
    /** 상태 칸의 휴직(오늘 확정된 휴직 기간 안). 재직·퇴사는 {@link EmployeeStatus#label()} */
    static final String ON_ABSENCE = "휴직";
    /** 가져오기에서 휴직으로 적힌 줄(재직으로 등록)이 있을 때의 안내 */
    static final String ABSENCE_NOTICE = "휴직으로 적힌 %d명은 재직으로 등록했습니다. 휴직 기간은 휴직 관리에서 따로 등록해 주세요.";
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
    /** 열 너비(글자 수) 기본값과 상한. 한글은 autoSizeColumn 이 좁게 잡아 글자 폭을 어림해 정한다 */
    private static final double[] MIN_WIDTHS = {24, 10, 16, 9, 15, 20, 12, 8, 20};
    private static final double MAX_WIDTH = 60;

    private final EmployeeService employeeService;
    private final DepartmentRepository departmentRepository;
    /** 직급 이름 → 직급(V32) */
    private final PositionRepository positionRepository;
    /** 상태 칸의 휴직(오늘 확정된 휴직 기간 안인 직원) */
    private final AbsenceStatusLookup absenceLookup;
    /** 내보내기 기준일(서울 날짜) */
    private final Clock clock;
    /** 화면 등록과 같은 입력 검사(@Email·@Size 등). 행마다 서비스에 넘기기 전에 확인한다 */
    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
    /** 칸 글자 읽기. 수식 칸은 엑셀이 저장해 둔 결과를 읽는다({@link #cachedValueFormatter}) */
    private final DataFormatter formatter = cachedValueFormatter();

    @Autowired
    public EmployeeExcelService(EmployeeService employeeService, DepartmentRepository departmentRepository,
                                PositionRepository positionRepository, AbsenceStatusLookup absenceLookup) {
        this(employeeService, departmentRepository, positionRepository, absenceLookup, Clock.system(SEOUL));
    }

    public EmployeeExcelService(EmployeeService employeeService, DepartmentRepository departmentRepository,
                                PositionRepository positionRepository, AbsenceStatusLookup absenceLookup, Clock clock) {
        this.employeeService = employeeService;
        this.departmentRepository = departmentRepository;
        this.positionRepository = positionRepository;
        this.absenceLookup = absenceLookup;
        this.clock = clock;
    }

    /** 현재 사용자 목록을 엑셀로 내보낸다. */
    @Transactional(readOnly = true)
    public byte[] export() {
        var employees = employeeService.search(
                new EmployeeSearchCondition(null, null, null), Pageable.ofSize(10_000));
        // 관리 전용 계정(admin)은 내보내지 않는다. 다시 올리면 시스템 관리자 권한 제한에 걸린다
        List<EmployeeResponse> rows = employees.getContent().stream().filter(x -> !x.systemAccount()).toList();
        Map<Long, String> paths = departmentPaths();
        Set<Long> onAbsence = absenceLookup.employeeIdsOnAbsenceToday();
        Map<Long, LocalDate> resignedDates = employeeService.resignedDates(rows.stream()
                .filter(e -> e.status() == EmployeeStatus.RESIGNED).map(EmployeeResponse::id).toList());
        LocalDate today = LocalDate.now(clock);
        int first = ExcelLook.FIRST_COL;
        int lastCol = first + HEADERS.length - 1;
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ExcelLook look = new ExcelLook(wb);
            Sheet sheet = wb.createSheet(SHEET_NAME);
            look.top(sheet, TITLE, lastCol, "기준일: " + today + "   인원: " + rows.size() + "명");
            ExcelLook.styled(ExcelLook.row(sheet, ExcelLook.AFTER_TOP_ROW, ExcelLook.ROW_HEIGHT).createCell(first),
                    look.note()).setCellValue(NOTE);
            Row header = ExcelLook.row(sheet, HEADER_ROW, ExcelLook.HEADER_HEIGHT);
            for (int i = 0; i < HEADERS.length; i++) {
                ExcelLook.styled(header.createCell(first + i), look.header()).setCellValue(HEADERS[i]);
            }
            List<String[]> texts = new ArrayList<>();
            int r = HEADER_ROW + 1;
            for (int n = 0; n < rows.size(); n++, r++) {
                EmployeeResponse e = rows.get(n);
                boolean band = n % 2 == 1;
                Row row = ExcelLook.row(sheet, r, ExcelLook.ROW_HEIGHT);
                // 부서는 경로로(상위 › 하위): 이름이 같은 부서가 여럿이어도 다시 올리면 같은 부서로 들어간다.
                // 팀장이 여러 팀을 맡으면 쉼표로 함께 적는다(2026-10-23 사용자 결정)
                String departments = e.departmentIds().stream().map(id -> paths.getOrDefault(id, ""))
                        .filter(StringUtils::hasText).collect(Collectors.joining(", "));
                // 권한도 쉼표로(예: "인사관리자, 팀장"). 줄이 없으면 사원
                String roles = e.roles().isEmpty() ? Role.EMPLOYEE.label()
                        : e.roles().stream().map(Role::label).collect(Collectors.joining(", "));
                // 상태: 재직 · 휴직(오늘 확정된 휴직 기간 안) · 퇴사. 퇴사일은 퇴사자만
                // (docs/decisions/2026-11-17-leave-of-absence.md 결정 9)
                String[] values = {e.email(), e.name(),
                        StringUtils.hasText(departments) ? departments : orEmpty(e.departmentName()),
                        orEmpty(e.position()), orEmpty(e.phone()), null, roles,
                        statusLabel(e.status(), onAbsence.contains(e.id())), null};
                CellStyle[] styles = {look.textLeft(band, false), look.name(band, false), look.textLeft(band, false),
                        look.text(band, false), look.text(band, false), look.date(band, false),
                        look.text(band, false), look.text(band, false), look.date(band, false)};
                for (int i = 0; i < values.length; i++) {
                    Cell cell = ExcelLook.styled(row.createCell(first + i), styles[i]);
                    if (values[i] != null) {
                        cell.setCellValue(values[i]);
                    }
                }
                // 날짜는 연차현황표처럼 날짜 값(yyyy-mm-dd 서식). 가져오기는 날짜 칸과 글자를 모두 읽는다
                if (e.hireDate() != null) {
                    row.getCell(first + 5).setCellValue(e.hireDate());
                }
                LocalDate resignedDate = resignedDates.get(e.id());
                if (e.status() == EmployeeStatus.RESIGNED && resignedDate != null) {
                    row.getCell(first + 8).setCellValue(resignedDate);
                }
                texts.add(values);
            }
            int last = Math.max(r - 1, HEADER_ROW);
            look.outline(sheet, HEADER_ROW, last, first, lastCol);
            ExcelLook.width(sheet, 0, ExcelLook.MARGIN_WIDTH);
            for (int i = 0; i < HEADERS.length; i++) {
                final int col = i;
                double widest = texts.stream().map(v -> v[col]).filter(StringUtils::hasText)
                        .mapToDouble(ExcelLook::displayWidth).max().orElse(0);
                double wanted = Math.max(widest, ExcelLook.displayWidth(HEADERS[i])) + 2;
                ExcelLook.width(sheet, first + i, Math.min(MAX_WIDTH, Math.max(MIN_WIDTHS[i], wanted)));
            }
            // 틀 고정·자동 필터는 걸지 않는다(연차현황표와 같음). 인쇄하면 쪽마다 머리줄을 다시 찍는다
            ExcelLook.page(wb, sheet, lastCol, last, 1);
            sheet.setRepeatingRows(new CellRangeAddress(HEADER_ROW, HEADER_ROW, -1, -1));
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
     * 엑셀 파일로 사용자를 일괄 등록한다. actorId 는 올린 관리자(퇴사 줄의 퇴사 처리에 넘긴다).
     * <p>여기에 @Transactional 을 걸지 않는다: 걸면 행마다 호출하는 {@code employeeService.create()}
     * (@Transactional)가 같은 트랜잭션에 합류해, 한 행이라도 실패하면 트랜잭션이 rollback-only 로
     * 표시되어 커밋 시 전체가 UnexpectedRollbackException 으로 실패한다. 트랜잭션을 두지 않으면
     * 각 create() 가 독립 트랜잭션으로 실행되어, 실패한 행만 롤백되고 나머지는 정상 등록된다.
     * <p>머리줄의 3번째 열이 "사번"인 예전 양식은 그 열을 건너뛰고 읽는다(사번 값은 버림).
     * <p>"상태" 칸(머리줄에 있을 때만): 비거나 재직이면 재직, 휴직이면 재직으로 등록하고 안내 한 줄, 퇴사면 퇴사자로 등록
     * ({@link EmployeeService#createResigned}: 퇴사일 칸이 비면 오늘, 계정 안내 메일 없음). 그 밖의 값은 그 줄 오류.
     * 오류의 행 번호는 엑셀에 보이는 행 번호다.
     */
    public ImportResult importFrom(Long actorId, InputStream in) {
        List<String> errors = new ArrayList<>();
        int created = 0;
        int resigned = 0;
        int absent = 0;
        int rowNum = 1;
        // 이 파일에서 재직으로 등록한 줄의 전화번호(숫자만) → 행 번호. 파일 안에서 같은 번호인 줄을 그 행 번호와 함께 알린다
        // (서버도 이미 등록된 재직자와 비교하지만, 같은 파일의 앞줄과 겹친 것은 어느 줄인지 보이게)
        Map<String, Integer> activePhoneRows = new HashMap<>();
        try (Workbook wb = open(in)) {
            // 시트가 하나도 없는 파일은 getSheetAt(0) 이 IllegalArgumentException 으로 500 이었다(오류 분석 M8)
            if (wb.getNumberOfSheets() == 0) {
                throw new BusinessException(ErrorCode.INVALID_INPUT, "엑셀 파일에 시트가 없습니다. 내려받은 양식에 입력해 올려 주세요.");
            }
            Sheet sheet = wb.getSheetAt(0);
            Layout layout = findLayout(sheet);
            // 금지 권한은 파일 전체를 등록 전에 검사한다. 앞선 정상 행도 저장하지 않고 400으로 거부.
            // 머리줄 위(제목·안내 줄)는 읽지 않는다: 제목에 "시스템관리자" 같은 글이 있어도 자료로 보지 않는다
            int dataRows = 0;
            for (Row row : sheet) {
                if (row.getRowNum() <= layout.headerRow() || !StringUtils.hasText(cell(row, layout.col(0)))) {
                    continue;
                }
                if (++dataRows > MAX_IMPORT_ROWS) {
                    throw new BusinessException(ErrorCode.INVALID_INPUT,
                            "한 번에 " + MAX_IMPORT_ROWS + "명까지 등록할 수 있습니다. 파일을 나눠서 올려 주세요.");
                }
                String roles = cell(row, layout.col(6));
                if (StringUtils.hasText(roles) && Arrays.stream(roles.split(",")).map(String::trim)
                        .anyMatch(t -> Role.SYSTEM_ADMIN.name().equalsIgnoreCase(t) || Role.SYSTEM_ADMIN.label().equals(t))) {
                    throw new BusinessException(ErrorCode.SYSTEM_ADMIN_ROLE_RESTRICTED);
                }
            }
            for (Row row : sheet) {
                if (row.getRowNum() <= layout.headerRow()) {
                    continue; // 제목·안내·머리줄
                }
                rowNum = row.getRowNum() + 1;
                String email = cell(row, layout.col(0));
                if (!StringUtils.hasText(email)) {
                    continue; // 빈 행 skip
                }
                try {
                    EmployeeRequests.Create req = new EmployeeRequests.Create(
                            email,
                            cell(row, layout.col(1)),
                            resolveDepartmentIds(cell(row, layout.col(2))),
                            resolvePositionId(cell(row, layout.col(3))),
                            cell(row, layout.col(4)),
                            parseDate(row.getCell(layout.col(5)), "입사일", true),
                            parseRoles(cell(row, layout.col(6))));
                    String status = layout.statusCol() < 0 ? null : cell(row, layout.statusCol());
                    LocalDate resignedDate = layout.resignedDateCol() < 0 ? null
                            : parseDate(row.getCell(layout.resignedDateCol()), "퇴사일", false);
                    boolean resign = isResigned(status);
                    if (!resign && resignedDate != null) {
                        throw new BusinessException(ErrorCode.INVALID_INPUT, "퇴사일은 상태가 퇴사인 줄에만 적습니다.");
                    }
                    validate(req);
                    String phoneDigits = PhoneNumbers.digits(req.phone());
                    if (resign) {
                        employeeService.createResigned(actorId, req, resignedDate);
                        resigned++;
                    } else {
                        Integer samePhoneRow = phoneDigits.isEmpty() ? null : activePhoneRows.get(phoneDigits);
                        if (samePhoneRow != null) {
                            throw new BusinessException(ErrorCode.PHONE_DUPLICATED,
                                    samePhoneRow + "행과 전화번호가 같습니다. 전화번호는 재직 중인 사람마다 달라야 합니다.");
                        }
                        employeeService.create(req);
                        if (!phoneDigits.isEmpty()) {
                            activePhoneRows.put(phoneDigits, rowNum);
                        }
                        if (ON_ABSENCE.equals(status)) {
                            absent++;
                        }
                    }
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
        List<String> notices = absent > 0 ? List.of(ABSENCE_NOTICE.formatted(absent)) : List.of();
        return new ImportResult(created, resigned, errors, notices);
    }

    /**
     * 머리줄 찾기: 위쪽 {@value #HEADER_SCAN_ROWS}줄, A~C열에서 글자가 "이메일"인 첫 칸. 그 칸이 첫 열이다.
     * 상태·퇴사일 칸은 머리줄에 그 이름이 있을 때만 읽는다(예전 파일·직접 만든 파일의 다른 열을 잘못 읽지 않게).
     */
    private Layout findLayout(Sheet sheet) {
        for (int r = 0; r < HEADER_SCAN_ROWS; r++) {
            Row row = sheet.getRow(r);
            if (row == null) {
                continue;
            }
            for (int c = 0; c < HEADER_SCAN_COLS; c++) {
                if (!EMAIL_HEADER.equals(cell(row, c))) {
                    continue;
                }
                int shift = LEGACY_EMPLOYEE_NO_HEADER.equals(cell(row, c + 2)) ? 1 : 0;
                int statusCol = c + 7 + shift;
                int resignedCol = c + 8 + shift;
                return new Layout(r, c, shift,
                        STATUS_HEADER.equals(cell(row, statusCol)) ? statusCol : -1,
                        headerStartsWith(cell(row, resignedCol), "퇴사일") ? resignedCol : -1);
            }
        }
        throw new BusinessException(ErrorCode.INVALID_INPUT, HEADER_NOT_FOUND);
    }

    private static boolean headerStartsWith(String text, String prefix) {
        return text != null && text.startsWith(prefix);
    }

    /**
     * 읽을 위치. 칸 번호 i(0 이메일 … 6 권한)는 첫 열(base)에서 세고, 예전 사번 양식이면 부서명부터 한 칸씩 민다.
     * statusCol·resignedDateCol 은 없으면 -1.
     */
    private record Layout(int headerRow, int base, int shift, int statusCol, int resignedDateCol) {
        int col(int i) {
            return base + i + (i >= 2 ? shift : 0);
        }
    }

    /** 상태 칸: 비거나 재직·휴직이면 재직(false), 퇴사면 true. 그 밖의 값은 오류 */
    private static boolean isResigned(String status) {
        if (!StringUtils.hasText(status) || EmployeeStatus.ACTIVE.label().equals(status) || ON_ABSENCE.equals(status)) {
            return false;
        }
        if (EmployeeStatus.RESIGNED.label().equals(status)) {
            return true;
        }
        throw new BusinessException(ErrorCode.INVALID_INPUT,
                "알 수 없는 상태입니다: " + status + " (재직 · 휴직 · 퇴사 중 하나를 적거나 비워 두세요)");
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
     * 직급 칸: 시스템 관리 › 직급 목록의 이름과 같아야 한다(앞뒤 공백 무시). 비우면 직급 없음.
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
                        "등록되지 않은 직급입니다: " + name + " (시스템 관리 › 직급에서 먼저 추가해 주세요)"));
    }

    /**
     * 부서 칸: 쉼표로 여러 부서(팀장이 여러 팀을 맡을 때, 예: "1팀, 2팀"). 사원은 하나만 적는다(서비스가 검사).
     */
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
        // 전화번호 형식도 "010-1234-5678 또는 01012345678처럼" 고칠 방법이 든 문구를 그대로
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

    /**
     * 날짜 칸(입사일·퇴사일): 글자(2024-03-01) 또는 엑셀 날짜 서식 칸. required 가 아니면 빈 칸은 null.
     * 수식 칸은 저장된 결과로 본다(결과가 날짜 서식 숫자면 날짜 칸처럼 읽는다).
     */
    private LocalDate parseDate(Cell c, String label, boolean required) {
        CellType type = c == null ? null
                : c.getCellType() == CellType.FORMULA ? c.getCachedFormulaResultType() : c.getCellType();
        if (type == CellType.NUMERIC && DateUtil.isCellDateFormatted(c)) {
            return c.getLocalDateTimeCellValue().toLocalDate();
        }
        String s = c == null ? null : formatter.formatCellValue(c).trim();
        if (!StringUtils.hasText(s)) {
            if (!required) {
                return null;
            }
            throw new BusinessException(ErrorCode.INVALID_INPUT, label + "이 비어 있습니다.");
        }
        try {
            return LocalDate.parse(s, DATE_FMT);
        } catch (DateTimeParseException ex) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, label + " 형식이 올바르지 않습니다(예: 2024-03-01): " + s);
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
        // 화면에 보이는 그대로 읽는다(숫자 칸은 서식대로, 수식 칸은 엑셀이 저장해 둔 결과)
        String text = formatter.formatCellValue(c).trim();
        return text.isEmpty() ? null : text;
    }

    /**
     * 수식 칸을 수식 글자(C6&amp;D6)가 아니라 엑셀이 저장해 둔 결과로 읽는 서식기. 이 설정이 없으면 POI 는 수식 칸에 수식 문자열을
     * 돌려줘서, 이름 칸이 =C6&amp;D6 이면 "C6&amp;D6" 가 이름으로 저장됐다(2026-11-24 최종 점검 L2). 수식을 다시 계산하지는
     * 않는다: 엑셀에서 저장한 파일에는 결과가 함께 들어 있고, 계산기를 돌리면 다른 시트·외부 참조에서 실패할 수 있다.
     */
    static DataFormatter cachedValueFormatter() {
        DataFormatter f = new DataFormatter();
        f.setUseCachedValuesForFormulaCells(true);
        return f;
    }

    private String orEmpty(String s) {
        return s == null ? "" : s;
    }

    /**
     * 일괄 등록 결과. created 는 등록한 사람 전부(퇴사자로 등록한 resigned 명 포함), errors 는 "N행: 이유",
     * notices 는 등록은 됐지만 알릴 것(휴직으로 적힌 줄을 재직으로 등록함 등).
     */
    public record ImportResult(int created, int resigned, List<String> errors, List<String> notices) {
    }
}
