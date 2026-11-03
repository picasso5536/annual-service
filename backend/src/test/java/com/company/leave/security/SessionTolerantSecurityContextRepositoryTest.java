package com.company.leave.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.serializer.support.SerializationFailedException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.DeferredSecurityContext;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.SecurityContextRepository;

/**
 * 역직렬화할 수 없는 세션(배포 후 클래스 구조 변경 등)을 만나면 500 대신 세션을 폐기하고 미인증으로 처리하는지.
 * 세션은 DB(spring_session)에 직렬화되어 남으므로, 새 버전 배포 뒤 옛 세션을 읽지 못하면 그 사용자는 로그인 화면으로
 * 돌아가기만 해야 한다(developer-guide 1장 서버 세션). 다른 종류의 오류(DB 끊김 등)는 숨기지 않는다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("역직렬화 실패 세션 처리")
class SessionTolerantSecurityContextRepositoryTest {

    @Mock
    private SecurityContextRepository delegate;

    private SessionTolerantSecurityContextRepository repository;
    private MockHttpServletRequest request;
    private MockHttpSession session;

    // 공통 준비: 원래 저장소(목)를 감싼 저장소와, 세션이 붙은 요청
    @BeforeEach
    void setUp() {
        repository = new SessionTolerantSecurityContextRepository(delegate);
        request = new MockHttpServletRequest("GET", "/api/auth/me");
        session = new MockHttpSession();
        request.setSession(session);
    }

    // 감싼 저장소가 정상 세션까지 건드리면 멀쩡한 사용자가 로그아웃된다.
    @Test
    @DisplayName("정상 세션은 저장된 인증 정보를 그대로 돌려준다")
    void validSessionReturnsStoredContext() {
        // given: 원래 저장소가 정상 인증 정보를 돌려준다
        SecurityContext stored = new SecurityContextImpl(new TestingAuthenticationToken("user", null, "ROLE_EMPLOYEE"));
        when(delegate.loadDeferredContext(request)).thenReturn(deferredContext(() -> stored, false));

        // when: 인증 정보를 읽는다
        DeferredSecurityContext loaded = repository.loadDeferredContext(request);

        // then: 같은 인증 정보를 돌려주고, 세션은 그대로다
        assertThat(loaded.get()).isSameAs(stored);
        assertThat(loaded.isGenerated()).isFalse();
        assertThat(session.isInvalid()).isFalse();
    }

    // 배포 뒤 옛 세션을 읽지 못해 모든 요청이 500 이면 사용자는 쿠키를 지우기 전까지 아무것도 못 한다.
    @Test
    @DisplayName("역직렬화에 실패하면 세션을 폐기하고 빈 인증 정보를 돌려준다")
    void deserializationFailureInvalidatesSessionAndReturnsEmpty() {
        // given: 세션 속성을 읽다가 직렬화 실패(SerializationFailedException)가 원인인 예외가 난다
        when(delegate.loadDeferredContext(request)).thenReturn(deferredContext(() -> {
            throw new IllegalStateException("세션 속성 읽기 실패",
                    new SerializationFailedException("클래스 구조가 바뀜"));
        }, false));

        // when: 인증 정보를 읽는다
        DeferredSecurityContext loaded = repository.loadDeferredContext(request);

        // then: 빈(새로 만든) 인증 정보를 돌려주고 깨진 세션은 폐기한다
        assertThat(loaded.get().getAuthentication()).isNull();
        assertThat(loaded.isGenerated()).isTrue();
        assertThat(session.isInvalid()).isTrue();
    }

    // 모든 예외를 삼키면 DB 장애 같은 진짜 문제가 "로그아웃됨"으로 숨겨지고 멀쩡한 세션까지 지운다.
    @Test
    @DisplayName("역직렬화 실패가 아닌 예외는 숨기지 않고 그대로 던진다")
    void rethrowsExceptionsOtherThanDeserializationFailure() {
        // given: 직렬화와 무관한 예외(DB 연결 끊김)가 난다
        when(delegate.loadDeferredContext(request)).thenReturn(deferredContext(() -> {
            throw new IllegalStateException("DB 연결 끊김");
        }, false));

        // when: 인증 정보를 읽을 준비를 한다
        DeferredSecurityContext loaded = repository.loadDeferredContext(request);

        // when & then: 꺼낼 때 같은 예외가 그대로 나고, 세션은 폐기하지 않는다
        assertThatThrownBy(loaded::get).isInstanceOf(IllegalStateException.class).hasMessage("DB 연결 끊김");
        assertThat(session.isInvalid()).isFalse();
    }

    // 요청 한 번에 여러 번 꺼내 쓰는데 매번 세션(DB)을 다시 읽으면 느려지고, 결과가 달라질 수도 있다.
    @Test
    @DisplayName("인증 정보는 처음 한 번만 읽는다")
    void readsContextOnlyOnce() {
        // given: 읽힌 횟수를 세는 원래 저장소
        int[] calls = {0};
        SecurityContext stored = new SecurityContextImpl();
        when(delegate.loadDeferredContext(request)).thenReturn(deferredContext(() -> {
            calls[0]++;
            return stored;
        }, false));

        // when: 인증 정보를 여러 번 꺼내고 생성 여부도 묻는다
        DeferredSecurityContext loaded = repository.loadDeferredContext(request);
        loaded.get();
        loaded.isGenerated();
        loaded.get();

        // then: 실제로 읽은 것은 한 번이다
        assertThat(calls[0]).isEqualTo(1);
    }

    // "세션에 인증 정보가 있나" 확인에서도 같은 실패가 나므로 그 경로도 500 이 아니라 없음으로 처리해야 한다.
    @Test
    @DisplayName("세션 존재 확인 중 역직렬화에 실패하면 없음으로 보고 세션을 폐기한다")
    void deserializationFailureInContainsCheckIsAbsentAndInvalidates() {
        // given: 존재 확인 중 직렬화 실패가 난다
        when(delegate.containsContext(request)).thenThrow(new SerializationFailedException("복원 불가"));

        // when & then: 없음(false)으로 답하고 세션을 폐기한다
        assertThat(repository.containsContext(request)).isFalse();
        assertThat(session.isInvalid()).isTrue();
    }

    // 감싼 저장소는 읽기 실패만 다룬다. 저장(로그인 직후)은 원래 저장소에 그대로 넘겨야 로그인이 유지된다.
    @Test
    @DisplayName("저장은 원래 저장소에 그대로 맡긴다")
    void saveDelegatesToOriginalRepository() {
        // given: 저장할 인증 정보와 응답
        SecurityContext context = new SecurityContextImpl();
        MockHttpServletResponse response = new MockHttpServletResponse();

        // when: 저장한다
        repository.saveContext(context, request, response);

        // then: 원래 저장소에 같은 값으로 저장을 맡긴다
        verify(delegate).saveContext(context, request, response);
    }

    // 주어진 함수로 인증 정보를 꺼내는 지연 인증 정보(원래 저장소가 돌려주는 모양)를 만든다
    private static DeferredSecurityContext deferredContext(Supplier<SecurityContext> supplier, boolean generated) {
        return new DeferredSecurityContext() {
            @Override
            public SecurityContext get() {
                return supplier.get();
            }

            @Override
            public boolean isGenerated() {
                return generated;
            }
        };
    }
}
