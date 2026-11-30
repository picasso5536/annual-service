package com.company.leave.mail;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 백업 메일(자동 백업 실패·복원 완료)의 "백업 화면 열기" 링크.
 * 시스템 관리 화면(/admin/policy)의 첫 탭은 연차 정책이라, 탭 없이 열면 백업 탭이 아닌 연차 정책 탭이 열렸다
 * (2026-11-30 메일 견본 점검). 앱 알림의 "백업 확인하기"처럼 백업 탭(?tab=backup)으로 바로 가야 한다.
 */
@DisplayName("백업 메일 링크")
class BackupMailTemplatesTest {

    private static final String BASE = "http://localhost:5173";
    private static final LocalDateTime AT = LocalDateTime.of(2026, 10, 1, 4, 0);

    // 메일을 받은 인사관리자가 버튼 한 번에 백업 상태를 봐야 한다: 연차 정책 탭이 열리면 다시 백업 탭을 찾아야 한다
    @Test
    @DisplayName("자동 백업 실패 메일의 버튼은 백업 탭을 연다")
    void autoBackupFailedLinkOpensBackupTab() {
        // when: 자동 백업 실패 메일을 만든다
        BackupMailTemplates.Mail mail = BackupMailTemplates.autoBackupFailed(AT, "pg_dump 실행 실패", BASE);

        // then: 글자 본문과 HTML 본문 모두 백업 탭 주소
        assertThat(mail.content().text()).contains("백업 화면 열기: http://localhost:5173/admin/policy?tab=backup");
        assertThat(mail.content().html()).contains("http://localhost:5173/admin/policy?tab=backup");
    }

    // 복원을 되돌리려면 백업 탭의 "복원 전 백업"을 골라야 하므로 복원 완료 메일도 같은 탭으로 보낸다
    @Test
    @DisplayName("복원 완료 메일의 버튼은 백업 탭을 연다")
    void restoredLinkOpensBackupTab() {
        // when: 복원 완료 메일을 만든다
        BackupMailTemplates.Mail mail = BackupMailTemplates.restored("관리자", "auto-20261001-0400.dump", AT,
                "pre-restore-20261013-1530.dump", LocalDateTime.of(2026, 10, 13, 15, 30), BASE);

        // then: 백업 탭 주소
        assertThat(mail.content().text()).contains("백업 화면 열기: http://localhost:5173/admin/policy?tab=backup");
    }
}
