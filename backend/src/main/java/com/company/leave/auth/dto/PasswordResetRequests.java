package com.company.leave.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public final class PasswordResetRequests {

    private PasswordResetRequests() {
    }

    /** 비밀번호 찾기: 재설정 링크 메일 요청. */
    public record Request(@NotBlank @Email String email) {
    }

    /** 재설정 화면을 열 때 링크(토큰)가 아직 쓸 수 있는지 확인. 토큰을 주소에 남기지 않으려고 본문으로 받는다. */
    public record Check(@NotBlank @Size(max = 200) String token) {
    }

    /** 재설정 링크로 새 비밀번호 설정. 세부 규칙은 PasswordPolicy(영문·숫자·특수문자만, 3종류 8자 또는 2종류 10자 이상, 72자 이하 등). */
    public record Confirm(
            @NotBlank String token,
            @NotBlank @Size(min = 8, max = 72) String newPassword) {
    }
}
