package com.company.leave.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.audit.domain.AuditLog;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.security.UserPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * 이벤트 로그 기록(AuditService.record): 로그인한 사용자를 처리자로, 로그인 전·배치는 SYSTEM 으로 남기고, 처리자를 직접 줄 수도 있다.
 *
 * <p>저장 전에 모든 칸을 칸 길이에 맞춰 자르고 NUL 문자를 지운다. 예전에는 긴 값이면 INSERT 가 실패해 기록 없이 변경·내려받기가
 * 됐다(SEC-M4). 근거: docs/decisions/2026-10-14-security-review.md M4, docs/developer/developer-reference.html 15-2장.
 * <p>저장·커밋이 실패해도 부르는 쪽으로 던지지 않는다(2026-11-23 정적 점검 L1, 사용자 결정: 기록이 실패해도 요청은 진행).
 * 기록은 따로 연 트랜잭션(REQUIRES_NEW)이라 부르는 쪽 트랜잭션에 영향이 없다.
 * <p>검색 정렬은 AuditServiceSearchTest.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("이벤트 로그 기록")
class AuditServiceRecordTest {

    @Mock private AuditLogRepository repository;

    private AuditService service;

    /** 가짜 저장소를 쓰는 기록 서비스를 만든다. */
    @BeforeEach
    void setUp() {
        service = new AuditService(repository, mock(EmployeeRepository.class));
    }

    /** 다음 테스트에 로그인 정보가 남지 않게 지운다. */
    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    // SEC-M4: 조회 조건을 1000자 넘게 붙인 직원 엑셀 내려받기가 기록 없이 됐다. 표시를 붙인 결과도 한도 안이어야 한다.
    @Test
    @DisplayName("상세가 1000자를 넘으면 잘림 표시를 붙여 1000자 이하로 남긴다")
    void truncatesLongDetailWithMarker() {
        // when: 1100자 넘는 상세로 기록
        service.record("export", "employees", null, "/api/employees/export?pad=" + "A".repeat(1100), true);

        // then: 1000자 이하, 앞부분은 그대로, 끝에 잘림 표시
        String detail = savedLog().getDetail();
        assertThat(detail).hasSizeLessThanOrEqualTo(AuditLog.DETAIL_LENGTH)
                .startsWith("/api/employees/export?pad=AAA")
                .endsWith(AuditService.TRUNCATED_MARK);
    }

    // SEC-M4: 상세만 자르면 0 을 70개 붙인 번호처럼 다른 칸에서 INSERT 가 여전히 실패한다.
    @Test
    @DisplayName("사용자·동작·대상·번호도 칸 길이에 맞춰 자른다")
    void truncatesOtherColumnsToLength() {
        // when: 사용자 150자, 동작·대상 70자, 번호 71자로 기록
        service.record(null, "가".repeat(150), "a".repeat(70), "b".repeat(70), "0".repeat(70) + "2", "상세", false);

        // then: 각 칸은 한도 길이로 잘리고, 짧은 상세는 그대로
        AuditLog log = savedLog();
        assertThat(log.getActorName()).isEqualTo("가".repeat(AuditLog.ACTOR_NAME_LENGTH));
        assertThat(log.getAction()).hasSize(AuditLog.ACTION_LENGTH);
        assertThat(log.getEntityType()).hasSize(AuditLog.ENTITY_TYPE_LENGTH);
        assertThat(log.getEntityId()).hasSize(AuditLog.ENTITY_ID_LENGTH);
        assertThat(log.getDetail()).isEqualTo("상세");
    }

    // SEC-M4: 조회 조건에 %00 을 넣으면 INSERT 가 실패해 기록 없이 내려받을 수 있었다.
    @Test
    @DisplayName("PostgreSQL 이 받지 않는 NUL 문자는 지운다")
    void removesNulCharacters() {
        // when: 상세에 NUL 이 든 기록
        service.record("export", "employees", null, "/api/employees/export?pad=a\0b", true);

        // then: NUL 만 빠지고 나머지는 그대로
        assertThat(savedLog().getDetail()).isEqualTo("/api/employees/export?pad=ab");
    }

    // 이모지는 Java 문자 두 개라 가운데서 자르면 깨진 문자가 남아 화면·DB 에서 문제가 된다.
    @Test
    @DisplayName("자르는 자리가 이모지 가운데면 그 앞에서 자른다")
    void doesNotSplitEmoji() {
        // when & then: 7자로 자를 때 이모지가 걸리면 이모지 앞에서 잘리고, 짧은 값·null 은 그대로
        String cut = AuditService.fit("a".repeat(5) + "😀" + "b".repeat(10), 7, "…");

        assertThat(cut).isEqualTo("aaaaa…");
        assertThat(AuditService.fit("짧은 값", 10, "…")).isEqualTo("짧은 값");
        assertThat(AuditService.fit(null, 10, "…")).isNull();
    }

    // 이벤트 로그의 핵심은 "누가"다. 자동 기록(AuditAspect)은 처리자를 넘기지 않으므로 로그인 정보에서 꺼내야 한다.
    @Test
    @DisplayName("로그인한 사용자를 처리자로 남긴다")
    void recordsLoggedInUserAsActor() {
        // given: 7번 "김인사"로 로그인
        login(7L, "김인사");

        // when: 12번 휴가 승인 기록
        service.record("approve", "leave-requests", "12", "/api/leave-requests/12/approve", true);

        // then: 처리자 7번 김인사와 넘긴 값이 그대로 저장
        AuditLog log = savedLog();
        assertThat(log.getActorId()).isEqualTo(7L);
        assertThat(log.getActorName()).isEqualTo("김인사");
        assertThat(log.getAction()).isEqualTo("approve");
        assertThat(log.getEntityType()).isEqualTo("leave-requests");
        assertThat(log.getEntityId()).isEqualTo("12");
        assertThat(log.getDetail()).isEqualTo("/api/leave-requests/12/approve");
        assertThat(log.isSuccess()).isTrue();
    }

    // 로그인 정보가 없을 때 예외가 나면 배치 작업·로그인 전 요청의 기록이 통째로 빠진다.
    @Test
    @DisplayName("로그인 전이나 배치에서는 SYSTEM으로 남긴다")
    void recordsSystemBeforeLoginOrInBatch() {
        // when: 로그인 정보 없이 기록
        service.record("POST", "leave", null, "배치", false);

        // then: 처리자 번호 없음, 이름 SYSTEM, 실패 그대로
        AuditLog log = savedLog();
        assertThat(log.getActorId()).isNull();
        assertThat(log.getActorName()).isEqualTo("SYSTEM");
        assertThat(log.isSuccess()).isFalse();
    }

    // 로그인 실패·복원처럼 "로그인 정보의 사람"과 "기록할 사람"이 다른 경우가 있다. 넘긴 처리자가 우선이어야 한다.
    @Test
    @DisplayName("처리자를 직접 주면 로그인 사용자와 상관없이 그대로 남긴다")
    void recordsGivenActorRegardlessOfLoggedInUser() {
        // given: 7번 김인사로 로그인된 상태
        login(7L, "김인사");

        // when: 3번 홍길동의 로그인 실패를 직접 처리자로 넘겨 기록
        service.record(3L, "홍길동", "LOGIN", "auth", "3", "로그인 실패", false);

        // then: 처리자는 3번 홍길동
        AuditLog log = savedLog();
        assertThat(log.getActorId()).isEqualTo(3L);
        assertThat(log.getActorName()).isEqualTo("홍길동");
        assertThat(log.getAction()).isEqualTo("LOGIN");
        assertThat(log.isSuccess()).isFalse();
    }

    // 2026-11-23 정적 점검 L1: 올해 이벤트 로그 칸(V39 연도별 칸, DEFAULT 칸 없음)이 없으면 INSERT 가 실패한다. 예전에는 그
    // 예외가 그대로 올라가 로그인 자체가 500 이 됐다. 기록은 부르는 쪽과 다른 트랜잭션(REQUIRES_NEW)이어야 부르는 쪽이
    // rollback-only 가 되지 않고, 예외는 그 트랜잭션 밖에서 잡아야 UnexpectedRollbackException 이 나지 않는다
    @Test
    @DisplayName("저장이 실패해도 예외를 던지지 않고 따로 연 기록 트랜잭션만 되돌린다")
    void swallowsSaveFailureAndRollsBackOnlyItsOwnTransaction() {
        // given: 저장할 때 "칸 없음" DB 오류가 나는 저장소, 실제 트랜잭션 템플릿을 쓰는 운영용 생성자
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(repository.save(any())).thenThrow(
                new DataIntegrityViolationException("no partition of relation \"audit_logs\" found for row"));
        AuditService failing = new AuditService(repository, mock(EmployeeRepository.class), txManager);

        // when & then: 로그인 성공 기록이 저장되지 않아도 예외 없이 돌아온다
        assertThatCode(() -> failing.record(7L, "김인사", "LOGIN", "auth", null, "로그인 성공", true))
                .doesNotThrowAnyException();

        // then: 새 트랜잭션(REQUIRES_NEW)을 열어 저장했고, 그 트랜잭션만 되돌렸다(커밋은 하지 않음)
        verify(txManager).getTransaction(argThat(def ->
                def.getPropagationBehavior() == TransactionDefinition.PROPAGATION_REQUIRES_NEW));
        verify(txManager).rollback(any());
        verify(txManager, never()).commit(any());
    }

    // INSERT 는 save 때 나가지만 제약·연결 문제는 커밋 때 날 수도 있다. 커밋 실패도 부르는 쪽으로 올라가면 안 된다
    @Test
    @DisplayName("기록 트랜잭션을 커밋할 때 실패해도 예외를 던지지 않는다")
    void swallowsCommitFailure() {
        // given: 저장은 되지만 커밋이 실패하는 트랜잭션 관리자
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        doThrow(new TransactionSystemException("커밋 실패")).when(txManager).commit(any());
        AuditService failing = new AuditService(repository, mock(EmployeeRepository.class), txManager);

        // when & then: 로그인 정보 없는 기록(SYSTEM)도 예외 없이 돌아온다
        assertThatCode(() -> failing.record("POST", "leave-requests", "12", "/api/leave-requests", true))
                .doesNotThrowAnyException();

        // then: 저장과 커밋은 시도했다
        verify(repository).save(any());
        verify(txManager).commit(any());
    }

    // --- helpers ---

    /** 주어진 번호·이름의 인사관리자로 로그인한 상태를 만든다. */
    private static void login(Long id, String name) {
        Employee e = Employee.builder().email("hr@company.com").passwordHash("h").name(name)
                .role(Role.HR_ADMIN).build();
        ReflectionTestUtils.setField(e, "id", id);
        UserPrincipal principal = UserPrincipal.from(e);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }

    /** 저장소에 한 번 저장된 기록을 꺼낸다. */
    private AuditLog savedLog() {
        ArgumentCaptor<AuditLog> saved = ArgumentCaptor.forClass(AuditLog.class);
        verify(repository).save(saved.capture());
        return saved.getValue();
    }
}
