package com.company.leave.leave;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.employee.EmployeeService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * 신규 사용자 생성 뒤 첫 연차 부여: 지금 연차 기간을 부여하고, 실패해도 사용자 생성에는 영향을 주지 않는다.
 *
 * <p>{@code EmployeeLeaveInitListener} 는 사용자 생성 트랜잭션이 커밋된 뒤 별도 트랜잭션에서 돈다.
 * 매일 부여 작업(policy-overview 2·10장)을 기다리지 않고 새 직원에게 바로 이번 기간 연차를 주기 위한 것이다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("신규 사용자 첫 연차 부여")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class EmployeeLeaveInitListenerTest {

    @Mock private LeaveGrantService leaveGrantService;
    @InjectMocks private EmployeeLeaveInitListener listener;

    // 새 직원이 다음 날 부여 작업 전까지 잔액 0으로 보이지 않도록, 생성 직후 이번 기간 연차를 준다.
    @Test
    void 사용자가_생기면_그_직원의_지금_연차_기간을_부여한다() {
        // when: 10번 직원 생성 이벤트(커밋 뒤)
        listener.onEmployeeCreated(new EmployeeService.EmployeeCreatedEvent(10L));

        // then: 그 직원의 지금 연차 기간 부여를 요청
        verify(leaveGrantService).grantCurrentPeriod(10L);
    }

    // 첫 부여는 부차적 작업이다. 실패해도 이미 커밋된 사용자 생성을 깨지 않고 로그만 남겨야 한다.
    @Test
    void 부여에_실패해도_예외를_밖으로_던지지_않는다() {
        // given: 연차 부여가 DB 오류로 실패
        when(leaveGrantService.grantCurrentPeriod(10L)).thenThrow(new IllegalStateException("DB 오류"));

        // when & then: 생성 이벤트 처리에서 예외가 밖으로 나가지 않음(다음 날 부여 작업이 다시 채움)
        assertThatCode(() -> listener.onEmployeeCreated(new EmployeeService.EmployeeCreatedEvent(10L)))
                .doesNotThrowAnyException();
    }
}
