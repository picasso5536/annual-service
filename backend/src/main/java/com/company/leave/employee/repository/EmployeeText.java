package com.company.leave.employee.repository;

import java.util.Locale;

/**
 * 검색용 직원 글자 칸(복호화된 값). 이름·이메일·전화번호는 DB 에 암호문으로 있어 DB 에서 부분 검색할 수 없으므로,
 * 모두 불러와 자바에서 맞춰 본다(직원은 수백 명이라 빠르다, 2026-10-29 추가 결정 2).
 */
public record EmployeeText(Long id, String name, String email, String phone) {

    /** 이름에 단어(소문자)가 들어 있는지 */
    public boolean nameContains(String token) {
        return contains(name, token);
    }

    /** 이름이나 이메일에 들어 있는지 */
    public boolean nameOrEmailContains(String token) {
        return contains(name, token) || contains(email, token);
    }

    /** 이름·이메일·전화번호 중 하나에 들어 있는지 */
    public boolean anyContains(String token) {
        return contains(name, token) || contains(email, token) || contains(phone, token);
    }

    private static boolean contains(String value, String token) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(token);
    }
}
