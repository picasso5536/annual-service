package com.company.leave.realtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.common.exception.GlobalExceptionHandler;
import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.Role;
import com.company.leave.security.UserPrincipal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.WebAsyncUtils;

/**
 * 실시간 갱신(SSE): 데이터를 바꾸는 API 가 성공하면 연결된 화면에 "바뀜" 신호를 보낸다.
 * 신호에는 데이터 없이 바꾼 탭 ID 만 담는다. DB는 기동하지 않는다.
 *
 * <p>데이터를 싣지 않는 이유는 권한 밖 내용이 다른 사람 화면으로 새지 않게 하려는 것이다. 직원당 연결은 10개까지이고, 넘으면
 * 가장 오래된 연결에 replaced 를 보내고 닫는다(SEC-M6).
 * 근거: docs/developer/developer-reference.html 10-3장, docs/decisions/2026-10-14-security-review.md M6.
 */
@DisplayName("실시간 갱신")
class RealtimeTest {

    private static final long STAFF_ID = 7L;
    private static final long LEAD_ID = 8L;

    /** 실제 API 대신 쓰는 컨트롤러: 경로만 같다 */
    @RestController
    static class FakeApi {
        @PostMapping("/api/leave-requests/1/approve")
        String approve() {
            return "ok";
        }

        @PostMapping("/api/notifications/read-all")
        String readAll() {
            return "ok";
        }

        @PostMapping("/api/leave-requests/2/approve")
        String fail() {
            throw new BusinessException(ErrorCode.LEAVE_ALREADY_STARTED);
        }

        @GetMapping("/api/dashboard")
        String dashboard() {
            return "ok";
        }
    }

    private RealtimeHub hub;
    private MockMvc mvc;

    /** 실시간 연결 컨트롤러·가짜 API·신호 인터셉터·오류 처리기를 묶은 MockMvc 를 만든다. */
    @BeforeEach
    void setUp() {
        hub = new RealtimeHub();
        mvc = MockMvcBuilders.standaloneSetup(new RealtimeController(hub), new FakeApi())
                .addInterceptors(new RealtimeChangeInterceptor(hub))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    /** 보내기 스레드와 열린 연결을 닫고 로그인 정보를 지운다. */
    @AfterEach
    void tearDown() {
        hub.shutdown();
        SecurityContextHolder.clearContext();
    }

    // 연결되자마자 첫 신호를 보내 응답을 시작해야 화면이 연결됐음을 안다. retry 3초는 끊겼을 때 브라우저가 다시 붙는 간격이다.
    @Test
    @DisplayName("연결하면 바로 connected를 보내고 다시 연결 간격을 알려준다")
    void connectSendsConnectedAndRetryInterval() throws Exception {
        // when: 사원이 실시간 연결
        MvcResult stream = connect(STAFF_ID);

        // then: connected 와 retry:3000, SSE 형식, 연결 수 1
        waitUntil(() -> content(stream).contains("event:connected"));
        assertThat(content(stream)).contains("retry:3000");
        assertThat(stream.getResponse().getContentType()).startsWith("text/event-stream");
        assertThat(hub.connectionCount()).isEqualTo(1);
    }

    // 승인 결과는 신청자·결재자 모두의 화면에 바로 보여야 한다. 탭 ID 가 있어야 바꾼 본인 탭은 자기 신호를 무시한다.
    // 보안 점검 L20: 탭 ID 를 모두에게 보내면 남의 탭 ID 를 붙인 요청으로 그 탭이 신호를 무시하게 만들 수 있었다.
    @Test
    @DisplayName("휴가를 승인하면 모두에게 신호를 보내되 탭 ID는 바꾼 사람에게만 싣는다")
    void approvalSignalsEveryoneWithTabIdOnlyForActor() throws Exception {
        // given: 사원과 팀장이 연결
        MvcResult mine = connect(STAFF_ID);
        MvcResult lead = connect(LEAD_ID);

        // when: 팀장이 tab-1 에서 승인
        login(LEAD_ID);
        mvc.perform(post("/api/leave-requests/1/approve").header("X-Client-Id", "tab-1"));

        // then: 팀장 연결엔 origin tab-1, 사원 연결엔 빈 origin 이 든 change 신호
        waitUntil(() -> content(mine).contains("event:change") && content(lead).contains("event:change"));
        assertThat(content(lead)).contains("data:{\"origin\":\"tab-1\"}");
        assertThat(content(mine)).contains("data:{\"origin\":\"\"}").doesNotContain("tab-1");
    }

    // 예약 작업은 바꾼 사람이 없다. 탭 ID 가 실리면 어떤 탭이 자기 변경으로 알고 다시 불러오지 않는다.
    @Test
    @DisplayName("바꾼 사람을 모르는 신호는 누구에게도 탭 ID를 싣지 않는다")
    void signalWithoutActorCarriesNoTabId() throws Exception {
        // given: 사원이 연결
        MvcResult mine = connect(STAFF_ID);

        // when: 바꾼 사람 없이 tab-1 을 담아 모두에게 신호
        hub.broadcast("tab-1");

        // then: 빈 origin 으로 받는다
        waitUntil(() -> content(mine).contains("event:change"));
        assertThat(content(mine)).contains("data:{\"origin\":\"\"}").doesNotContain("tab-1");
    }

    // 알림 읽음은 자주 일어나는데 다른 사람 화면과 무관하다. 모두에게 보내면 전 직원 화면이 쓸데없이 다시 불러온다.
    @Test
    @DisplayName("알림 읽음처럼 나만 보는 데이터는 내 연결에만 보낸다")
    void personalChangesGoOnlyToOwnConnections() throws Exception {
        // given: 사원과 팀장이 연결
        MvcResult mine = connect(STAFF_ID);
        MvcResult lead = connect(LEAD_ID);

        // when: 사원이 알림을 모두 읽음
        login(STAFF_ID);
        mvc.perform(post("/api/notifications/read-all"));
        // 그다음 모두에게 가는 신호로 순서를 맞춘다: 팀장은 이 신호 하나만 받아야 한다
        mvc.perform(post("/api/leave-requests/1/approve"));

        // then: 사원은 두 신호(읽음 + 승인), 팀장은 승인 신호 하나만
        waitUntil(() -> content(lead).contains("event:change"));
        assertThat(signalCount(mine)).isEqualTo(2);
        assertThat(signalCount(lead)).isEqualTo(1);
    }

    // 바뀐 것이 없는데 신호를 보내면 모든 화면이 헛되이 다시 불러온다. 특히 조회에 신호를 보내면 조회 → 신호 → 조회가 끝없이 돈다.
    @Test
    @DisplayName("실패한 요청과 조회는 신호를 보내지 않는다")
    void failedRequestsAndReadsSendNoSignal() throws Exception {
        // given: 사원이 연결
        MvcResult mine = connect(STAFF_ID);

        // when: 실패하는 승인, 대시보드 조회, 마지막에 성공하는 승인(순서 맞춤용)
        login(STAFF_ID);
        mvc.perform(post("/api/leave-requests/2/approve"));
        mvc.perform(get("/api/dashboard"));
        mvc.perform(post("/api/leave-requests/1/approve"));

        // then: 성공한 승인 신호 하나만
        waitUntil(() -> content(mine).contains("event:change"));
        assertThat(signalCount(mine)).isEqualTo(1);
    }

    // 세션이 지워져도(로그아웃·강제 로그아웃) 열린 탭은 모른다. signed-out 을 받아야 /auth/me 를 다시 보고 로그인 화면으로 간다.
    @Test
    @DisplayName("로그인이 끊기면 그 사람의 연결에만 signed-out을 보내고 닫는다")
    void signOutSendsSignedOutOnlyToThatUserAndCloses() throws Exception {
        // given: 사원과 팀장이 연결
        MvcResult mine = connect(STAFF_ID);
        MvcResult lead = connect(LEAD_ID);
        waitUntil(() -> content(mine).contains("event:connected") && content(lead).contains("event:connected"));

        // when: 사원의 세션 종료
        hub.signOut(STAFF_ID);

        // then: 사원 연결만 signed-out 을 받고 닫혀 연결이 1개 남는다
        waitUntil(() -> content(mine).contains("event:signed-out"));
        assertThat(content(lead)).doesNotContain("signed-out");
        assertThat(hub.connectionCount()).isEqualTo(1);
    }

    // 보안 점검 L10: 자동 로그아웃으로 세션을 지워도 그 브라우저의 연결이 최대 30분 남아 신호를 계속 받았다.
    // 같은 사람의 다른 기기(다른 세션) 연결까지 닫으면 휴대폰 화면이 쓸데없이 로그인 확인을 한다.
    @Test
    @DisplayName("세션 하나가 끝나면 그 세션으로 연 연결에만 signed-out을 보내고 닫는다")
    void endingOneSessionSignsOutOnlyItsConnections() throws Exception {
        // given: 사원이 PC(세션 pc)와 휴대폰(세션 phone)에서 연결
        MvcResult pc = connect(STAFF_ID, new MockHttpSession(null, "pc"));
        MvcResult phone = connect(STAFF_ID, new MockHttpSession(null, "phone"));
        waitUntil(() -> content(pc).contains("event:connected") && content(phone).contains("event:connected"));

        // when: PC 세션이 자동 로그아웃으로 끝남
        hub.signOutSession(STAFF_ID, "pc");

        // then: PC 연결만 signed-out 을 받고 닫히며, 휴대폰 연결은 남아 신호를 계속 받는다
        waitUntil(() -> content(pc).contains("event:signed-out") && isClosed(pc));
        assertThat(content(phone)).doesNotContain("signed-out");
        assertThat(hub.connectionCount(STAFF_ID)).isEqualTo(1);
        hub.sendTo(STAFF_ID, null);
        waitUntil(() -> signalCount(phone) == 1);
        assertThat(signalCount(pc)).isZero();
    }

    // UI 테스트 S04-13: 비밀번호를 바꾸면 그 브라우저 연결까지 signed-out 을 받아, 화면이 로그인 상태를 다시 확인하다 로그인 화면으로
    // 튕겼다. 실제 순서는 "남길 세션 빼고 보내기 → 곧바로 세션 ID 변경(renameSession)"이라, 보낼 연결을 보내기 스레드에서 고르면
    // 그 사이 ID 가 바뀌어 남길 연결을 알아보지 못한다. 부르는 순간 고르는지까지 이 순서 그대로 확인한다.
    @Test
    @DisplayName("비밀번호를 바꾼 브라우저의 연결은 남기고 다른 기기 연결에만 signed-out을 보낸다")
    void signOutExceptKeepsCurrentBrowserEvenWhenSessionIdChangesRightAfter() throws Exception {
        // given: 사원이 PC(세션 current)와 휴대폰(세션 phone)에서 연결
        MvcResult pc = connect(STAFF_ID, new MockHttpSession(null, "current"));
        MvcResult phone = connect(STAFF_ID, new MockHttpSession(null, "phone"));
        waitUntil(() -> content(pc).contains("event:connected") && content(phone).contains("event:connected"));

        // when: PC 에서 비밀번호를 바꿔 current 를 남기고 보낸 직후, PC 세션 ID 가 new 로 바뀜
        hub.signOutExcept(STAFF_ID, "current");
        hub.renameSession("current", "new");

        // then: 휴대폰만 signed-out 을 받고 닫히며, PC 연결은 열린 채 신호를 계속 받는다
        waitUntil(() -> content(phone).contains("event:signed-out") && isClosed(phone));
        assertThat(content(pc)).doesNotContain("signed-out");
        assertThat(isClosed(pc)).isFalse();
        assertThat(hub.connectionCount(STAFF_ID)).isEqualTo(1);
        hub.sendTo(STAFF_ID, null);
        waitUntil(() -> signalCount(pc) == 1);
    }

    // 남길 세션이 없을 때(로그아웃·퇴사 경로)에 이 메서드를 불러도 아무 연결도 남기지 않아야 한다.
    @Test
    @DisplayName("남길 세션이 없으면 그 사람의 모든 연결에 signed-out을 보낸다")
    void signOutExceptWithoutKeptSessionSignsOutAll() throws Exception {
        // given: 사원이 두 세션으로 연결
        MvcResult pc = connect(STAFF_ID, new MockHttpSession(null, "pc"));
        MvcResult phone = connect(STAFF_ID, new MockHttpSession(null, "phone"));
        waitUntil(() -> content(pc).contains("event:connected") && content(phone).contains("event:connected"));

        // when: 남길 세션 없이 보낸다
        hub.signOutExcept(STAFF_ID, null);

        // then: 두 연결 모두 signed-out 을 받고 닫힌다
        waitUntil(() -> content(pc).contains("event:signed-out") && content(phone).contains("event:signed-out"));
        assertThat(hub.connectionCount(STAFF_ID)).isZero();
    }

    // L10 빈틈: 비밀번호를 바꾸면 세션 ID 가 바뀌는데 연결은 옛 ID 로 남아, 자동 로그아웃이 그 연결을 닫지 못했다.
    @Test
    @DisplayName("세션 ID가 바뀐 뒤에도 새 ID로 자동 로그아웃하면 그 연결을 닫는다")
    void idleLogoutWithChangedSessionIdClosesConnection() throws Exception {
        // given: 사원이 세션 old 로 연결한 뒤 세션 ID 가 new 로 바뀜
        MvcResult pc = connect(STAFF_ID, new MockHttpSession(null, "old"));
        waitUntil(() -> content(pc).contains("event:connected"));
        hub.renameSession("old", "new");

        // when: 새 세션 ID 로 자동 로그아웃
        hub.signOutSession(STAFF_ID, "new");

        // then: 그 연결이 signed-out 을 받고 닫힌다
        waitUntil(() -> content(pc).contains("event:signed-out") && isClosed(pc));
        assertThat(hub.connectionCount(STAFF_ID)).isZero();
    }

    // SSE 연결은 끝나지 않는 요청이라, 먼저 닫지 않으면 서버 종료가 열린 탭을 기다리다 늦어져 컨테이너가 강제 종료된다.
    @Test
    @DisplayName("서버를 끌 때는 열린 연결을 먼저 모두 닫는다")
    void shutdownClosesAllOpenConnectionsFirst() throws Exception {
        // given: 연결 하나가 열려 있고 허브가 동작 중
        MvcResult mine = connect(STAFF_ID);
        waitUntil(() -> content(mine).contains("event:connected"));
        hub.start();

        // when: 서버 종료 단계에서 허브 정지
        hub.stop();

        // then: 멈췄고 열린 연결이 없다
        assertThat(hub.isRunning()).isFalse();
        assertThat(hub.connectionCount()).isZero();
    }

    // --- 직원당 연결 수 제한(SEC-M6) ---

    // SEC-M6: 제한이 없어 한 사람이 연결을 수천 개 열어 서버 자원을 묶어 둘 수 있었다. 새 연결을 거절하지 않고 가장 오래된 것을
    // 밀어내야 지금 보고 있는 탭이 살아 있다.
    @Test
    @DisplayName("같은 직원이 11번 연결하면 가장 오래된 연결이 replaced를 받고 닫히며 10개만 남는다")
    void eleventhConnectionReplacesOldestAndKeepsTen() throws Exception {
        // when: 같은 사원이 11번 연결
        List<MvcResult> streams = new ArrayList<>();
        for (int i = 0; i < RealtimeHub.MAX_PER_EMPLOYEE + 1; i++) {
            streams.add(connect(STAFF_ID));
        }

        // then: 첫 연결만 replaced 를 받고 닫혔고, 나머지 10개는 그대로 열려 있다
        MvcResult oldest = streams.get(0);
        waitUntil(() -> content(oldest).contains("event:replaced") && isClosed(oldest));
        assertThat(hub.connectionCount(STAFF_ID)).isEqualTo(RealtimeHub.MAX_PER_EMPLOYEE);
        assertThat(streams.subList(1, streams.size())).allSatisfy(s -> {
            assertThat(content(s)).doesNotContain("replaced");
            assertThat(isClosed(s)).isFalse();
        });
    }

    // 밀어낸 연결을 목록에서 빼지 않으면 닫힌 연결에 보내다 오류가 나거나 남은 연결이 신호를 못 받는다.
    @Test
    @DisplayName("밀어낸 뒤에도 신호는 남은 10개에 간다")
    void signalsReachRemainingTenAfterReplacement() throws Exception {
        // given: 11번 연결해 첫 연결이 밀려남
        List<MvcResult> streams = new ArrayList<>();
        for (int i = 0; i < RealtimeHub.MAX_PER_EMPLOYEE + 1; i++) {
            streams.add(connect(STAFF_ID));
        }
        waitUntil(() -> content(streams.get(0)).contains("event:replaced"));

        // when: 사원에게 신호
        hub.sendTo(STAFF_ID, null);

        // then: 남은 10개는 하나씩 받고, 밀려난 연결은 받지 않는다
        waitUntil(() -> streams.subList(1, streams.size()).stream().allMatch(s -> signalCount(s) == 1));
        assertThat(signalCount(streams.get(0))).isZero();
    }

    // 한도를 전체 연결 수로 세면 한 사람이 연결을 많이 열어 다른 사람을 밀어낼 수 있다. 직원별로 세야 한다.
    @Test
    @DisplayName("다른 직원의 연결은 밀려나지 않는다")
    void otherEmployeesConnectionsAreNotReplaced() throws Exception {
        // given: 팀장이 먼저 연결(가장 오래된 연결)
        MvcResult lead = connect(LEAD_ID);
        // when: 사원이 13번 연결
        for (int i = 0; i < RealtimeHub.MAX_PER_EMPLOYEE + 3; i++) {
            connect(STAFF_ID);
        }
        waitUntil(() -> hub.connectionCount(STAFF_ID) == RealtimeHub.MAX_PER_EMPLOYEE);

        // then: 팀장 연결은 그대로, 전체는 사원 10 + 팀장 1
        assertThat(hub.connectionCount(LEAD_ID)).isEqualTo(1);
        assertThat(content(lead)).doesNotContain("replaced");
        assertThat(isClosed(lead)).isFalse();
        assertThat(hub.connectionCount()).isEqualTo(RealtimeHub.MAX_PER_EMPLOYEE + 1);
    }

    // 경계: 10번째 연결에서 밀어내면(off-by-one) 정상 사용자의 탭이 닫힌다.
    @Test
    @DisplayName("열 개까지는 아무것도 닫지 않는다")
    void nothingClosesUpToTenConnections() throws Exception {
        // when: 같은 사원이 정확히 10번 연결
        List<MvcResult> streams = new ArrayList<>();
        for (int i = 0; i < RealtimeHub.MAX_PER_EMPLOYEE; i++) {
            streams.add(connect(STAFF_ID));
        }
        waitUntil(() -> streams.stream().allMatch(s -> content(s).contains("event:connected")));

        // then: 10개 모두 열려 있고 replaced 는 없다
        assertThat(hub.connectionCount(STAFF_ID)).isEqualTo(RealtimeHub.MAX_PER_EMPLOYEE);
        assertThat(streams).allSatisfy(s -> assertThat(content(s)).doesNotContain("replaced"));
    }

    // "세고 → 넣기"가 동시에 일어나면 한도 검사를 함께 통과해 10개를 넘을 수 있다. 공격은 보통 동시에 온다.
    @Test
    @DisplayName("같은 직원이 동시에 많이 연결해도 10개를 넘지 않는다")
    void concurrentConnectionsNeverExceedTen() throws Exception {
        // given: 16개 스레드가 출발 신호를 기다리는 200번의 연결 시도
        int attempts = 200;
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> done = new ArrayList<>();
        for (int i = 0; i < attempts; i++) {
            done.add(pool.submit(() -> {
                start.await();
                return hub.connect(STAFF_ID);
            }));
        }
        // when: 한꺼번에 출발시키고 모두 끝날 때까지 기다림
        start.countDown();
        for (Future<?> f : done) {
            f.get(10, TimeUnit.SECONDS);
        }
        pool.shutdown();

        // then: 사원 연결도 전체 연결도 정확히 10개
        assertThat(hub.connectionCount(STAFF_ID)).isEqualTo(RealtimeHub.MAX_PER_EMPLOYEE);
        assertThat(hub.connectionCount()).isEqualTo(RealtimeHub.MAX_PER_EMPLOYEE);
    }

    // 탭 ID 는 요청 헤더(X-Client-Id)에서 그대로 와서 JSON 에 들어간다. 따옴표·태그를 그대로 넣으면 JSON 이 깨지거나 다른 화면에 주입된다.
    @Test
    @DisplayName("자동 작업 신호는 바꾼 탭이 없고 이상한 탭 ID는 비운다")
    void jobSignalHasNoOriginTabAndDropsInvalidTabId() {
        // when & then: 탭 없음(자동 작업)은 빈 값, 따옴표·태그가 든 값도 빈 값, 영문·숫자·하이픈은 그대로
        assertThat(RealtimeHub.payload(null)).isEqualTo("{\"origin\":\"\"}");
        assertThat(RealtimeHub.payload("a\"}<script>")).isEqualTo("{\"origin\":\"\"}");
        assertThat(RealtimeHub.payload("3f2a-9c")).isEqualTo("{\"origin\":\"3f2a-9c\"}");
    }

    // --- 도움 ---

    /** 그 직원으로 로그인해 GET /api/realtime 을 열고, 비동기(SSE) 응답이 시작됐는지 확인한 뒤 돌려준다. */
    private MvcResult connect(long employeeId) throws Exception {
        return connect(employeeId, null);
    }

    /** 위와 같되 그 세션으로 연결한다(세션이 null 이면 세션 없이). */
    private MvcResult connect(long employeeId, MockHttpSession session) throws Exception {
        login(employeeId);
        MockHttpServletRequestBuilder request = get("/api/realtime");
        if (session != null) {
            request.session(session);
        }
        MvcResult result = mvc.perform(request).andReturn();
        assertThat(result.getRequest().isAsyncStarted()).isTrue();
        return result;
    }

    /** 그 번호의 일반 직원으로 로그인한 상태를 만든다. */
    private static void login(long id) {
        Employee employee = Employee.builder().email(id + "@company.com").name("직원" + id).role(Role.EMPLOYEE).build();
        ReflectionTestUtils.setField(employee, "id", id);
        UserPrincipal principal = UserPrincipal.from(employee);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }

    /** 지금까지 그 연결로 내려간 SSE 글 전체. */
    private static String content(MvcResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 서버가 연결을 끝냈는지(SseEmitter.complete → 비동기 결과가 정해진다) */
    private static boolean isClosed(MvcResult result) {
        return WebAsyncUtils.getAsyncManager(result.getRequest()).hasConcurrentResult();
    }

    /** 그 연결이 받은 "바뀜"(change) 신호 개수. */
    private static int signalCount(MvcResult result) {
        return content(result).split("event:change", -1).length - 1;
    }

    /** 보내기는 전용 스레드에서 하므로 잠깐 기다린다(최대 3초). */
    private static void waitUntil(Supplier<Boolean> condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
        while (!condition.get()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("3초 안에 신호가 오지 않았습니다");
            }
            Thread.sleep(20);
        }
        Thread.sleep(100); // 뒤따르는 신호가 있으면 마저 받는다
    }
}
