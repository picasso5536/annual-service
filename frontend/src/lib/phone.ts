/**
 * 전화번호 형식: 0 으로 시작하는 국내 번호(010-1234-5678, 02-123-4567, 하이픈 생략 가능) 또는 대표 번호(1588-1234).
 * 서버 backend/.../common/validation/PhoneNumberValidator 와 같은 규칙이다. 바꾸면 함께 바꾼다(2026-11-05).
 */
export const PHONE_PATTERN = /^(0\d{1,2}-?\d{3,4}-?\d{4}|1\d{3}-?\d{4})$/;

export const PHONE_MESSAGE = "전화번호는 010-1234-5678 또는 01012345678처럼 숫자로 입력하세요.";

/** 빈 칸은 괜찮다(전화번호는 넣지 않아도 된다) */
export const isValidPhone = (value: string | null | undefined) =>
  value == null || value.trim() === "" || PHONE_PATTERN.test(value);
