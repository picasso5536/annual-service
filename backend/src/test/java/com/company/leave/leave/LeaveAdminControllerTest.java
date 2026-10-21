package com.company.leave.leave;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.company.leave.backup.MaintenanceMode;
import com.company.leave.batch.JobRunRecorder;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.common.exception.GlobalExceptionHandler;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 관리자 수동 연차 부여의 응답: 겹치면 409, 일부 직원만 실패하면 200 과 실패 목록(오류 분석 M5). 권한은 SystemAdminManagementAccessTest. */
@DisplayName("관리자 수동 연차 부여 응답")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class LeaveAdminControllerTest {

    private final LeaveGrantService grants = mock(LeaveGrantService.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(
                        new LeaveAdminController(grants, new JobRunRecorder(jdbc), new MaintenanceMode()))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    private void 잠금_통과() {
        when(grants.exclusive(any())).thenAnswer(inv -> inv.<Supplier<?>>getArgument(0).get());
    }

    @Test
    void 일부_직원만_실패하면_200과_부여_수와_실패한_직원_이름을_준다() throws Exception {
        잠금_통과();
        when(grants.grantCurrentPeriods()).thenThrow(new LeaveGrantService.PartialFailure(18, List.of("홍길동", "김철수")));

        mvc.perform(post("/api/leave/admin/grant"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.granted").value(18))
                .andExpect(jsonPath("$.data.failed[0]").value("홍길동"))
                .andExpect(jsonPath("$.data.failed[1]").value("김철수"));
    }

    @Test
    void 연도를_정한_부여도_일부만_실패하면_200과_실패_목록을_준다() throws Exception {
        잠금_통과();
        when(grants.grantAll(2026)).thenThrow(new LeaveGrantService.PartialFailure(3, List.of("홍길동")));

        mvc.perform(post("/api/leave/admin/grant").param("year", "2026"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.year").value(2026))
                .andExpect(jsonPath("$.data.granted").value(3))
                .andExpect(jsonPath("$.data.failed[0]").value("홍길동"));
    }

    @Test
    void 모두_부여되면_빈_실패_목록을_준다() throws Exception {
        잠금_통과();
        when(grants.grantCurrentPeriods()).thenReturn(20);

        mvc.perform(post("/api/leave/admin/grant"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.granted").value(20))
                .andExpect(jsonPath("$.data.failed").isEmpty());
    }

    @Test
    void 이미_부여가_돌고_있으면_409로_안내하고_실행_기록을_덮어쓰지_않는다() throws Exception {
        when(grants.exclusive(any())).thenThrow(
                new BusinessException(ErrorCode.CONFLICT, LeaveGrantService.ALREADY_RUNNING));

        mvc.perform(post("/api/leave/admin/grant"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.message").value(LeaveGrantService.ALREADY_RUNNING));
        mvc.perform(post("/api/leave/admin/grant/20"))
                .andExpect(status().isConflict());

        verify(grants, never()).grantCurrentPeriods();
        verify(jdbc, never()).update(any(String.class), any(Object[].class));
    }
}
