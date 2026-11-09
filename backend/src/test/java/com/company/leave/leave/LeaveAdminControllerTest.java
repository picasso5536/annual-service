package com.company.leave.leave;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.audit.AuditService;
import com.company.leave.backup.MaintenanceMode;
import com.company.leave.batch.JobRunRecorder;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.common.exception.GlobalExceptionHandler;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 관리자 수동 연차 부여의 응답: 겹치면 409, 일부 직원만 실패하면 200 과 실패 목록(오류 분석 M5). 권한은 SystemAdminManagementAccessTest.
 *
 * <p>정책 화면의 "연차 부여·재계산" 버튼(POST /api/leave/admin/grant, /grant/{employeeId})이 대상이다.
 * 커밋 db9df0a 전에는 실행 중에 또 누르면 자동화 탭의 "실행 중" 기록을 덮어썼고, 한 명만 실패해도 전체가 500 이었다.
 * 지금은 이미 돌고 있으면 409, 일부 직원만 실패하면 나머지는 부여된 채 200 + 실패한 직원 이름(자동화 탭에는 실패로 남음).
 * 실행 기록(JobRunRecorder)은 실제 객체에 가짜 JdbcTemplate 을 넣어, 기록 쓰기가 일어났는지 볼 수 있게 했다.
 */
@DisplayName("관리자 수동 연차 부여 응답")
class LeaveAdminControllerTest {

    private final LeaveGrantService grants = mock(LeaveGrantService.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private MockMvc mvc;

    // 준비: 가짜 부여 서비스, 가짜 DB 를 쓰는 실제 실행 기록기, 복원 중이 아닌 점검 모드로 컨트롤러를 만든다(권한 검사 없음)
    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(
                        new LeaveAdminController(grants, new JobRunRecorder(jdbc, null, null, mock(AuditService.class)), new MaintenanceMode()))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 준비: 다른 부여가 돌고 있지 않아 전 직원 부여 잠금을 바로 얻는 상황
    private void lockAcquired() {
        when(grants.exclusive(any())).thenAnswer(inv -> inv.<Supplier<?>>getArgument(0).get());
    }

    // 오류 분석 M5: 한 명 실패로 전체를 500 으로 돌려주면 이미 부여된 18명까지 실패처럼 보인다. 200 + 실패 이름을 준다.
    @Test
    @DisplayName("일부 직원만 실패하면 200과 부여 수와 실패한 직원 이름을 준다")
    void partialFailureReturns200WithCountAndFailedNames() throws Exception {
        // given: 지금 기간 부여에서 18명 부여, 홍길동·김철수 실패
        lockAcquired();
        when(grants.grantCurrentPeriods()).thenThrow(new LeaveGrantService.PartialFailure(18,
                List.of(new LeaveGrantService.PartialFailure.Failed(7L, "홍길동"),
                        new LeaveGrantService.PartialFailure.Failed(8L, "김철수"))));

        // when & then: 연도 없이 부여 → 200, 부여 18, 실패 [홍길동, 김철수]
        mvc.perform(post("/api/leave/admin/grant"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.granted").value(18))
                .andExpect(jsonPath("$.data.failed[0]").value("홍길동"))
                .andExpect(jsonPath("$.data.failed[1]").value("김철수"));
    }

    // 연도를 정한 부여는 다른 경로(grantAll)라 따로 확인한다. M5 전에는 한 트랜잭션이라 한 명 실패로 전부 되돌아갔다.
    @Test
    @DisplayName("연도를 정한 부여도 일부만 실패하면 200과 실패 목록을 준다")
    void yearGrantPartialFailureReturns200WithFailures() throws Exception {
        // given: 2026년 부여에서 3명 부여, 홍길동 실패
        lockAcquired();
        when(grants.grantAll(2026)).thenThrow(new LeaveGrantService.PartialFailure(3,
                List.of(new LeaveGrantService.PartialFailure.Failed(7L, "홍길동"))));

        // when & then: year=2026 부여 → 200, 연도 2026, 부여 3, 실패 [홍길동]
        mvc.perform(post("/api/leave/admin/grant").param("year", "2026"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.year").value(2026))
                .andExpect(jsonPath("$.data.granted").value(3))
                .andExpect(jsonPath("$.data.failed[0]").value("홍길동"));
    }

    // 성공 응답도 같은 모양(failed 키가 빈 목록)이어야 화면이 실패 안내를 띄우지 않는다.
    @Test
    @DisplayName("모두 부여되면 빈 실패 목록을 준다")
    void fullSuccessReturnsEmptyFailures() throws Exception {
        // given: 20명 모두 부여 성공
        lockAcquired();
        when(grants.grantCurrentPeriods()).thenReturn(20);

        // when & then: 200, 부여 20, 실패 목록 비어 있음
        mvc.perform(post("/api/leave/admin/grant"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.granted").value(20))
                .andExpect(jsonPath("$.data.failed").isEmpty());
    }

    // 오류 분석 M5: 01:00 작업이나 다른 관리자의 부여가 도는 중에 누르면, 기다리거나 자동화 탭의 "실행 중" 기록을
    // 덮어쓰지 말고 바로 409 로 안내해야 한다. 전체 부여와 직원 한 명 부여 모두 같은 잠금을 쓴다.
    @Test
    @DisplayName("이미 부여가 돌고 있으면 409로 안내하고 실행 기록을 덮어쓰지 않는다")
    void returns409WithoutOverwritingRunWhenGrantRunning() throws Exception {
        // given: 부여 잠금을 다른 실행이 잡고 있음
        when(grants.exclusive(any())).thenThrow(
                new BusinessException(ErrorCode.CONFLICT, LeaveGrantService.ALREADY_RUNNING));

        // when & then: 전체 부여는 409 와 "이미 실행 중" 안내, 20번 직원 부여도 409
        mvc.perform(post("/api/leave/admin/grant"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.message").value(LeaveGrantService.ALREADY_RUNNING));
        mvc.perform(post("/api/leave/admin/grant/20"))
                .andExpect(status().isConflict());

        // then: 부여를 실행하지 않고, 실행 기록 테이블에도 쓰지 않음
        verify(grants, never()).grantCurrentPeriods();
        verify(jdbc, never()).update(any(String.class), any(Object[].class));
    }
}
