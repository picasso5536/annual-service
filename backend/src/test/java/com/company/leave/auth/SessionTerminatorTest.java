package com.company.leave.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import com.company.leave.realtime.RealtimeHub;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;

/**
 * 사용자별 서버 세션 강제 종료(SessionTerminator)를 지키는 테스트.
 * 로그아웃·퇴사·비밀번호 재설정 때는 그 사람의 세션을 모두 지우고, 본인 비밀번호 변경 때는 바꾼 브라우저만 새 세션 ID 로
 * 남긴다. 세션을 지우면 열린 화면에 실시간 신호(signOut)를 보내 바로 로그인 화면으로 가게 한다.
 * 세션은 직원 ID 문자열("9")로 찾는다. 근거: docs/developer/developer-reference.html 6-1장(로그아웃과 강제 로그아웃), 10-3장(SSE).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("사용자 세션 종료")
class SessionTerminatorTest {

    // 공통 준비: 세션을 지울 직원 ID(세션 인덱스 값은 "9")
    private static final long EMPLOYEE_ID = 9L;

    @Mock
    private FindByIndexNameSessionRepository<Session> sessionRepository;
    @Mock
    private RealtimeHub realtimeHub;

    // 세션만 지우고 알리지 않으면 다른 기기에 열린 화면이 다음 요청 때까지 로그인된 것처럼 남는다.
    // 로그아웃·퇴사처럼 남길 세션이 없으면 그 사람의 모든 연결에 보내야 한다(하나를 빼는 신호를 쓰면 안 된다).
    @Test
    @DisplayName("세션을 지우면 그 사람의 열린 화면에 로그인이 끊겼다고 알린다")
    void deletingSessionsSignsOutUsersOpenTabs() {
        // given: 그 직원의 세션이 하나 있다
        when(sessionRepository.findByPrincipalName("9")).thenReturn(sessions("a"));

        // when: 그 직원의 세션을 모두 끊는다
        new SessionTerminator(sessionRepository, realtimeHub).terminateAll(EMPLOYEE_ID);

        // then: 그 직원의 모든 연결에 로그인 끊김 신호를 보낸다
        verify(realtimeHub).signOut(EMPLOYEE_ID);
        verify(realtimeHub, never()).signOutExcept(eq(EMPLOYEE_ID), anyString());
    }

    // 지운 것이 없는데 신호를 보내면 열린 화면이 쓸데없이 로그인 상태를 다시 확인한다.
    @Test
    @DisplayName("지운 세션이 없으면 알리지 않는다")
    void doesNotSignalWhenNoSessionDeleted() {
        // given: 그 직원의 세션이 없다
        when(sessionRepository.findByPrincipalName("9")).thenReturn(sessions());

        // when: 세션을 모두 끊는다
        new SessionTerminator(sessionRepository, realtimeHub).terminateAll(EMPLOYEE_ID);

        // then: 신호를 보내지 않는다
        verify(realtimeHub, never()).signOut(EMPLOYEE_ID);
    }

    // 보안 점검 L10: 자동 로그아웃은 세션 하나만 끝낸다. 그 세션의 연결만 닫아야 다른 기기 화면이 로그인 확인을 헛되이 하지 않는다.
    @Test
    @DisplayName("세션 하나가 끝나면 그 세션의 실시간 연결만 닫게 한다")
    void endingOneSessionClosesOnlyItsRealtimeConnections() {
        // when: 직원 9의 세션 "a" 가 끝났다고 알린다
        new SessionTerminator(sessionRepository, realtimeHub).sessionEnded(EMPLOYEE_ID, "a");

        // then: 그 세션의 연결만 닫고, 그 사람 전체 연결 종료는 하지 않는다
        verify(realtimeHub).signOutSession(EMPLOYEE_ID, "a");
        verify(realtimeHub, never()).signOut(EMPLOYEE_ID);
    }

    // 퇴사·재설정·로그아웃 뒤 한 기기라도 세션이 남으면 그 기기에서 계속 쓸 수 있다.
    @Test
    @DisplayName("모두 종료하면 그 사용자의 세션을 전부 삭제한다")
    void terminateAllDeletesEveryUserSession() {
        // given: 그 직원의 세션이 두 개 있다
        when(sessionRepository.findByPrincipalName("9")).thenReturn(sessions("a", "b"));

        // when: 세션을 모두 끊는다
        new SessionTerminator(sessionRepository, realtimeHub).terminateAll(EMPLOYEE_ID);

        // then: 두 세션을 모두 지운다
        verify(sessionRepository).deleteById("a");
        verify(sessionRepository).deleteById("b");
    }

    // 순서가 중요하다: ID 를 먼저 바꾸면 DB 에는 옛 ID 로 남아 있어 지금 쓰는 세션까지 지워 본인도 로그아웃된다.
    @Test
    @DisplayName("비밀번호 변경 시 현재 세션은 남기고 다른 세션만 지운 뒤 현재 세션 ID를 바꾼다")
    void passwordChangeKeepsCurrentSessionDeletesOthersAndRotatesId() {
        // given: 지금 브라우저 세션 "current" 와 다른 기기 세션이 있다
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpSession session = new MockHttpSession(null, "current");
        request.setSession(session);
        // 저장소에는 아직 옛(현재) ID 로 남아 있다
        when(sessionRepository.findByPrincipalName("9")).thenReturn(sessions("current", "other-device"));

        // when: 비밀번호 변경 처리로 현재 세션 갱신 + 나머지 종료를 한다
        new SessionTerminator(sessionRepository, realtimeHub).renewCurrentAndTerminateOthers(EMPLOYEE_ID, request);

        // then: 다른 기기 세션만 지우고, 현재 세션은 지우지 않고 ID 만 새로 바뀐다
        verify(sessionRepository).deleteById("other-device");
        verify(sessionRepository, never()).deleteById("current");
        assertThat(request.getSession().getId()).isNotEqualTo("current");
    }

    // UI 테스트 S04-13: 비밀번호를 바꾼 브라우저에도 signed-out 이 가서, 그 화면이 로그인 상태를 다시 확인하다 로그인 화면으로 튕겼다.
    // 남긴 세션은 바꾸기 전 ID("current")로 기억돼 있으므로 그 ID 를 빼고 보내야 한다.
    @Test
    @DisplayName("비밀번호 변경 때 로그인 끊김 신호는 바꾼 브라우저를 빼고 다른 기기에만 보낸다")
    void passwordChangeSignsOutOnlyOtherDevices() {
        // given: 지금 브라우저 세션 "current" 와 다른 기기 세션이 있다
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setSession(new MockHttpSession(null, "current"));
        when(sessionRepository.findByPrincipalName("9")).thenReturn(sessions("current", "other-device"));

        // when: 비밀번호 변경 처리로 현재 세션 갱신 + 나머지 종료를 한다
        new SessionTerminator(sessionRepository, realtimeHub).renewCurrentAndTerminateOthers(EMPLOYEE_ID, request);

        // then: 바꾸기 전 ID "current" 의 연결을 빼고 보내며, 그 사람의 모든 연결에 보내는 신호는 쓰지 않는다
        verify(realtimeHub).signOutExcept(EMPLOYEE_ID, "current");
        verify(realtimeHub, never()).signOut(EMPLOYEE_ID);
    }

    // L10 빈틈: 세션 ID 만 바뀌고 실시간 연결은 옛 ID 로 남아, 뒤이은 자동 로그아웃이 그 연결을 닫지 못했다.
    @Test
    @DisplayName("비밀번호 변경으로 세션 ID가 바뀌면 실시간 연결의 세션 ID도 바꾼다")
    void rotatedSessionIdIsAppliedToRealtimeConnections() {
        // given: 다른 기기 세션 없이 지금 브라우저 세션 "current" 하나
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setSession(new MockHttpSession(null, "current"));
        when(sessionRepository.findByPrincipalName("9")).thenReturn(sessions("current"));

        // when: 현재 세션 갱신 + 나머지 종료를 한다
        new SessionTerminator(sessionRepository, realtimeHub).renewCurrentAndTerminateOthers(EMPLOYEE_ID, request);

        // then: 실시간 연결의 세션 ID 를 "current" 에서 새 ID 로 옮긴다
        verify(realtimeHub).renameSession("current", request.getSession().getId());
    }

    // 현재 세션만 있을 때 실수로 현재 세션을 지우지 않는지 확인한다.
    @Test
    @DisplayName("다른 세션이 없으면 아무것도 지우지 않는다")
    void deletesNothingWhenNoOtherSessions() {
        // given: 그 직원의 세션은 지금 브라우저 하나뿐이다
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setSession(new MockHttpSession(null, "current"));
        when(sessionRepository.findByPrincipalName("9")).thenReturn(sessions("current"));

        // when: 현재 세션 갱신 + 나머지 종료를 한다
        new SessionTerminator(sessionRepository, realtimeHub).renewCurrentAndTerminateOthers(EMPLOYEE_ID, request);

        // then: 아무 세션도 지우지 않는다
        verify(sessionRepository, never()).deleteById(anyString());
    }

    // 주어진 ID 들로 세션 저장소 조회 결과(세션 ID → 세션) 모양을 만든다. 세션 내용은 쓰지 않아 비워 둔다
    private Map<String, Session> sessions(String... ids) {
        Map<String, Session> sessions = new LinkedHashMap<>();
        for (String id : ids) {
            sessions.put(id, null);
        }
        return sessions;
    }
}
