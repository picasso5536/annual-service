package com.company.leave.mail;

/**
 * 계정 메일 발송 요청 이벤트. 발행한 트랜잭션이 커밋된 뒤에만 발송된다({@link AccountMailService}).
 * 임시 비밀번호·재설정 토큰 원문은 이 객체(메모리)로만 전달하고 로그·DB 에 남기지 않는다.
 */
public final class AccountMailEvents {

    private AccountMailEvents() {
    }

    /** 계정 생성: 로그인 주소 + 임시 비밀번호 안내. */
    public record AccountCreated(String email, String name, String temporaryPassword) {

        @Override
        public String toString() {
            return "AccountCreated[email=" + email + "]";
        }
    }

    /**
     * 비밀번호 찾기를 했지만 아직 첫 비밀번호(임시 비밀번호)를 바꾸지 않은 계정: 재설정 링크 대신 임시 비밀번호로 먼저
     * 로그인하라는 안내(2026-11-23 UI 테스트 피드백). 토큰은 만들지 않는다.
     */
    public record FirstPasswordGuide(String email, String name) {

        @Override
        public String toString() {
            return "FirstPasswordGuide[email=" + email + "]";
        }
    }

    /** 비밀번호 재설정: 1회용 토큰 링크 안내. */
    public record PasswordReset(String email, String name, String resetToken) {

        @Override
        public String toString() {
            return "PasswordReset[email=" + email + "]";
        }
    }
}
