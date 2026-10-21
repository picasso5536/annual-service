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
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.Signature;
import org.springframework.scheduling.annotation.Scheduled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/** 점검 모드: 복원 중 API 는 503, 상태 조회는 로그인 없이 바로 답하고, 자동 작업은 건너뛴다. */
@DisplayName("점검 모드")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class MaintenanceFilterTest {

    private final MaintenanceMode maintenance = new MaintenanceMode();
    private final MaintenanceFilter filter = new MaintenanceFilter(maintenance, JsonMapper.builder().build());

    private MockHttpServletResponse call(String method, String uri, FilterChain chain) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest(method, uri), response, chain);
        return response;
    }

    @Test
    void 인코딩한_경로로도_점검_모드를_피하지_못한다() throws Exception {
        maintenance.begin();
        FilterChain chain = mock(FilterChain.class);

        MockHttpServletResponse response = call("GET", "/%61pi/employees", chain);

        assertThat(response.getStatus()).isEqualTo(503);
        org.mockito.Mockito.verifyNoInteractions(chain);
        maintenance.end();
    }

    @Test
    void 평소에는_요청을_그대로_통과시킨다() throws Exception {
        FilterChain chain = mock(FilterChain.class);

        assertThat(call("GET", "/api/employees", chain).getStatus()).isEqualTo(200);

        verify(chain).doFilter(any(), any());
    }

    @Test
    void 복원_중에는_API_요청을_503으로_막는다() throws Exception {
        FilterChain chain = mock(FilterChain.class);
        maintenance.begin();

        MockHttpServletResponse response = call("POST", "/api/leave-requests", chain);

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getContentAsString()).contains("\"code\":\"MAINTENANCE\"").contains("시스템 점검 중입니다");
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void 복원_중에도_화면_파일은_보낸다() throws Exception {
        FilterChain chain = mock(FilterChain.class);
        maintenance.begin();

        call("GET", "/assets/index.js", chain);

        verify(chain).doFilter(any(), any());
    }

    @Test
    void 상태_조회는_세션을_읽지_않고_바로_점검_여부를_답한다() throws Exception {
        FilterChain chain = mock(FilterChain.class);

        assertThat(call("GET", MaintenanceFilter.STATUS_PATH, chain).getContentAsString())
                .contains("\"maintenance\":false");
        maintenance.begin();
        MockHttpServletResponse during = call("GET", MaintenanceFilter.STATUS_PATH, chain);

        assertThat(during.getStatus()).isEqualTo(200);
        assertThat(during.getContentAsString()).contains("\"maintenance\":true");
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void 처리_중인_요청이_끝나기를_기다린다() throws Exception {
        AtomicBoolean idleWhileRunning = new AtomicBoolean(true);
        FilterChain chain = (req, res) -> {
            try {
                idleWhileRunning.set(maintenance.awaitIdle(0, Duration.ofMillis(150)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };

        call("GET", "/api/employees", chain);

        assertThat(idleWhileRunning).isFalse();
        assertThat(maintenance.awaitIdle(0, Duration.ofMillis(10))).isTrue();
    }

    @Test
    void 복원_중에는_예약된_자동_작업을_건너뛴다() throws Throwable {
        MaintenanceSchedulingAspect aspect = new MaintenanceSchedulingAspect(maintenance, mock(JobRunRecorder.class));
        ProceedingJoinPoint pjp = 예약_작업(HolidaySyncScheduler.class, "dailySync");

        aspect.skipDuringMaintenance(pjp);
        verify(pjp).proceed();

        maintenance.begin();
        ProceedingJoinPoint during = 예약_작업(HolidaySyncScheduler.class, "dailySync");
        aspect.skipDuringMaintenance(during);
        verify(during, never()).proceed();
        maintenance.end();
    }

    @Test
    void 복원_중에_건너뛴_작업은_복원이_끝난_뒤_자동화_탭에_건너뜀으로_남긴다() throws Throwable {
        JobRunRecorder recorder = mock(JobRunRecorder.class);
        MaintenanceSchedulingAspect aspect = new MaintenanceSchedulingAspect(maintenance, recorder);
        maintenance.begin();

        aspect.skipDuringMaintenance(예약_작업(HolidaySyncScheduler.class, "dailySync"));
        aspect.skipDuringMaintenance(예약_작업(LeaveAccrualScheduler.class, "dailyRecompute"));
        aspect.skipDuringMaintenance(예약_작업(LeaveAccrualScheduler.class, "promotion"));
        verify(recorder, never()).skipped(any(), any()); // 복원하는 동안에는 DB 에 쓰지 않는다

        maintenance.end();

        verify(recorder).skipped(JobRunRecorder.HOLIDAY_SYNC, MaintenanceSchedulingAspect.SKIPPED);
        verify(recorder).skipped(JobRunRecorder.LEAVE_GRANT, MaintenanceSchedulingAspect.SKIPPED);
        verify(recorder).skipped(JobRunRecorder.PROMOTION_AUTO, MaintenanceSchedulingAspect.SKIPPED);
    }

    @Test
    void 예약된_자동_작업은_모두_건너뜀_기록_대상에_들어_있다() {
        // 새 @Scheduled 작업을 만들고 JOBS 에 넣지 않으면 실패한다(자동 백업은 AutoBackupScheduler 가 따로 남김)
        for (Class<?> type : List.of(HolidaySyncScheduler.class, LeaveAccrualScheduler.class)) {
            for (Method m : type.getDeclaredMethods()) {
                if (m.isAnnotationPresent(Scheduled.class)) {
                    assertThat(MaintenanceSchedulingAspect.JOBS)
                            .containsKey(type.getSimpleName() + "." + m.getName());
                }
            }
        }
    }

    @Test
    void 점검이_끝난_뒤_맡긴_일은_바로_한다() {
        AtomicBoolean done = new AtomicBoolean();

        maintenance.runAfterEnd(() -> done.set(true));

        assertThat(done).isTrue();
    }

    private static ProceedingJoinPoint 예약_작업(Class<?> type, String method) {
        ProceedingJoinPoint pjp = mock(ProceedingJoinPoint.class);
        Signature signature = mock(Signature.class);
        when(signature.getDeclaringType()).thenReturn(type);
        when(signature.getName()).thenReturn(method);
        when(pjp.getSignature()).thenReturn(signature);
        return pjp;
    }
}
