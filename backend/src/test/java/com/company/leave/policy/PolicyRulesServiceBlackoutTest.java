package com.company.leave.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import com.company.leave.leave.LeaveRequestService;
import com.company.leave.leave.LeaveRequestService.DateRange;
import com.company.leave.mail.AnnouncementMailTemplates.Change;
import com.company.leave.mail.AnnouncementMailTemplates.Schedule;
import com.company.leave.notification.AnnouncementMessenger;
import com.company.leave.policy.domain.BlackoutConflictMode;
import com.company.leave.policy.domain.BlackoutPeriod;
import com.company.leave.policy.domain.LeavePolicy;
import com.company.leave.policy.dto.PolicyRuleDtos;
import com.company.leave.policy.repository.BlackoutPeriodRepository;
import com.company.leave.policy.repository.ServiceAwardRuleRepository;
import com.company.leave.policy.repository.SpecialLeaveRuleRepository;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * 연차 사용 금지 기간(블랙아웃) 추가·수정·삭제({@code PolicyRulesService}): 겹치는 기존 휴가 처리와 전 직원 공지.
 *
 * <p>규칙 출처: docs/policy/policy-overview.md 5장 "사용 통제"·"금지 기간을 새로 정할 때 이미 있는 휴가".
 * 추가하면 기간 전체, 늘려 수정하면 새로 늘어난 날짜와 겹치는 휴가만 지금 정책({@code BlackoutConflictMode})대로
 * 처리하고, 이름만 바꾸거나 줄이면 처리하지 않는다(2bbe221). 추가·변경·삭제마다 공지가 간다(691566f).
 * 실제 반려·취소는 {@code LeaveRequestService.applyBlackout} 몫이라 여기서는 넘기는 날짜 구간과 방식만 본다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("블랙아웃 추가·변경·삭제 공지")
class PolicyRulesServiceBlackoutTest {

    private static final LocalDate D1 = LocalDate.of(2026, 12, 28);
    private static final LocalDate D2 = LocalDate.of(2026, 12, 31);

    @Mock private ServiceAwardRuleRepository awards;
    @Mock private SpecialLeaveRuleRepository specials;
    @Mock private BlackoutPeriodRepository blackouts;
    @Mock private AnnouncementMessenger messenger;
    @Mock private LeaveRequestService leaveRequestService;
    @Mock private PolicyService policyService;
    private final LeavePolicy policy = LeavePolicy.createDefault();

    private PolicyRulesService service;

    // 공통 준비: 기본 정책(겹치는 휴가 처리 = 승인된 휴가만 유지). D1~D2 = 2026-12-28 ~ 12-31, 저장한 관리자 = 7번
    @BeforeEach
    void setUp() {
        service = new PolicyRulesService(awards, specials, blackouts, messenger, leaveRequestService, policyService);
        lenient().when(policyService.getActivePolicy()).thenReturn(policy);
    }

    // --- 겹치는 기존 휴가 처리 ---

    // 새 금지 기간은 기간 전체가 "새 날짜"다. 처리 방식은 저장 시점의 정책 값을 써야 한다.
    @Test
    @DisplayName("추가하면 금지 기간 전체와 겹치는 휴가를 지금 정책대로 처리한다")
    void createHandlesLeaveOverlappingWholeBlackoutByCurrentMode() {
        // given: 정책이 "모두 취소"
        when(blackouts.save(any(BlackoutPeriod.class))).thenAnswer(inv -> inv.getArgument(0));
        policy.changeBlackoutConflictMode(BlackoutConflictMode.CANCEL_ALL);

        // when: 12-28 ~ 12-31 "결산 주간" 추가
        service.createBlackout(new PolicyRuleDtos.BlackoutRequest(D1, D2, "결산 주간"), 7L);

        // then: 12-28 ~ 12-31 전체와 겹치는 휴가를 "모두 취소"로, 처리자는 7번 관리자
        verify(leaveRequestService).applyBlackout("결산 주간", D1, D2, List.of(new DateRange(D1, D2)),
                BlackoutConflictMode.CANCEL_ALL, 7L);
    }

    // 원래 기간에 있던 휴가는 예전 정책으로 이미 유지된 것이라 다시 처리하면 안 된다. 늘어난 날짜만 넘긴다.
    @Test
    @DisplayName("늘려 수정하면 새로 늘어난 날짜만 처리한다")
    void extendingUpdateHandlesOnlyAddedDates() {
        // given: 기존 금지 기간은 12-28 하루
        when(blackouts.findById(5L)).thenReturn(Optional.of(new BlackoutPeriod(D1, D1, "결산")));

        // when: 12-28 ~ 12-31 로 늘려 수정
        service.updateBlackout(5L, new PolicyRuleDtos.BlackoutRequest(D1, D2, "결산 주간"), 7L);

        // then: 새로 늘어난 12-29 ~ 12-31 만 기본 방식(승인된 휴가만 유지)으로 처리
        verify(leaveRequestService).applyBlackout("결산 주간", D1, D2, List.of(new DateRange(D1.plusDays(1), D2)),
                BlackoutConflictMode.KEEP_APPROVED, 7L);
    }

    // 새 날짜가 없는 수정으로 기존 휴가가 반려·취소되면 안 된다.
    @Test
    @DisplayName("이름만 바꾸거나 기간을 줄이면 휴가를 처리하지 않는다")
    void renamingOrShrinkingHandlesNoLeave() {
        // given: 기존 금지 기간 12-28 ~ 12-31
        when(blackouts.findById(5L)).thenReturn(Optional.of(new BlackoutPeriod(D1, D2, "결산")));

        // when: 이름만 바꾸고, 이어서 12-29 ~ 12-31 로 줄임
        service.updateBlackout(5L, new PolicyRuleDtos.BlackoutRequest(D1, D2, "결산 주간"), 7L);
        service.updateBlackout(5L, new PolicyRuleDtos.BlackoutRequest(D1.plusDays(1), D2, "결산 주간"), 7L);

        // then: 휴가 처리는 한 번도 일어나지 않음
        verify(leaveRequestService, never()).applyBlackout(any(), any(), any(), anyList(), any(), any());
    }

    // 추가뿐 아니라 수정에서도 뒤집힌 기간을 막아야 한다. 거부되면 전 직원 공지도 나가면 안 된다.
    @Test
    @DisplayName("수정도 종료일이 시작일보다 빠르면 거부한다")
    void updateRejectsEndBeforeStart() {
        // given: 기존 금지 기간 12-28 ~ 12-31
        when(blackouts.findById(5L)).thenReturn(Optional.of(new BlackoutPeriod(D1, D2, "결산")));

        // when & then: 시작 12-31·종료 12-28 로 수정 → 입력 오류, 공지 없음
        assertThatThrownBy(() -> service.updateBlackout(5L, new PolicyRuleDtos.BlackoutRequest(D2, D1, "결산"), 7L))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
        verify(messenger, never()).blackout(any(), any(), any(), any());
    }

    // 늘어난 날짜 계산의 경계: 앞뒤 양쪽으로 늘린 경우, 그대로인 경우, 원래 기간과 아예 안 겹치게 옮긴 경우.
    @Test
    @DisplayName("새로 늘어난 날짜는 원래 기간 앞뒤로 나뉘고 겹치지 않으면 새 기간 전체다")
    void addedDatesSplitAroundOriginalOrWholeRangeWhenDisjoint() {
        // given: 원래 기간 10-19 ~ 10-23
        LocalDate d = LocalDate.of(2026, 10, 19);
        // when & then: 10-17 ~ 10-25 로 늘림 → 앞 10-17~18, 뒤 10-24~25 두 구간 / 같은 기간 → 없음 /
        // 10-29 ~ 10-30 으로 옮김 → 새 기간 전체
        assertThat(PolicyRulesService.addedDates(d, d.plusDays(4), d.minusDays(2), d.plusDays(6))).containsExactly(
                new DateRange(d.minusDays(2), d.minusDays(1)), new DateRange(d.plusDays(5), d.plusDays(6)));
        assertThat(PolicyRulesService.addedDates(d, d.plusDays(4), d, d.plusDays(4))).isEmpty();
        assertThat(PolicyRulesService.addedDates(d, d.plusDays(4), d.plusDays(10), d.plusDays(11)))
                .containsExactly(new DateRange(d.plusDays(10), d.plusDays(11)));
    }

    // 저장 전 확인 창의 명단(미리보기)이 실제 저장 때 처리할 날짜와 같아야 한다. 늘렸는지 여부는 화면 경고에 쓴다.
    @Test
    @DisplayName("미리보기는 등록이면 전체를 늘려 수정이면 늘어난 날짜만 보고 늘렸는지 알려 준다")
    void previewChecksWholeOnCreateAddedOnExtendAndReportsExtension() {
        // given: 5번 금지 기간은 12-28 하루, 처리될 휴가 없음
        when(blackouts.findById(5L)).thenReturn(Optional.of(new BlackoutPeriod(D1, D1, "결산")));
        LeaveRequestService.BlackoutPlan empty = new LeaveRequestService.BlackoutPlan(List.of(), List.of(), List.of());
        when(leaveRequestService.planBlackout(any(), any(), anyList(), any())).thenReturn(empty);

        // when: 12-28 ~ 12-31 을 새로 등록할 때와 5번을 그만큼 늘릴 때 미리보기
        PolicyRuleDtos.BlackoutImpact create = service.blackoutImpact(D1, D2, null);
        PolicyRuleDtos.BlackoutImpact extend = service.blackoutImpact(D1, D2, 5L);

        // then: 등록은 "늘림 아님"·전체 기간, 수정은 "늘림"·12-29 ~ 12-31 만, 방식은 지금 정책(승인된 휴가만 유지)
        assertThat(create.extended()).isFalse();
        assertThat(extend.extended()).isTrue();
        assertThat(create.mode()).isEqualTo(BlackoutConflictMode.KEEP_APPROVED);
        verify(leaveRequestService).planBlackout(D1, D2, List.of(new DateRange(D1, D2)), BlackoutConflictMode.KEEP_APPROVED);
        verify(leaveRequestService).planBlackout(D1, D2, List.of(new DateRange(D1.plusDays(1), D2)),
                BlackoutConflictMode.KEEP_APPROVED);
    }

    // 금지 기간이 생기면 재직 중인 전 직원이 알아야 한다(저장한 관리자 본인 제외는 AnnouncementMessenger 몫).
    @Test
    @DisplayName("추가하면 추가 공지를 보낸다")
    void createSendsCreatedNotice() {
        // given: 저장소는 받은 금지 기간을 그대로 저장
        when(blackouts.save(any(BlackoutPeriod.class))).thenAnswer(inv -> inv.getArgument(0));

        // when: 12-28 ~ 12-31 "결산 주간" 추가
        service.createBlackout(new PolicyRuleDtos.BlackoutRequest(D1, D2, "결산 주간"), 7L);

        // then: "추가" 공지(변경 전 내용 없음), 보낸 사람 7번
        verify(messenger).blackout(Change.CREATED, new Schedule("결산 주간", D1, D2, null), null, 7L);
    }

    // 변경 공지는 무엇이 어떻게 바뀌었는지 보여 주도록 변경 전 이름·기간을 함께 싣는다.
    @Test
    @DisplayName("변경하면 변경 전 내용과 함께 공지를 보낸다")
    void updateSendsNoticeWithPreviousContent() {
        // given: 기존 "결산" 12-28 하루
        when(blackouts.findById(5L)).thenReturn(Optional.of(new BlackoutPeriod(D1, D1, "결산")));

        // when: "결산 주간" 12-28 ~ 12-31 로 수정
        service.updateBlackout(5L, new PolicyRuleDtos.BlackoutRequest(D1, D2, "결산 주간"), 7L);

        // then: "변경" 공지에 새 내용과 변경 전 내용("결산" 12-28)
        verify(messenger).blackout(Change.UPDATED, new Schedule("결산 주간", D1, D2, null),
                new Schedule("결산", D1, D1, null), 7L);
    }

    // 최종 점검 R5(2026-11-27): 이름 앞뒤 공백만 바꿔 저장하면 받는 사람 눈에는 같은 글인데 전 직원에게 변경 안내가 갔다.
    // 이름은 앞뒤 공백을 지워 저장하므로 내용이 같아 안내가 나가지 않는다.
    @Test
    @DisplayName("이름 앞뒤 공백만 바꿔 저장하면 공백을 지워 저장하고 바뀐 것이 없는 안내를 만든다")
    void updateStripsNameSoSpacesAloneChangeNothing() {
        // given: 기존 "결산" 12-28 하루
        BlackoutPeriod period = new BlackoutPeriod(D1, D1, "결산");
        when(blackouts.findById(5L)).thenReturn(Optional.of(period));

        // when: 같은 기간, 이름 "  결산 " 으로 수정
        service.updateBlackout(5L, new PolicyRuleDtos.BlackoutRequest(D1, D1, "  결산 "), 7L);

        // then: 저장된 이름은 "결산", 변경 전후가 같은 내용으로 messenger 에 간다(같으면 messenger 가 보내지 않는다)
        assertThat(period.getName()).isEqualTo("결산");
        verify(messenger).blackout(Change.UPDATED, new Schedule("결산", D1, D1, null),
                new Schedule("결산", D1, D1, null), 7L);
    }

    // 삭제 공지는 지운 기간 내용으로 보내고, 이미 없는 기간을 지우면(중복 클릭 등) 오류도 공지도 없어야 한다.
    @Test
    @DisplayName("삭제하면 지운 기간으로 삭제 공지를 보내고 없는 기간이면 아무것도 하지 않는다")
    void deleteSendsNoticeForRemovedPeriodAndIgnoresMissing() {
        // given: 5번은 "결산 주간" 12-28 ~ 12-31, 6번은 없음
        BlackoutPeriod period = new BlackoutPeriod(D1, D2, "결산 주간");
        when(blackouts.findById(5L)).thenReturn(Optional.of(period));
        when(blackouts.findById(6L)).thenReturn(Optional.empty());

        // when: 5번과 6번을 지움
        service.deleteBlackout(5L, 7L);
        service.deleteBlackout(6L, 7L);

        // then: 5번만 지워지고 "삭제" 공지 한 번, 6번은 아무 공지 없음
        verify(blackouts).delete(period);
        verify(messenger).blackout(Change.DELETED, new Schedule("결산 주간", D1, D2, null), null, 7L);
        verifyNoMoreInteractions(messenger);
    }
}
