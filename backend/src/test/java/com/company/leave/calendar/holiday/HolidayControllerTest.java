package com.company.leave.calendar.holiday;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.company.leave.calendar.domain.Holiday;
import com.company.leave.calendar.repository.HolidayRepository;
import com.company.leave.common.dto.ApiResponse;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.prepost.PreAuthorize;

/**
 * 공휴일 컨트롤러의 응답 모양과 오류 변환을 컨트롤러 객체를 직접 불러 검증한다(인가는 HolidayControllerAccessTest).
 * 수동 동기화 실패는 화면에 보일 문구로 바꿔야 하고, 공휴일 API 문구(우리가 쓴 것)는 원인으로 함께 보여 준다.
 * 근거: docs/developer/developer-guide.md 9장(공휴일 동기화), HolidayController#sync 주석.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("공휴일 관리자 API")
class HolidayControllerTest {

    @Mock
    private HolidayRepository holidayRepository;
    @Mock
    private HolidaySyncService syncService;

    private HolidayController controller;

    // 가짜 저장소·동기화 서비스와 실제 점검 모드(점검 중 아님)로 컨트롤러를 만든다
    @BeforeEach
    void setUp() {
        controller = new HolidayController(holidayRepository, syncService,
                new com.company.leave.backup.MaintenanceMode());
    }

    // 1월 1일·12월 31일 공휴일이 빠지지 않게 조회 경계가 그해 전체인지 본다
    @Test
    @DisplayName("연도별 목록은 그해 1월 1일부터 12월 31일까지 날짜와 이름을 돌려준다")
    void yearListReturnsDatesAndNamesFromJan1ToDec31() {
        // given: 2027-01-01 ~ 12-31 조회 때만 공휴일 두 건이 나온다
        when(holidayRepository.findByDateBetweenOrderByDateAsc(LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 31)))
                .thenReturn(List.of(new Holiday(LocalDate.of(2027, 1, 1), "1월1일"),
                        new Holiday(LocalDate.of(2027, 5, 3), "대체공휴일(노동절)")));

        // when: 2027년 목록을 요청한다
        ApiResponse<List<HolidayController.HolidayResponse>> response = controller.list(2027);

        // then: 성공이고 날짜·이름 두 건이 순서대로 온다
        assertThat(response.success()).isTrue();
        assertThat(response.data()).containsExactly(
                new HolidayController.HolidayResponse(LocalDate.of(2027, 1, 1), "1월1일"),
                new HolidayController.HolidayResponse(LocalDate.of(2027, 5, 3), "대체공휴일(노동절)"));
    }

    // 화면은 추가·삭제된 공휴일과 조정된 휴가 수를 보여 준다. 결과를 가공하지 않고 넘겨야 한다
    @Test
    @DisplayName("수동 동기화는 동기화 결과를 그대로 돌려준다")
    void manualSyncReturnsSyncResult() {
        // given: 동기화 서비스가 공휴일 한 건 추가, 휴가 한 건 조정 결과를 돌려준다
        HolidaySyncService.SyncResult result = new HolidaySyncService.SyncResult(2027,
                List.of(new HolidaySyncService.NamedDate(LocalDate.of(2027, 5, 3), "대체공휴일(노동절)")),
                List.of(), List.of(), 1, BigDecimal.ONE);
        when(syncService.syncManually(2027)).thenReturn(result);

        // when & then: 응답 data 가 그 결과 객체 그대로다
        assertThat(controller.sync(2027).data()).isSameAs(result);
    }

    // 공휴일 API 예외가 그대로 나가면 500 이 된다. 정해진 오류 코드로 바꾸고 원인(resultCode 등)은 문구에 붙여 관리자가 알 수 있게 한다
    @Test
    @DisplayName("공휴일 API가 실패하면 동기화 실패 오류와 원인을 함께 알린다")
    void holidayApiFailureReportsSyncErrorWithCause() {
        // given: 동기화 중 공휴일 API 가 resultCode 22 로 실패한다
        when(syncService.syncManually(2027)).thenThrow(new HolidayApiException("공휴일 API 오류 resultCode=22"));

        // when & then: HOLIDAY_SYNC_FAILED 업무 예외이고 문구에 resultCode=22 가 담긴다
        assertThatThrownBy(() -> controller.sync(2027))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.HOLIDAY_SYNC_FAILED);
                    assertThat(ex.getMessage()).contains("resultCode=22");
                });
    }

    // 누군가 클래스 전체에 권한을 걸거나 동기화 권한을 바꾸면 바로 알 수 있게 애너테이션 자체를 확인한다
    @Test
    @DisplayName("목록은 권한 제한이 없고 수동 동기화만 인사 관리자와 시스템 관리자가 호출할 수 있다")
    void listIsOpenButManualSyncIsHrOrSystemAdminOnly() throws Exception {
        // when & then: 클래스·목록에는 @PreAuthorize 가 없다
        assertThat(HolidayController.class.getAnnotation(PreAuthorize.class)).isNull();
        assertThat(HolidayController.class.getMethod("list", int.class).getAnnotation(PreAuthorize.class)).isNull();

        // when & then: 동기화에는 인사관리자·시스템 관리자만 허용하는 규칙이 붙어 있다
        PreAuthorize rule = HolidayController.class.getMethod("sync", int.class).getAnnotation(PreAuthorize.class);
        assertThat(rule).isNotNull();
        assertThat(rule.value()).isEqualTo("hasAnyRole('HR_ADMIN','SYSTEM_ADMIN')");
    }
}
