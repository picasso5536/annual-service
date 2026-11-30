package com.company.leave.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.company.leave.employee.domain.Employee;
import com.company.leave.employee.domain.EmployeeStatus;
import com.company.leave.employee.domain.Role;
import com.company.leave.employee.repository.EmployeeRepository;
import com.company.leave.mail.AccountMailProperties;
import com.company.leave.mail.AnnouncementMail;
import com.company.leave.notification.NotificationService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 백업·복원 안내를 누가 받는지 확인한다. 받는 사람은 재직 중인 사람만이다.
 * <ul>
 *   <li>복원 완료: 인사관리자만(복원은 시스템 관리자만 할 수 있고 본인은 화면에서 결과를 본다)</li>
 *   <li>복원 안내: 재직 중인 전 직원. 백업 시점 이후 신청·결재한 휴가가 사라졌을 수 있어 다시 확인하라고 알린다</li>
 *   <li>자동 백업 실패: 시스템 관리자·인사관리자에게 앱 알림, 메일은 인사관리자만(시스템 관리자 메일 차단)</li>
 * </ul>
 * 메일은 숨은 참조 한 통으로 보내고, 이메일 주소가 없거나 "@"가 없는 사람은 앱 알림만 받는다.
 * 근거: {@code BackupMessenger} 클래스 주석, docs/developer/developer-reference.html 10-2장.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("백업·복원 안내 받는 사람")
class BackupMessengerTest {

    private static final LocalDateTime BACKUP_AT = LocalDateTime.of(2026, 10, 1, 4, 0, 12);

    @Mock private EmployeeRepository employees;
    @Mock private NotificationService notifications;
    @Mock private ApplicationEventPublisher publisher;

    private BackupMessenger messenger;

    private final Employee systemAdmin = employee(1L, "admin", Role.SYSTEM_ADMIN);
    private final Employee hrAdmin = employee(2L, "hr@company.com", Role.HR_ADMIN);
    private final Employee employee1 = employee(11L, "e1@company.com", Role.EMPLOYEE);
    private final Employee employee2 = employee(12L, null, Role.EMPLOYEE); // 이메일 없음: 알림만

    /** 메일 링크 주소와 현재 시각(2026-10-13 15:30 서울)을 고정한 안내 객체를 만든다. */
    @BeforeEach
    void setUp() {
        messenger = new BackupMessenger(employees, notifications, publisher,
                new AccountMailProperties("no-reply@company.com", "https://leave.company.com"),
                Clock.fixed(Instant.parse("2026-10-13T06:30:00Z"), ZoneId.of("Asia/Seoul")));
    }

    // 복원하면 백업 시점 뒤의 신청·결재가 사라지므로 모든 직원이 알아야 한다. 완료 보고는 인사관리자에게만 간다.
    @Test
    @DisplayName("복원 완료 안내는 인사관리자에게만 가고 전 직원에게는 휴가를 다시 확인하라는 안내가 간다")
    void restoreNoticeGoesToHrAndRecheckNoticeToAllEmployees() {
        // given: 재직 중 인사관리자 1명, 재직자 4명(시스템 관리자, 인사관리자, 이메일 있는 직원, 이메일 없는 직원)
        when(employees.findIdsByAnyRoleAndStatus(List.of(Role.HR_ADMIN), EmployeeStatus.ACTIVE)).thenReturn(List.of(2L));
        when(employees.findAllById(List.of(2L))).thenReturn(List.of(hrAdmin));
        when(employees.findByStatus(EmployeeStatus.ACTIVE)).thenReturn(List.of(systemAdmin, hrAdmin, employee1, employee2));

        // when: 10월 1일 04:00 백업으로 복원 완료
        messenger.restored("시스템관리자", "auto-20261001-0400.dump", BACKUP_AT, "pre-restore-20261013-1530.dump");

        // then: 완료 안내: 인사관리자만(시스템 관리자는 받지 않음)
        verify(notifications).notify(eq(2L), eq("BACKUP_RESTORED"), anyString(), anyString(), eq("/admin/policy"));
        verify(notifications, never()).notify(eq(1L), eq("BACKUP_RESTORED"), anyString(), anyString(), anyString());
        // 복원 안내: 재직 중인 전 직원(내 휴가로)
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notifications, times(4)).notify(org.mockito.ArgumentMatchers.anyLong(), eq("DATA_RESTORED"),
                eq("데이터 복원"), message.capture(), eq("/my-leaves"));
        assertThat(message.getValue()).isEqualTo("2026-10-01 04:00 시점으로 복원되었습니다. 신청한 휴가를 다시 확인해 주세요.");

        // then: 메일은 두 통. 완료 메일은 인사관리자에게, 복원 안내는 이메일이 있는 재직자에게
        // ("admin" 은 "@"가 없고 직원2 는 이메일이 없어 빠진다)
        List<AnnouncementMail> mails = sentMails(2);
        assertThat(mails.get(0).bcc()).containsExactly("hr@company.com");
        assertThat(mails.get(0).subject()).isEqualTo("[연차관리] 데이터 복원 완료 (2026-10-01 04:00 시점)");
        assertThat(mails.get(0).text()).contains("수신자: 인사관리자").contains("처리자: 시스템관리자")
                .contains("전 직원에게 신청한 휴가를 다시 확인하라는 안내를 보냈습니다.");
        assertThat(mails.get(1).bcc()).containsExactly("hr@company.com", "e1@company.com");
        assertThat(mails.get(1).subject()).isEqualTo("[연차관리] 데이터 복원 안내 (2026-10-01 04:00 시점)");
        assertThat(mails.get(1).text())
                .contains("연차관리 데이터가 2026-10-01 04:00 시점으로 복원되었습니다.")
                .contains("이 시점 이후에 신청하거나 결재한 휴가는 사라졌을 수 있으니 내 휴가에서 다시 확인해 주세요.")
                .contains("수신자: 재직 중인 전 직원")
                .contains("내 휴가 확인하기: https://leave.company.com/my-leaves");
    }

    // 자동 백업 실패는 복원 안내와 받는 사람이 다르다. 복원 안내를 바꾸면서 이쪽이 바뀌지 않았는지 지킨다.
    @Test
    @DisplayName("자동 백업 실패는 지금처럼 시스템 관리자와 인사관리자에게 간다")
    void autoBackupFailureGoesToSystemAdminAndHr() {
        // given: 재직 중 시스템 관리자와 인사관리자
        when(employees.findIdsByAnyRoleAndStatus(List.of(Role.SYSTEM_ADMIN, Role.HR_ADMIN), EmployeeStatus.ACTIVE))
                .thenReturn(List.of(1L, 2L));
        when(employees.findAllById(List.of(1L, 2L))).thenReturn(List.of(systemAdmin, hrAdmin));

        // when: 자동 백업 실패 안내
        messenger.autoBackupFailed("pg_dump 실행 실패");

        // then: 두 사람 모두 정책 화면으로 가는 알림, 메일 한 통
        verify(notifications).notify(eq(1L), eq("BACKUP_FAILED"), anyString(), anyString(), eq("/admin/policy"));
        verify(notifications).notify(eq(2L), eq("BACKUP_FAILED"), anyString(), anyString(), eq("/admin/policy"));
        assertThat(sentMails(1).get(0).text()).contains("수신자: 인사관리자");
    }

    /** 발행된 메일 이벤트가 정확히 count 통인지 보고, 보낸 순서대로 돌려준다. */
    private List<AnnouncementMail> sentMails(int count) {
        ArgumentCaptor<AnnouncementMail> captor = ArgumentCaptor.forClass(AnnouncementMail.class);
        verify(publisher, times(count)).publishEvent(captor.capture());
        return captor.getAllValues();
    }

    /** 번호·이메일·역할만 정한 직원을 만든다. 이름은 "직원{번호}". */
    private static Employee employee(Long id, String email, Role role) {
        Employee employee = Employee.builder()
                .email(email).passwordHash("h").name("직원" + id).role(role)
                .build();
        ReflectionTestUtils.setField(employee, "id", id);
        return employee;
    }
}
