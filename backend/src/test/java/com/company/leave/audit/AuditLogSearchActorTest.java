package com.company.leave.audit;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_MOCKS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.company.leave.audit.domain.AuditLog;
import com.company.leave.employee.repository.EmployeeText;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Root;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 이벤트 로그 검색어의 사용자·상세. 처리자 이름(actor_name)과 상세(detail)는 암호문이라(V33·V34) DB 에서 글자로 찾을 수 없다.
 * 그래서 이름·이메일이 맞는 직원을 자바에서 고른 뒤 그 직원 ID(actor_id)로 찾고, 상세는 찾지 않는다.
 * 그 직원 계정에 대한 로그인 실패·차단(처리자 ID 없음)은 대상 ID(entity_id)로 찾는다.
 * 근거: docs/decisions/2026-10-29-personal-data-encryption.md 추가 결정 2.
 */
@DisplayName("이벤트 로그 검색어의 사용자")
class AuditLogSearchActorTest {

    private static final List<EmployeeText> EMPLOYEES = List.of(
            new EmployeeText(7L, "홍길동", "hong@company.com", null),
            new EmployeeText(8L, "김철수", "kim@company.com", null));

    private CriteriaBuilder cb;
    private Root<AuditLog> root;
    private Path<Object> actorId;

    /** 처리자 ID 칸만 따로 잡아 두고 나머지는 가짜 값으로 둔다 */
    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        cb = mock(CriteriaBuilder.class, RETURNS_MOCKS);
        root = mock(Root.class, RETURNS_MOCKS);
        actorId = mock(Path.class, RETURNS_MOCKS);
        doReturn(actorId).when(root).get("actorId");
    }

    // 이름 일부로 찾던 것을 그대로 쓰게 한다: 이름이 맞는 직원이 처리한 기록
    @Test
    @DisplayName("이름 일부로 찾으면 그 직원이 처리한 기록을 찾는다")
    void partialNameFindsRecordsByThatActor() {
        // when: "길동" 으로 검색
        AuditLogSearch.of("길동", EMPLOYEES).toPredicate(root, mock(CriteriaQuery.class), cb);

        // then: 홍길동(7)의 ID 로 찾는다
        verify(actorId).in(Set.of(7L));
    }

    // 로그인 기록 등에서 이메일로 찾던 경우도 남긴다
    @Test
    @DisplayName("이메일 일부로도 처리자를 찾는다")
    void partialEmailFindsActor() {
        // when: "kim@" 으로 검색
        AuditLogSearch.of("kim@", EMPLOYEES).toPredicate(root, mock(CriteriaQuery.class), cb);

        // then: 김철수(8)의 ID 로 찾는다
        verify(actorId).in(Set.of(8L));
    }

    // 암호문 칸에 LIKE 를 걸면 늘 빈 결과라 헷갈린다. 아예 조건에 넣지 않는다
    @Test
    @DisplayName("처리자 이름과 상세 칸은 글자로 찾지 않는다")
    void doesNotTextSearchActorNameOrDetail() {
        // when: 아무 단어로 검색
        AuditLogSearch.of("홍길동", EMPLOYEES).toPredicate(root, mock(CriteriaQuery.class), cb);

        // then: actor_name·detail 칸은 꺼내지도 않는다
        verify(root, never()).get("actorName");
        verify(root, never()).get("detail");
    }

    // 직원 계정에 대한 로그인 실패·차단은 처리자 ID 가 비어 있다(누가 입력했는지 모름). 암호화 전에는 사용자 칸 글자로
    // 찾혔으므로, 그 계정을 남긴 대상 ID 로 찾아야 "누가 내 계정에 로그인하려 했나"를 다시 볼 수 있다(2026-10-30)
    @Test
    @DisplayName("이름으로 찾으면 그 직원 계정에 대한 로그인 실패 기록도 대상 ID 로 찾는다")
    void nameSearchAlsoFindsLoginFailuresByTargetId() {
        // given: 대상 ID 칸
        @SuppressWarnings("unchecked")
        Path<Object> entityId = mock(Path.class, RETURNS_MOCKS);
        doReturn(entityId).when(root).get("entityId");

        // when: "길동" 으로 검색
        AuditLogSearch.of("길동", EMPLOYEES).toPredicate(root, mock(CriteriaQuery.class), cb);

        // then: 처리자 ID 7, 그리고 로그인 기록의 대상 ID "7"
        verify(actorId).in(Set.of(7L));
        verify(entityId).in(List.of("7"));
        verify(cb).equal(any(), eq("LOGIN"));
    }

    // 맞는 직원이 없으면 빈 ID 목록으로 IN () 을 만들지 않는다(DB 문법 오류가 난다)
    @Test
    @DisplayName("맞는 직원이 없으면 처리자 조건을 넣지 않는다")
    void addsNoActorConditionWhenNoEmployeeMatches() {
        // when: 아무 직원과도 맞지 않는 단어
        AuditLogSearch.of("없는사람", EMPLOYEES).toPredicate(root, mock(CriteriaQuery.class), cb);

        // then: 처리자 ID 조건 없음
        verify(root, never()).get("actorId");
    }
}
