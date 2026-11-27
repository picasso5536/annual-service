/**
 * 전화번호 형식: 0 으로 시작하는 국내 번호(010-1234-5678, 02-123-4567, 하이픈 생략 가능) 또는 대표 번호(1588-1234).
 * 서버 backend/.../common/validation/PhoneNumberValidator 와 같은 규칙이다. 바꾸면 함께 바꾼다(2026-11-05).
 */
export const PHONE_PATTERN = /^(0\d{1,2}-?\d{3,4}-?\d{4}|1\d{3}-?\d{4})$/;

export const PHONE_MESSAGE = "전화번호는 010-1234-5678 또는 01012345678처럼 숫자로 입력하세요.";

/** 빈 칸은 괜찮다(전화번호는 넣지 않아도 된다) */
export const isValidPhone = (value: string | null | undefined) =>
  value == null || value.trim() === "" || PHONE_PATTERN.test(value);

/** 숫자만 남긴다 */
export const phoneDigits = (value: string) => value.replace(/\D/g, "");

/** 앞번호에 따른 최대 자릿수: 02 는 10자리, 그 밖의 0 은 11자리, 1 로 시작하는 대표 번호는 8자리 */
const maxDigits = (digits: string) => (digits.startsWith("02") ? 10 : digits.startsWith("1") ? 8 : 11);

/**
 * 입력 칸용 자동 하이픈: 숫자만 남겨 덜 친 상태에서도 자리에 맞게 하이픈을 넣는다.
 * - 02: 02-XXX-XXXX(9자리), 02-XXXX-XXXX(10자리)
 * - 그 밖의 0: 0XX-XXX-XXXX(10자리), 0XX-XXXX-XXXX(11자리)
 * - 1: 1XXX-XXXX(8자리)
 * 최대 자릿수를 넘으면(앞번호를 010 → 02 로 바꾼 경우 등) 숫자를 자르지 않고 하이픈 없이 숫자만 그대로 둔다.
 * 자르면 사용자 모르게 다른 번호가 저장될 수 있다. 숫자를 더 넣어 넘치는 입력은 editPhoneInput 이 받지 않는다.
 * 서버 저장 정리(common/validation/PhoneNumbers)와 같은 모양이다. 바꾸면 함께 바꾼다.
 */
export function formatPhoneInput(value: string): string {
  const d = phoneDigits(value);
  if (d.length > maxDigits(d)) return d;
  if (d.startsWith("02")) {
    if (d.length <= 2) return d;
    if (d.length <= 5) return `02-${d.slice(2)}`;
    if (d.length <= 9) return `02-${d.slice(2, 5)}-${d.slice(5)}`;
    return `02-${d.slice(2, 6)}-${d.slice(6)}`;
  }
  if (d.startsWith("0")) {
    if (d.length <= 3) return d;
    if (d.length <= 6) return `${d.slice(0, 3)}-${d.slice(3)}`;
    if (d.length <= 10) return `${d.slice(0, 3)}-${d.slice(3, 6)}-${d.slice(6)}`;
    return `${d.slice(0, 3)}-${d.slice(3, 7)}-${d.slice(7)}`;
  }
  if (d.startsWith("1")) {
    if (d.length <= 4) return d;
    return `${d.slice(0, 4)}-${d.slice(4)}`;
  }
  return d;
}

/**
 * 입력 칸에서 한 번 고친 결과: 새 값과 커서 위치.
 * - 커서는 "커서 앞에 있던 숫자 개수"가 같도록 다시 놓는다(가운데를 고쳐도 커서가 끝으로 튀지 않음).
 * - 지우기가 하이픈만 지웠으면(숫자가 그대로면) 그 옆 숫자를 지운다. 그러지 않으면 다시 붙는 하이픈에 걸려 지울 수 없다.
 *   Backspace 는 앞 숫자, Delete 는 뒤 숫자.
 * - 숫자가 늘어 최대 자릿수를 넘으면(꽉 찬 번호 가운데에 넣기, 긴 값 붙여 넣기) 받지 않고 이전 값과 커서를 그대로 둔다.
 *   예전에는 끝 숫자를 잘라 010-1234-5678 가운데에 9를 넣으면 8이 사라졌고, 9를 다시 지우면 다른 번호가 남았다.
 */
export function editPhoneInput(
  previous: string,
  raw: string,
  caret: number,
  inputType?: string,
): { value: string; caret: number } {
  const previousDigits = phoneDigits(previous);
  const rawDigits = phoneDigits(raw);
  if (rawDigits.length > previousDigits.length && rawDigits.length > maxDigits(rawDigits)) {
    // 넣기 전 커서 자리: 넣은 글자 수만큼 앞으로
    const back = Math.min(Math.max(caret - (raw.length - previous.length), 0), previous.length);
    return { value: previous, caret: back };
  }
  let digits = rawDigits;
  let before = phoneDigits(raw.slice(0, caret)).length;
  const onlyHyphenRemoved = raw.length < previous.length && digits === previousDigits;
  if (onlyHyphenRemoved) {
    if (inputType === "deleteContentForward") {
      digits = digits.slice(0, before) + digits.slice(before + 1);
    } else if (before > 0) {
      digits = digits.slice(0, before - 1) + digits.slice(before);
      before -= 1;
    }
  }
  const value = formatPhoneInput(digits);
  // 새 값에서 숫자를 before 개 지난 자리
  let position = 0;
  for (let seen = 0; position < value.length && seen < before; position++) {
    if (/\d/.test(value[position])) seen++;
  }
  return { value, caret: position };
}

/**
 * 저장된 값을 입력 칸에 불러올 때: 형식에 맞고 자릿수가 표준 모양에 맞으면 표준 모양으로 보인다
 * (반쯤 하이픈 "010-11111111" → "010-1111-1111"). 그 밖의 값은 그대로 둔다. 서버 PhoneNumbers.normalize 와 같다.
 */
export function normalizePhone(value: string | null | undefined): string {
  if (value == null || value.trim() === "") return "";
  if (!PHONE_PATTERN.test(value)) return value;
  const d = phoneDigits(value);
  const standard = d.startsWith("02")
    ? d.length === 9 || d.length === 10
    : d.startsWith("0")
      ? d.length === 10 || d.length === 11
      : d.length === 8;
  return standard ? formatPhoneInput(d) : value;
}
