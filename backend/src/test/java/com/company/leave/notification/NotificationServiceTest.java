package com.company.leave.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.notification.domain.Notification;
import com.company.leave.notification.dto.NotificationResponse;
import com.company.leave.notification.repository.NotificationRepository;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 앱 알림: 저장, 최신순 목록(개수 제한), 읽지 않은 개수, 모두 읽음.
 * 알림의 type·link 는 화면 종 아이콘의 버튼과 제목 색을 정하므로 받은 그대로 저장해야 한다.
 * 근거: docs/developer/developer-reference.html 11-2장(화면 알림), CLAUDE.md(LeaveMessenger 알림 type·link).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("앱 알림")
class NotificationServiceTest {

    @Mock private NotificationRepository repository;

    private NotificationService service;

    // 가짜 저장소로 알림 서비스를 만든다
    @BeforeEach
    void setUp() {
        service = new NotificationService(repository);
    }

    // 새 알림이 읽음으로 저장되면 종 아이콘 숫자가 늘지 않아 놓친다. 받는 사람·종류·제목·문구·링크·만든 시각도 모두 남아야 한다
    @Test
    @DisplayName("알림을 보내면 읽지 않은 상태로 저장한다")
    void sendSavesNotificationAsUnread() {
        // when: 직원 10에게 휴가 승인 알림을 보낸다
        service.notify(10L, "LEAVE_APPROVED", "휴가 승인", "2026-10-05 연차가 승인되었습니다.", "/my-leaves");

        // then: 넘긴 값 그대로, 읽지 않음, 만든 시각이 채워진 채 저장됐다
        ArgumentCaptor<Notification> saved = ArgumentCaptor.forClass(Notification.class);
        verify(repository).save(saved.capture());
        Notification n = saved.getValue();
        assertThat(n.getEmployeeId()).isEqualTo(10L);
        assertThat(n.getType()).isEqualTo("LEAVE_APPROVED");
        assertThat(n.getTitle()).isEqualTo("휴가 승인");
        assertThat(n.getMessage()).isEqualTo("2026-10-05 연차가 승인되었습니다.");
        assertThat(n.getLink()).isEqualTo("/my-leaves");
        assertThat(n.isRead()).isFalse();
        assertThat(n.getCreatedAt()).isNotNull();
    }

    // 알림은 계속 쌓이므로 전부 읽지 않고 최신 몇 건만 가져온다. 최신순 정렬은 저장소 메서드(OrderByCreatedAtDesc)가 하고,
    // 서비스는 본인 ID·0쪽·요청 개수로 물어 받은 순서 그대로 응답으로 바꾼다. 읽음 여부가 바르게 실려야 화면이 구분해 그린다
    @Test
    @DisplayName("목록은 본인 ID 로 0쪽 요청 개수만큼 최신순 저장소 조회를 하고 받은 순서 그대로 돌려준다")
    void listQueriesNewestFirstRepositoryWithOwnIdFirstPageAndKeepsOrder() {
        // given: 저장소는 최신순으로 둘째 알림(안 읽음), 첫 알림(읽음)을 준다
        Notification readNotification = notification(1L, "첫 알림");
        readNotification.markRead();
        when(repository.findByEmployeeIdOrderByCreatedAtDesc(10L, PageRequest.of(0, 20)))
                .thenReturn(List.of(notification(2L, "둘째 알림"), readNotification));

        // when: 20건을 요청한다
        List<NotificationResponse> list = service.list(10L, 20);

        // then: 순서·제목·읽음 여부가 그대로이고, 저장소에는 0쪽 20건으로 물었다
        assertThat(list).extracting(NotificationResponse::id, NotificationResponse::title, NotificationResponse::read)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(2L, "둘째 알림", false),
                        org.assertj.core.groups.Tuple.tuple(1L, "첫 알림", true));
        ArgumentCaptor<Pageable> page = ArgumentCaptor.forClass(Pageable.class);
        verify(repository).findByEmployeeIdOrderByCreatedAtDesc(org.mockito.ArgumentMatchers.eq(10L), page.capture());
        assertThat(page.getValue().getPageNumber()).isZero();
        assertThat(page.getValue().getPageSize()).isEqualTo(20);
    }

    // 종 아이콘 숫자: 세는 일은 저장소 메서드(countByEmployeeIdAndReadFalse)가 하고, 서비스는 본인 ID 로 물은 값을
    // 그대로 돌려준다. 다른 ID 로 물으면 엄격한 stub 이 맞지 않아 실패한다
    @Test
    @DisplayName("읽지 않은 알림 수는 본인 ID 로 조회한 값을 그대로 돌려준다")
    void unreadCountReturnsRepositoryCountForOwnId() {
        // given: 직원 10의 읽지 않은 알림 수를 저장소가 4로 돌려준다
        when(repository.countByEmployeeIdAndReadFalse(10L)).thenReturn(4L);

        // when & then: 4
        assertThat(service.unreadCount(10L)).isEqualTo(4L);
    }

    // 하나씩 읽지 않고 한 번의 갱신으로 본인 알림만 읽음 처리한다
    @Test
    @DisplayName("모두 읽음은 본인 알림만 읽음으로 바꾼다")
    void markAllReadOnlyAffectsOwnNotifications() {
        // when: 직원 10이 모두 읽음을 누른다
        service.markAllRead(10L);

        // then: 저장소에 직원 10 것만 읽음으로 바꾸라고 했다
        verify(repository).markAllRead(10L);
    }

    // 직원 10의 INFO 알림(ID·제목 지정, 문구·링크 없음)
    private static Notification notification(Long id, String title) {
        Notification n = new Notification(10L, "INFO", title, null, null);
        ReflectionTestUtils.setField(n, "id", id);
        return n;
    }
}
