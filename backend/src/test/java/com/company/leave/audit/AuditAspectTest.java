package com.company.leave.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import java.util.Map;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.Signature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.HandlerMapping;

/**
 * 상태를 바꾸는 요청(POST/PUT/PATCH/DELETE)의 자동 이벤트 로그: 경로에서 동작(HTTP 메서드나 끝의 행위 동사)·
 * 대상(/api 다음 칸)·id(마지막 숫자 칸)를 뽑아 성공/실패로 남긴다. 상세 칸은 주소가 아니라 한글 설명이다
 * ("사용자 정보 수정", 실패면 이유를 붙임, 2026-10-22 사용자 요청). 인증 경로는 남기지 않고(AuthService 가 따로 남김),
 * 기록 실패는 요청 처리를 막지 않는다.
 *
 * <p>엑셀 내보내기는 2026-10-30부터 POST(본문에 사유)라 변경 요청처럼 남고, 컨트롤러가 넘긴 문구(사유·비밀번호 받는 사람·
 * 조회 조건, {@link AuditNotes})를 상세에 붙인다(docs/decisions/2026-10-30-encrypted-excel-export.md).
 * GET 은 백업 내려받기(와 /export 로 끝나는 GET)만 남긴다(개인정보가 밖으로 나가는 길). 복원은 DB 를 통째로 바꾸므로 여기서
 * 남기지 않고 RestoreService 가 끝난 뒤 직접 남긴다. 인코딩한 경로(/%61pi/…)도 디코딩해 판단하고(SEC-H1), 대상 번호는
 * 경로 변수의 실제 값으로 남긴다(SEC-M4). 서비스가 결과를 자기 줄로 이미 남긴 요청(강제 취소, 휴가·휴직·포상 자가 승인:
 * 그 줄이 저장돼 {@link AuditRequestLine} 표시가 붙은 요청)은 성공 줄을 쓰지 않고, 실패하면 실패 줄을 그대로 남긴다. 근거: CLAUDE.md "Audit log", docs/decisions/2026-10-14-security-review.md,
 * docs/developer/developer-reference.html 15-2장.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("일어난 동작에 대한 이벤트 로그 자동 등록")
class AuditAspectTest {

    @Mock private AuditService auditService;
    @Mock private ProceedingJoinPoint pjp;

    private AuditAspect aspect;

    /** 가짜 기록 서비스를 쓰는 aspect 를 만든다. */
    @BeforeEach
    void setUp() {
        aspect = new AuditAspect(auditService);
    }

    /** 다음 테스트에 요청 정보가 남지 않게 지운다. */
    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    // 기본 규칙: 이벤트 로그 화면은 이 세 값(동작·대상·번호)으로 "누가 무엇을 바꿨는지"를 보여 준다.
    @Test
    @DisplayName("성공한 요청은 HTTP 메서드를 동작으로 대상과 id와 함께 성공으로 남긴다")
    void logsSuccessWithHttpMethodAsActionAndTargetWithId() throws Throwable {
        // given: 20번 직원 수정 요청, 처리 성공
        setRequest("PUT", "/api/employees/20");
        when(pjp.proceed()).thenReturn("결과");

        // when: aspect 를 거쳐 처리
        Object result = aspect.around(pjp);

        // then: 결과는 그대로 돌려주고 PUT·employees·20·성공으로 남긴다
        assertThat(result).isEqualTo("결과");
        verify(auditService).record("PUT", "employees", "20", "사용자 정보 수정", true);
    }

    // 승인·반려는 모두 POST 라 메서드만 남기면 무엇을 했는지 알 수 없다.
    @Test
    @DisplayName("경로 끝의 행위 동사를 동작으로 남긴다")
    void logsTrailingPathVerbAsAction() throws Throwable {
        // given: 12번 휴가 승인 요청
        setRequest("POST", "/api/leave-requests/12/approve");

        // when: aspect 를 거쳐 처리
        aspect.around(pjp);

        // then: 동작은 approve
        verify(auditService).record("approve", "leave-requests", "12", "휴가 승인", true);
    }

    // 촉진 안내 발송을 "생성"으로 보이면 이벤트 로그에서 메일을 보낸 기록을 찾을 수 없다.
    @Test
    @DisplayName("촉진 안내 발송은 생성이 아니라 발송으로 남긴다")
    void logsPromotionNoticeAsSendNotCreate() throws Throwable {
        // given: 촉진 안내 발송 요청
        setRequest("POST", "/api/leave/promotion/send");

        // when: aspect 를 거쳐 처리
        aspect.around(pjp);

        // then: 동작 send, 한글 표시는 "촉진 안내 발송"
        verify(auditService).record("send", "leave", null, "연차 촉진 안내 발송", true);
        assertThat(AuditLabels.action("send")).isEqualTo("촉진 안내 발송");
    }

    // 끝 단어만 보면 휴가 승인과 "취소 요청" 승인이 똑같이 approve 로 남아 구분되지 않는다.
    // 동작은 매칭된 경로 패턴({id})으로 정하므로(SEC-M4) 패턴 끝의 동사에서도 이 규칙이 그대로인지 본다.
    @Test
    @DisplayName("취소 요청의 승인과 반려는 cancel 을 붙인 동작으로 남긴다")
    void logsCancelApproveAndRejectWithCancelPrefix() throws Throwable {
        // when: {id} 패턴에 맞춘 12번 취소 요청 승인, 13번 취소 요청 반려
        setMatchedRequest("POST", "/api/leave-requests/12/cancel/approve", "/api/leave-requests/{id}/cancel/approve",
                Map.of("id", "12"));
        aspect.around(pjp);
        setMatchedRequest("POST", "/api/leave-requests/13/cancel/reject", "/api/leave-requests/{id}/cancel/reject",
                Map.of("id", "13"));
        aspect.around(pjp);

        // then: cancel_approve, cancel_reject 로 남는다
        verify(auditService).record("cancel_approve", "leave-requests", "12",
                "휴가 취소 요청 승인", true);
        verify(auditService).record("cancel_reject", "leave-requests", "13",
                "휴가 취소 요청 반려", true);
    }

    // 끝 단어를 모두 동작으로 보면 "blackouts" 같은 명사가 동작이 된다. 아는 동사만 동작으로 쓴다.
    @Test
    @DisplayName("숫자가 없는 경로는 id 없이 남기고 모르는 끝 단어는 HTTP 메서드로 본다")
    void logsWithoutIdAndFallsBackToHttpMethodForUnknownSuffix() throws Throwable {
        // given: 금지 기간 생성 요청
        setRequest("POST", "/api/policy/blackouts");

        // when: aspect 를 거쳐 처리
        aspect.around(pjp);

        // then: 동작 POST, 대상 policy, 번호 없음
        verify(auditService).record(eq("POST"), eq("policy"), isNull(), eq("금지 기간 등록"), eq(true));
    }

    // 실패한 시도도 관리자가 봐야 한다. 예외를 삼키거나 바꾸면 화면이 받는 오류 응답이 달라진다.
    // 업무 예외가 아니면 원문에 SQL·테이블·제약 이름이 들어 있을 수 있어 종류 이름만 남긴다(2026-11-20 점검 L4).
    // 엑셀 내보내기 실패도 2026-10-30부터 POST 라 같은 길로 남는다.
    @Test
    @DisplayName("업무 예외가 아닌 실패는 예외 종류만 붙여 실패로 남기고 원문은 남기지 않으며 예외를 그대로 던진다")
    void logsFailureWithExceptionTypeOnlyAndRethrows() throws Throwable {
        // given: 5번 부서 삭제가 DB 제약 위반으로 실패, 원문에 SQL 과 제약 이름이 들어 있다
        setRequest("DELETE", "/api/departments/5");
        DataIntegrityViolationException failure = new DataIntegrityViolationException(
                "could not execute statement [ERROR: update or delete on table \"departments\" violates "
                        + "foreign key constraint \"fk_employees_department\"] [delete from departments where id=?]");
        when(pjp.proceed()).thenThrow(failure);

        // when & then: 같은 예외 객체가 그대로 던져진다
        assertThatThrownBy(() -> aspect.around(pjp)).isSameAs(failure);

        // then: 상세는 설명과 예외 종류 이름뿐이고, SQL·테이블·제약 이름은 없다
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(auditService).record(eq("DELETE"), eq("departments"), eq("5"), detail.capture(), eq(false));
        assertThat(detail.getValue()).isEqualTo("부서 삭제 · DataIntegrityViolationException")
                .doesNotContain("departments\"", "fk_employees_department", "delete from");
    }

    // 2026-10-22 사용자 테스트: 상세가 "/api/departments/3 | BusinessException: …"처럼 주소와 예외 이름으로 나와 읽기 어려웠다.
    // 화면에 보인 안내(BusinessException)는 그 문장만 붙인다.
    @Test
    @DisplayName("화면에 보인 안내로 실패하면 설명과 그 안내만 남긴다")
    void logsOnlyDescriptionAndShownMessageForBusinessFailure() throws Throwable {
        // given: 3번 부서 삭제가 "하위 부서가 있어 삭제할 수 없습니다."로 거부
        setMatchedRequest("DELETE", "/api/departments/3", "/api/departments/{id}", Map.of("id", "3"));
        when(pjp.proceed()).thenThrow(new BusinessException(ErrorCode.INVALID_INPUT, "하위 부서가 있어 삭제할 수 없습니다."));

        // when & then: 예외는 그대로 던진다
        assertThatThrownBy(() -> aspect.around(pjp)).isInstanceOf(BusinessException.class);

        // then: "부서 삭제 · 안내 문장", 주소와 예외 이름은 없다
        verify(auditService).record("DELETE", "departments", "3", "부서 삭제 · 하위 부서가 있어 삭제할 수 없습니다.", false);
    }

    // 설명 목록에 없는 새 엔드포인트도 주소 대신 "대상 동작"으로 남아야 한다(목록에 넣는 것을 잊어도 읽을 수 있게).
    @Test
    @DisplayName("설명 목록에 없는 요청은 대상과 동작으로 적는다")
    void describesUnlistedRequestByTargetAndAction() throws Throwable {
        // given: 목록에 없는 공휴일 수정 요청
        setMatchedRequest("PUT", "/api/holidays/9", "/api/holidays/{id}", Map.of("id", "9"));

        // when: aspect 를 거쳐 처리
        aspect.around(pjp);

        // then: "공휴일 수정"
        verify(auditService).record("PUT", "holidays", "9", "공휴일 수정", true);
    }

    // 안내 문장도 길이를 코드가 정하지 않으므로(입력값을 넣는 문장 등) 그대로 넣으면 이벤트 로그가 지저분해지고 칸을 넘는다.
    @Test
    @DisplayName("실패 안내 문장은 300자까지만 남긴다")
    void truncatesFailureMessageTo300Chars() throws Throwable {
        // given: 400자 안내 문장으로 거부되는 요청
        setRequest("PATCH", "/api/employees/1");
        when(pjp.proceed()).thenThrow(new BusinessException(ErrorCode.INVALID_INPUT, "가".repeat(400)));

        // when & then: 예외는 그대로 던진다
        assertThatThrownBy(() -> aspect.around(pjp)).isInstanceOf(BusinessException.class);

        // then: 안내 문장은 앞 300자만 남긴다
        verify(auditService).record("PATCH", "employees", "1",
                "사용자 변경 · " + "가".repeat(300), false);
    }

    // 로그인은 AuthService 가 아이디 가림·차단 기록 한 번 등 규칙에 맞춰 따로 남긴다. 여기서도 남기면 두 번 남고 규칙이 깨진다.
    @Test
    @DisplayName("인증 경로는 성공해도 실패해도 남기지 않는다")
    void skipsAuthPathsOnSuccessAndFailure() throws Throwable {
        // when: 로그인 성공 한 번, 실패 한 번
        setRequest("POST", "/api/auth/login");
        aspect.around(pjp);
        when(pjp.proceed()).thenThrow(new IllegalArgumentException("비밀번호 오류"));

        assertThatThrownBy(() -> aspect.around(pjp)).isInstanceOf(IllegalArgumentException.class);

        // then: 둘 다 기록하지 않는다
        verify(auditService, never()).record(anyString(), any(), any(), any(), anyBoolean());
    }

    // 이벤트 로그는 부가 기능이다. 기록 실패로 이미 저장된 신청이 실패처럼 보이면 사용자가 다시 신청해 중복이 생긴다.
    @Test
    @DisplayName("기록에 실패해도 요청 결과는 그대로 돌려준다")
    void returnsResultEvenWhenLoggingFails() throws Throwable {
        // given: 처리는 성공, 기록은 "DB 끊김"으로 실패
        setRequest("POST", "/api/leave-requests");
        when(pjp.proceed()).thenReturn("저장됨");
        doThrow(new RuntimeException("DB 끊김")).when(auditService)
                .record(anyString(), any(), any(), any(), anyBoolean());

        // when & then: 결과는 그대로 돌려준다
        assertThat(aspect.around(pjp)).isEqualTo("저장됨");
    }

    // 컨트롤러 메서드가 HTTP 요청 없이(다른 코드에서) 불려도 오류 없이 무엇이 불렸는지는 남겨야 한다.
    @Test
    @DisplayName("요청 밖에서 불리면 메서드 이름을 경로로 보고 CALL 로 남긴다")
    void logsMethodNameAsPathWithCallOutsideRequest() throws Throwable {
        // given: 요청 정보가 없는 상태에서 연차 일괄 부여 메서드 호출
        Signature signature = mock(Signature.class);
        when(signature.toShortString()).thenReturn("LeaveAdminController.grantAll(..)");
        when(pjp.getSignature()).thenReturn(signature);

        // when: aspect 를 거쳐 처리
        aspect.around(pjp);

        // then: 동작 CALL, 대상·상세는 메서드 이름
        verify(auditService).record("CALL", "LeaveAdminController.grantAll(..)", null,
                "LeaveAdminController.grantAll(..)", true);
    }

    // --- 엑셀 내보내기(POST)·백업 내려받기, 백업·복원, 인코딩한 경로, 경로 변수 ---

    // 2026-10-30: 내보내기는 POST(본문에 사유)다. 누가 왜(사유)·누구에게 비밀번호를 보내고·어떤 범위를 가져갔는지가 남아야 한다.
    // 컨트롤러가 처리 중에 넘긴 문구(AuditNotes)를 처리가 끝난 뒤 상세에 붙이는지 본다.
    @Test
    @DisplayName("리포트 내보내기는 사유 받는 사람 조회 조건과 함께 export로 남긴다")
    void logsReportExportWithReasonRecipientAndFilters() throws Throwable {
        // given: 리포트 엑셀 내보내기, 처리 중에 컨트롤러가 사유·받는 사람·조회 조건을 넘긴다
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/reports/leave-usage/export");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        when(pjp.proceed()).thenAnswer(inv -> {
            AuditNotes.add(request, "사유: 감사 제출");
            AuditNotes.add(request, "비밀번호 받는 사람 홍길동");
            AuditNotes.add(request, "연도 2026 · 부서 ID 26, 27 · 직원 ID 112");
            return "파일";
        });

        // when: aspect 를 거쳐 처리
        aspect.around(pjp);

        // then: 동작 export, 상세에 사유·받는 사람·조회 조건이 차례로
        verify(auditService).record("export", "reports", null,
                "연차현황표 엑셀 내보내기 · 사유: 감사 제출 · 비밀번호 받는 사람 홍길동 · 연도 2026 · 부서 ID 26, 27 · 직원 ID 112",
                true);
    }

    // 사용자 엑셀에는 전 직원 개인정보가 들어 있어 내려받은 기록이 필요하다. 실시간 신호와 달리 POST 라도 기록은 남긴다.
    @Test
    @DisplayName("사용자 엑셀 내보내기도 남긴다")
    void logsEmployeeExcelExport() throws Throwable {
        // given: 사용자 엑셀 내보내기(POST)
        setRequest("POST", "/api/employees/export");

        // when: aspect 를 거쳐 처리
        aspect.around(pjp);

        // then: export·employees 로 남는다
        verify(auditService).record("export", "employees", null, "사용자 엑셀 내보내기", true);
    }

    // 메일 실패처럼 내려받기가 막혀도 누가 무슨 사유로 시도했는지는 남아야 한다. 실패 이유는 문구 뒤에 붙는다.
    @Test
    @DisplayName("내보내기가 막혀도 넘긴 문구와 실패 이유를 함께 남긴다")
    void logsGivenNoteAndFailureReasonWhenExportIsBlocked() throws Throwable {
        // given: 사유·받는 사람을 넘긴 뒤 메일 실패로 막힌 사용자 엑셀 내보내기
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/employees/export");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        when(pjp.proceed()).thenAnswer(inv -> {
            AuditNotes.add(request, "사유: 인사 감사");
            AuditNotes.add(request, "비밀번호 받는 사람 홍길동");
            throw new BusinessException(ErrorCode.EXPORT_MAIL_FAILED);
        });

        // when & then: 예외는 그대로 던진다
        assertThatThrownBy(() -> aspect.around(pjp)).isInstanceOf(BusinessException.class);

        // then: 문구 뒤에 화면에 보인 안내를 붙여 실패로 남긴다
        verify(auditService).record("export", "employees", null,
                "사용자 엑셀 내보내기 · 사유: 인사 감사 · 비밀번호 받는 사람 홍길동 · "
                        + ErrorCode.EXPORT_MAIL_FAILED.defaultMessage(), false);
    }

    // 백업 파일은 DB 전체다. 어떤 파일을 가져갔는지 이름까지 남긴다.
    @Test
    @DisplayName("백업 파일 내려받기는 파일 이름과 함께 download로 남긴다")
    void logsBackupDownloadWithFileName() throws Throwable {
        // given: 백업 파일 내려받기
        setRequest("GET", "/api/backups/annual_leave_20261008_093000_manual.dump/download");

        // when: GET 용 aspect 를 거쳐 처리
        aspect.aroundGet(pjp);

        // then: 동작 download, 상세에 파일 이름(번호는 없음)
        verify(auditService).record("download", "backups", null,
                "백업 내려받기 · annual_leave_20261008_093000_manual.dump", true);
    }

    // 복원은 이벤트 로그 표까지 백업 시점으로 되돌린다. 복원이 끝난 DB 에 RestoreService 가 직접 남겨야 기록이 살아남는다.
    @Test
    @DisplayName("복원은 자동으로 남기지 않는다 복원이 끝난 뒤 직접 기록한다")
    void skipsRestoreSinceItIsLoggedAfterCompletion() throws Throwable {
        // given: 복원 요청
        setRequest("POST", "/api/backups/annual_leave_20261008_093000_manual.dump/restore");

        // when: aspect 를 거쳐 처리
        aspect.around(pjp);

        // then: 자동 기록은 없다
        verify(auditService, never()).record(anyString(), anyString(), any(), anyString(), anyBoolean());
    }

    // SEC-H1: "%65xport" 는 서버가 export 로 처리하지만 글자 그대로 비교하면 기록 대상에서 빠져 몰래 내려받을 수 있었다.
    @Test
    @DisplayName("경로를 인코딩한 내보내기도 디코딩한 경로로 export로 남긴다")
    void logsEncodedExportPathAsDecodedExport() throws Throwable {
        // given: "e" 를 %65 로 인코딩한 내보내기 경로
        setRequest("POST", "/api/employees/%65xport");

        // when: aspect 를 거쳐 처리
        aspect.around(pjp);

        // then: 디코딩한 경로로 export 기록
        verify(auditService).record("export", "employees", null, "사용자 엑셀 내보내기", true);
    }

    // SEC-H1: 인코딩한 경로로 승인하면 이벤트 로그에 엉뚱한 동작·대상으로 남아 추적할 수 없었다.
    @Test
    @DisplayName("경로를 인코딩한 변경도 디코딩한 경로의 동작과 대상으로 남긴다")
    void logsEncodedChangePathWithDecodedActionAndTarget() throws Throwable {
        // given: "/api" 와 "approve" 의 a 를 %61 로 인코딩한 승인 요청
        setRequest("POST", "/%61pi/leave-requests/5/%61pprove");

        // when: aspect 를 거쳐 처리
        aspect.around(pjp);

        // then: approve·leave-requests·5, 상세도 디코딩한 경로의 설명
        verify(auditService).record("approve", "leave-requests", "5", "휴가 승인", true);
    }

    // 모든 조회를 남기면 화면을 열 때마다 기록이 쌓여 이벤트 로그가 쓸모없어진다.
    @Test
    @DisplayName("내보내기가 아닌 조회는 남기지 않는다")
    void skipsNonExportGet() throws Throwable {
        // given: 직원 목록 조회
        setRequest("GET", "/api/employees");
        when(pjp.proceed()).thenReturn("목록");

        // when & then: 결과는 그대로, 기록은 없다
        assertThat(aspect.aroundGet(pjp)).isEqualTo("목록");

        verify(auditService, never()).record(anyString(), anyString(), any(), anyString(), anyBoolean());
    }

    // SEC-M4: 번호 앞에 0 을 잔뜩 붙이면 번호 칸 길이를 넘어 기록 저장이 실패하면서도 요청은 처리됐다(기록 없는 변경).
    @Test
    @DisplayName("경로 변수의 번호는 숫자로 풀어 남긴다(0 을 잔뜩 붙여도 실제 대상 번호)")
    void parsesPathVariableIdAsNumber() throws Throwable {
        // given: 0 70개 + 2 로 2번 직원 비밀번호 초기화
        String padded = "0".repeat(70) + "2";
        setMatchedRequest("PATCH", "/api/employees/" + padded + "/password", "/api/employees/{id}/password",
                Map.of("id", padded));

        // when: aspect 를 거쳐 처리
        aspect.around(pjp);

        // then: 번호는 실제 대상인 "2", 상세는 한글 설명
        verify(auditService).record("password", "employees", "2", "비밀번호 재설정 메일 발송", true);
    }

    // SEC-M4: 들어온 주소 대신 컨트롤러가 실제로 맞춘 패턴을 기준으로 해야 주소를 꾸며도 동작·대상이 바뀌지 않는다.
    @Test
    @DisplayName("동작·대상은 매칭된 경로 패턴으로 정하고, 숫자가 아닌 경로 변수는 번호로 쓰지 않는다")
    void resolvesActionAndTargetFromMatchedPattern() throws Throwable {
        // given: {fileName} 패턴에 맞춘 백업 내려받기
        setMatchedRequest("GET", "/api/backups/annual_leave_20261008.dump/download", "/api/backups/{fileName}/download",
                Map.of("fileName", "annual_leave_20261008.dump"));

        // when: GET 용 aspect 를 거쳐 처리
        aspect.aroundGet(pjp);

        // then: download·backups, 파일 이름은 번호로 쓰지 않는다
        verify(auditService).record("download", "backups", null,
                "백업 파일 내려받기 · annual_leave_20261008.dump", true);
    }

    // 패턴 기준으로 바꾸면서 경로 변수가 없는 엔드포인트의 기록이 빠지지 않았는지 본다.
    // 또 복원 제외 규칙이 /api/backups 전체를 빼 버리지 않는지(지금 백업은 남는지)도 함께 확인한다.
    @Test
    @DisplayName("경로 변수가 없는 엔드포인트도 지금처럼 남기고 지금 백업은 생성으로 남긴다")
    void logsWithoutPathVariables() throws Throwable {
        // given: 경로 변수 없는 수동 백업
        setMatchedRequest("POST", "/api/backups", "/api/backups", Map.of());

        // when: aspect 를 거쳐 처리
        aspect.around(pjp);

        // then: 예전과 같이 POST·backups, 상세는 "지금 백업"
        verify(auditService).record("POST", "backups", null, "지금 백업", true);
    }

    /** 컨트롤러에 매칭된 요청(Spring 이 넣는 패턴·경로 변수 속성 포함) */
    private static void setMatchedRequest(String method, String uri, String pattern, Map<String, String> vars) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, pattern);
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, vars);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    // 사용자 테스트(S07-10): 강제 취소 한 번에 "취소 요청 · 휴가 취소" 줄과 "강제 취소: … / 사유" 줄이 같이 남아
    // 취소 이벤트까지 따로 일어난 것처럼 보였다. 서비스가 결과 줄을 남긴 요청은 그 줄 하나만 남는다.
    @Test
    @DisplayName("서비스가 강제 취소 줄을 남긴 요청은 일반 취소 요청 줄을 따로 남기지 않는다")
    void skipsRequestLineWhenServiceRecordedForceCancel() throws Throwable {
        // given: 12번 휴가 취소 요청, 처리 중 서비스가 force_cancel 줄을 남기고 표시를 붙인다
        setMatchedRequest("POST", "/api/leave-requests/12/cancel", "/api/leave-requests/{id}/cancel",
                Map.of("id", "12"));
        when(pjp.proceed()).thenAnswer(invocation -> {
            auditService.record("force_cancel", "leave-requests", "12", "강제 취소: 김사원 연차 / 사유: 근태 정정", true);
            AuditRequestLine.replacedByService();
            return "결과";
        });

        // when: aspect 를 거쳐 처리
        aspect.around(pjp);

        // then: force_cancel 한 줄만 있고 cancel 줄은 없다
        verify(auditService).record("force_cancel", "leave-requests", "12", "강제 취소: 김사원 연차 / 사유: 근태 정정", true);
        verify(auditService, never()).record(eq("cancel"), anyString(), any(), anyString(), anyBoolean());
    }

    // 요청 줄을 빼는 것은 성공했을 때만이다. 강제 취소가 실패하면(사유 없음 등) 실패 이유가 남아야 한다.
    @Test
    @DisplayName("강제 취소 요청이 실패하면 표시와 상관없이 실패 줄을 남긴다")
    void logsFailureLineEvenWhenServiceMarkedRequestLine() throws Throwable {
        // given: 12번 휴가 취소 요청이 표시가 붙은 뒤 "강제 취소 사유를 입력해 주세요."로 실패
        setMatchedRequest("POST", "/api/leave-requests/12/cancel", "/api/leave-requests/{id}/cancel",
                Map.of("id", "12"));
        when(pjp.proceed()).thenAnswer(invocation -> {
            AuditRequestLine.replacedByService();
            throw new BusinessException(ErrorCode.INVALID_INPUT, "강제 취소 사유를 입력해 주세요.");
        });

        // when & then: 예외는 그대로 던진다
        assertThatThrownBy(() -> aspect.around(pjp)).isInstanceOf(BusinessException.class);

        // then: 취소 요청 실패 줄과 안내 문장
        verify(auditService).record("cancel", "leave-requests", "12", "휴가 취소 · 강제 취소 사유를 입력해 주세요.", false);
    }

    /** 컨트롤러 매칭 정보 없이 방법·주소만 있는 요청을 지금 요청으로 둔다. */
    private static void setRequest(String method, String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }
}
