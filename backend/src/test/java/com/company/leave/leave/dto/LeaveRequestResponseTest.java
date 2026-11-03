package com.company.leave.leave.dto;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.leave.employee.domain.Employee;
import com.company.leave.leave.domain.LeaveRequest;
import com.company.leave.leave.domain.LeaveType;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 휴가 신청 응답에 기간별 차감 몫(이번 기간·다음 기간)이 담기는지. 화면은 다음 기간 몫이 있을 때만 나눠 보여 준다.
 *
 * <p>규칙 출처: policy-overview 1장(기산일을 걸친 휴가는 기산일 전·후 기간에서 나눠 차감). 응답의
 * {@code currentPeriodDays} = 차감 일수 − 다음 기간 몫, {@code nextPeriodDays} = 다음 기간 몫(commit ec72506).
 */
@DisplayName("휴가 신청 응답의 기간별 차감")
class LeaveRequestResponseTest {

    private final LeaveType annual = new LeaveType("ANNUAL", "연차", new BigDecimal("1.0"), true, false, true, "#000", 1);

    // 신청한 뒤에도 "이번 기간 1일 + 다음 기간 2일"처럼 나눠 보여 주려면 응답에 두 몫이 따로 있어야 한다.
    @Test
    @DisplayName("기산일을 걸친 휴가는 이번 기간과 다음 기간 몫을 나눠 담는다")
    void leaveSpanningStartDateSplitsCurrentAndNextShares() {
        // given: 3일 차감 중 2일이 다음 기간 몫인 휴가
        // when: 응답으로 변환
        LeaveRequestDtos.Response r = LeaveRequestDtos.Response.from(leaveRequest("3", "2"));

        // then: 이번 기간 1일, 다음 기간 2일
        assertThat(r.currentPeriodDays()).isEqualByComparingTo("1");
        assertThat(r.nextPeriodDays()).isEqualByComparingTo("2");
    }

    // 대부분의 휴가는 한 기간 안에 있다. 이때 다음 기간 몫은 null 이 아닌 0이어야 화면이 나눠 보여 주지 않는다.
    @Test
    @DisplayName("기산일을 걸치지 않으면 다음 기간 몫은 0이다")
    void nextShareIsZeroWhenNotSpanningStartDate() {
        // given: 2일 모두 이번 기간에서 차감되는 휴가
        // when: 응답으로 변환
        LeaveRequestDtos.Response r = LeaveRequestDtos.Response.from(leaveRequest("2", "0"));

        // then: 이번 기간 2일, 다음 기간 0일
        assertThat(r.currentPeriodDays()).isEqualByComparingTo("2");
        assertThat(r.nextPeriodDays()).isEqualByComparingTo("0");
    }

    // withInbox·withRequestWarning 은 레코드를 새로 만든다. 칸 하나를 빠뜨리면 결재함·신청 응답에서 몫이 사라진다.
    @Test
    @DisplayName("결재함용으로 바꿔도 기간별 몫은 그대로다")
    void approvalViewKeepsPerPeriodShares() {
        // when: 기산일을 걸친 휴가를 결재함용으로 바꾸고 신청 안내까지 붙임
        LeaveRequestDtos.Response r = LeaveRequestDtos.Response.from(leaveRequest("3", "2")).withInbox(false, null)
                .withRequestWarning("안내");

        // then: 이번 기간 1일, 다음 기간 2일이 그대로 남음
        assertThat(r.currentPeriodDays()).isEqualByComparingTo("1");
        assertThat(r.nextPeriodDays()).isEqualByComparingTo("2");
    }

    // 2026 기간에 신청한 2027-03-12(금)~03-16(화) 연차. 차감 일수와 다음 기간 몫만 바꿔 가며 쓴다.
    private LeaveRequest leaveRequest(String deducted, String nextPart) {
        Employee employee = Employee.builder().email("user@company.com").passwordHash("h").name("홍길동").build();
        ReflectionTestUtils.setField(employee, "id", 10L);
        LeaveRequest r = new LeaveRequest(employee, annual, LocalDate.of(2027, 3, 12), LocalDate.of(2027, 3, 16),
                new BigDecimal(deducted), new BigDecimal(deducted), 2026, "사유");
        r.assignPeriods(2026, new BigDecimal(nextPart));
        return r;
    }
}
