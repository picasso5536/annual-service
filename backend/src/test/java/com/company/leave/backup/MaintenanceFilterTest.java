package com.company.leave.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.batch.HolidaySyncScheduler;
import com.company.leave.batch.JobRunRecorder;
import com.company.leave.batch.LeaveAccrualScheduler;
import jakarta.servlet.FilterChain;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.Signature;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.core.type.MethodMetadata;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.util.ClassUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * 점검 모드: 복원 중 API 는 503, 상태 조회는 로그인 없이 바로 답하고, 자동 작업은 건너뛴다.
 *
 * <p>복원은 DB 를 통째로 바꾸므로 그동안 들어온 요청·자동 작업이 DB 에 쓰면 복원 내용과 부딪힌다. 화면 파일은 계속 보내
 * 점검 안내 화면을 띄울 수 있게 한다. 건너뛴 자동 작업의 "건너뜀" 기록은 복원이 끝난 뒤에 쓴다(BUG-L6).
 * 근거: docs/developer/developer-reference.html 10-1장(데이터 복원 중)·10-2장(점검 모드 동안).
 */
@DisplayName("점검 모드")
class MaintenanceFilterTest {

    private final MaintenanceMode maintenance = new MaintenanceMode();
    private final MaintenanceFilter filter = new MaintenanceFilter(maintenance, JsonMapper.builder().build());

    /** 점검 모드 필터에 요청 하나를 보내고 응답을 돌려준다. */
    private MockHttpServletResponse call(String method, String uri, FilterChain chain) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest(method, uri), response, chain);
        return response;
    }

    // "/%61pi" 는 서버가 "/api" 로 풀어 처리하지만 "/api/" 로 시작하지 않아 예전 검사를 빠져나갔다.
    // 디코딩한 경로(RequestPaths)로 판단해 막는다. SEC-H1 과 같은 종류의 우회다.
    @Test
    @DisplayName("인코딩한 경로로도 점검 모드를 피하지 못한다")
    void encodedPathCannotBypassMaintenance() throws Exception {
        // given: 복원 중
        maintenance.begin();
        FilterChain chain = mock(FilterChain.class);

        // when: "a" 를 %61 로 인코딩한 API 경로로 요청
        MockHttpServletResponse response = call("GET", "/%61pi/employees", chain);

        // then: 503 이고 뒤로 넘기지 않았다
        assertThat(response.getStatus()).isEqualTo(503);
        org.mockito.Mockito.verifyNoInteractions(chain);
        maintenance.end();
    }

    // 모든 요청이 이 필터를 지나므로 평소에 무언가를 막으면 앱 전체가 멈춘다.
    @Test
    @DisplayName("평소에는 요청을 그대로 통과시킨다")
    void passesRequestsNormally() throws Exception {
        FilterChain chain = mock(FilterChain.class);

        // when & then: 점검 중이 아니면 API 요청을 뒤로 넘긴다
        assertThat(call("GET", "/api/employees", chain).getStatus()).isEqualTo(200);

        verify(chain).doFilter(any(), any());
    }

    // 화면은 code 가 MAINTENANCE 인 503 을 받아야 전체 화면 점검 안내를 띄운다(api/client.ts).
    @Test
    @DisplayName("복원 중에는 API 요청을 503으로 막는다")
    void blocksApiWith503DuringRestore() throws Exception {
        // given: 복원 중
        FilterChain chain = mock(FilterChain.class);
        maintenance.begin();

        // when: 휴가 신청
        MockHttpServletResponse response = call("POST", "/api/leave-requests", chain);

        // then: 503, 코드 MAINTENANCE 와 점검 안내 문구, 뒤로 넘기지 않음
        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getContentAsString()).contains("\"code\":\"MAINTENANCE\"").contains("시스템 점검 중입니다");
        verify(chain, never()).doFilter(any(), any());
    }

    // 화면 파일까지 막으면 새로 접속한 사람은 점검 안내 화면조차 볼 수 없다.
    @Test
    @DisplayName("복원 중에도 화면 파일은 보낸다")
    void servesFrontendFilesDuringRestore() throws Exception {
        // given: 복원 중
        FilterChain chain = mock(FilterChain.class);
        maintenance.begin();

        // when: 화면 스크립트 파일 요청
        call("GET", "/assets/index.js", chain);

        // then: 그대로 뒤로 넘긴다
        verify(chain).doFilter(any(), any());
    }

    // 복원 중에는 세션 표가 비고 DB 를 읽을 수 없다. 점검 안내 화면이 끝났는지 물어볼 길은 DB 없이 답해야 한다.
    @Test
    @DisplayName("상태 조회는 세션을 읽지 않고 바로 점검 여부를 답한다")
    void statusAnswersMaintenanceWithoutReadingSession() throws Exception {
        FilterChain chain = mock(FilterChain.class);

        // when & then: 평소에는 maintenance=false
        assertThat(call("GET", MaintenanceFilter.STATUS_PATH, chain).getContentAsString())
                .contains("\"maintenance\":false");
        // when: 복원 중 상태 조회
        maintenance.begin();
        MockHttpServletResponse during = call("GET", MaintenanceFilter.STATUS_PATH, chain);

        // then: 503 이 아닌 200 과 maintenance=true, 두 번 모두 뒤(세션·보안 필터)로 넘기지 않았다
        assertThat(during.getStatus()).isEqualTo(200);
        assertThat(during.getContentAsString()).contains("\"maintenance\":true");
        verify(chain, never()).doFilter(any(), any());
    }

    // 복원은 처리 중인 요청이 끝난 뒤 복원 전 백업을 뜬다. 요청 수를 세지 않으면 그 사이 저장된 것이 백업에서 빠진다.
    @Test
    @DisplayName("처리 중인 요청이 끝나기를 기다린다")
    void waitsForInFlightRequests() throws Exception {
        // given: 요청을 처리하는 도중에 "처리 중인 요청이 없는지" 150ms 기다려 보는 체인
        AtomicBoolean idleWhileRunning = new AtomicBoolean(true);
        FilterChain chain = (req, res) -> {
            try {
                idleWhileRunning.set(maintenance.awaitIdle(0, Duration.ofMillis(150)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };

        // when: API 요청 하나 처리
        call("GET", "/api/employees", chain);

        // then: 처리 중에는 비어 있지 않다고 보고, 끝난 뒤에는 바로 비었다고 본다
        assertThat(idleWhileRunning).isFalse();
        assertThat(maintenance.awaitIdle(0, Duration.ofMillis(10))).isTrue();
    }

    // @Scheduled 작업은 복원 중에도 시각이 되면 불린다. 복원 중에 DB 에 쓰면 복원 내용과 부딪힌다.
    @Test
    @DisplayName("복원 중에는 예약된 자동 작업을 건너뛴다")
    void skipsScheduledJobsDuringRestore() throws Throwable {
        // given: 점검 모드 감시 aspect 와 00:10 공휴일 동기화 작업
        MaintenanceSchedulingAspect aspect = new MaintenanceSchedulingAspect(maintenance, mock(JobRunRecorder.class));
        ProceedingJoinPoint pjp = scheduledJob(HolidaySyncScheduler.class, "dailySync");

        // when & then: 평소에는 실행한다
        aspect.skipDuringMaintenance(pjp);
        verify(pjp).proceed();

        // when & then: 복원 중에는 실행하지 않는다
        maintenance.begin();
        ProceedingJoinPoint during = scheduledJob(HolidaySyncScheduler.class, "dailySync");
        aspect.skipDuringMaintenance(during);
        verify(during, never()).proceed();
        maintenance.end();
    }

    // BUG-L6: 예전에는 로그에만 남아 자동화 탭에는 지난 결과가 그대로 보였다. 복원 중에는 DB 에 쓸 수 없어 끝난 뒤 남긴다.
    @Test
    @DisplayName("복원 중에 건너뛴 작업은 복원이 끝난 뒤 자동화 탭에 건너뜀으로 남긴다")
    void recordsSkippedJobsOnAutomationTabAfterRestore() throws Throwable {
        // given: 복원 중
        JobRunRecorder recorder = mock(JobRunRecorder.class);
        MaintenanceSchedulingAspect aspect = new MaintenanceSchedulingAspect(maintenance, recorder);
        maintenance.begin();

        // when: 공휴일 동기화와 촉진 자동 발송 시각이 됨
        aspect.skipDuringMaintenance(scheduledJob(HolidaySyncScheduler.class, "dailySync"));
        aspect.skipDuringMaintenance(scheduledJob(LeaveAccrualScheduler.class, "promotion"));
        verify(recorder, never()).skipped(any(), any()); // 복원하는 동안에는 DB 에 쓰지 않는다

        // when: 복원 끝
        maintenance.end();

        // then: 두 작업 모두 "건너뜀"으로 남는다
        verify(recorder).skipped(JobRunRecorder.HOLIDAY_SYNC, MaintenanceSchedulingAspect.SKIPPED);
        verify(recorder).skipped(JobRunRecorder.PROMOTION_AUTO, MaintenanceSchedulingAspect.SKIPPED);
    }

    // 새 @Scheduled 작업을 만들고 JOBS 에 넣지 않으면 실패한다(자동 백업·연차 부여는 @Scheduled 가 아니라 각 스케줄러가 따로 남김).
    // 어느 클래스에 만들어도 잡도록 앱 패키지 전체를 훑는다.
    @Test
    @DisplayName("예약된 자동 작업은 모두 건너뜀 기록 대상에 들어 있다")
    void allScheduledJobsAreInSkipRecordList() throws IOException {
        // given: 앱 패키지(com.company.leave)의 모든 클래스에서 @Scheduled 메서드를 "클래스.메서드" 이름으로 모은다
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        CachingMetadataReaderFactory readers = new CachingMetadataReaderFactory(resolver);
        List<String> scheduled = new ArrayList<>();
        for (Resource resource : resolver.getResources("classpath*:com/company/leave/**/*.class")) {
            AnnotationMetadata type = readers.getMetadataReader(resource).getAnnotationMetadata();
            for (MethodMetadata m : type.getAnnotatedMethods(Scheduled.class.getName())) {
                scheduled.add(ClassUtils.getShortName(type.getClassName()) + "." + m.getMethodName());
            }
        }

        // then: 훑기가 실제로 작업을 찾았고(지금은 공휴일 동기화·촉진 발송), 찾은 작업마다 JOBS 에 있다
        assertThat(scheduled).as("찾은 @Scheduled 작업")
                .contains("HolidaySyncScheduler.dailySync", "LeaveAccrualScheduler.promotion");
        assertThat(MaintenanceSchedulingAspect.JOBS).containsKeys(scheduled.toArray(String[]::new));
    }

    // 점검 중이 아닐 때 맡긴 일까지 "끝난 뒤"로 미루면, 다음 복원이 올 때까지 영영 실행되지 않는다.
    @Test
    @DisplayName("점검이 끝난 뒤 맡긴 일은 바로 한다")
    void runsTaskImmediatelyAfterMaintenanceEnds() {
        AtomicBoolean done = new AtomicBoolean();

        // when: 점검 중이 아닐 때 "점검 끝난 뒤에 할 일"을 맡김
        maintenance.runAfterEnd(() -> done.set(true));

        // then: 바로 실행됐다
        assertThat(done).isTrue();
    }

    /** 주어진 클래스·메서드 이름을 가진 예약 작업 호출(가짜)을 만든다. */
    private static ProceedingJoinPoint scheduledJob(Class<?> type, String method) {
        ProceedingJoinPoint pjp = mock(ProceedingJoinPoint.class);
        Signature signature = mock(Signature.class);
        when(signature.getDeclaringType()).thenReturn(type);
        when(signature.getName()).thenReturn(method);
        when(pjp.getSignature()).thenReturn(signature);
        return pjp;
    }
}
