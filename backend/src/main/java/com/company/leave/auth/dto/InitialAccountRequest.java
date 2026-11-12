package com.company.leave.auth.dto;

import com.company.leave.common.validation.SingleLine;
import jakarta.validation.constraints.NotBlank;

/**
 * 처음 관리 계정의 첫 로그인 변경(POST /api/auth/initial-account, 2026-11-12).
 * 새 아이디가 비었는지·길이·admin 금지·중복은 서비스가 한국어 문장으로 알린다(Bean Validation 은 공통 문장만 보이므로).
 *
 * @param currentPassword 지금 비밀번호(처음 설치 값 admin1234!)
 * @param newLoginId      새 로그인 아이디(employees.email 칸). 앞뒤 공백은 지워 저장한다
 * @param newPassword     새 비밀번호(일반 사용자와 같은 규칙, PasswordPolicy)
 */
public record InitialAccountRequest(
        @NotBlank String currentPassword,
        @SingleLine(label = "새 아이디") String newLoginId,
        @NotBlank String newPassword) {
}
