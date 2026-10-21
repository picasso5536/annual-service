package com.company.leave.common.exception;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.common.dto.ApiResponse;
import com.company.leave.leave.domain.LeaveBalance;
import com.company.leave.leave.domain.LeaveRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

/**
 * 동시 처리 충돌(낙관적 잠금 @Version) 응답: 두 사람이 같은 행을 동시에 고치면 늦은 쪽은 500 이 아니라 409 와 사람이 읽을
 * 안내를 받는다. 휴가 신청이면 "이미 처리된 신청", 잔액 등 다른 행이면 "잠시 후 다시 시도"로 나눈다.
 * 근거: docs/developer/developer-guide.md 11장(휴가 결재와 동시 처리).
 */
@DisplayName("동시 처리 충돌 응답")
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class GlobalExceptionHandlerOptimisticLockTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    // 팀장과 인사관리자가 같은 신청을 동시에 승인·반려하는 일이 실제로 있다. 늦은 쪽은 다시 시도할 것이 아니라 결과를 확인해야 한다.
    @Test
    void 같은_휴가_신청을_동시에_처리하면_늦은_쪽은_이미_처리된_신청이라는_409를_받는다() {
        // when & then: 휴가 신청 행 충돌은 409 와 "이미 처리된 신청입니다"
        ResponseEntity<ApiResponse<Void>> response = handler.handleOptimisticLock(
                new ObjectOptimisticLockingFailureException(LeaveRequest.class, 10L));

        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(response.getBody().error().message()).contains("이미 처리된 신청입니다");
    }

    // 잔액 행 충돌은 같은 직원의 다른 처리와 겹친 것뿐이라 다시 하면 된다. "이미 처리된 신청"이라고 하면 틀린 안내다.
    @Test
    void 잔액_등_다른_충돌은_다시_시도하라는_409를_받는다() {
        // when & then: 잔액 행 충돌은 409 와 "잠시 후 다시 시도"
        ResponseEntity<ApiResponse<Void>> response = handler.handleOptimisticLock(
                new ObjectOptimisticLockingFailureException(LeaveBalance.class, 3L));

        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(response.getBody().error().message()).contains("잠시 후 다시 시도");
    }
}
