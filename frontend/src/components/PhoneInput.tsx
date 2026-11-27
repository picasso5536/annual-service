import * as React from "react";
import { Input } from "@/components/ui/input";
import { editPhoneInput } from "@/lib/phone";

type PhoneInputProps = Omit<React.InputHTMLAttributes<HTMLInputElement>, "value" | "onChange" | "type"> & {
  value: string;
  onValueChange: (value: string) => void;
};

/**
 * 전화번호 입력 칸: 숫자만 받아 자리에 맞게 하이픈을 자동으로 넣는다(lib/phone.ts formatPhoneInput).
 * 붙여 넣기도 같은 처리이고, 고친 뒤 커서는 같은 숫자 뒤에 다시 놓는다. 비워 두는 것은 괜찮다.
 * 숫자를 더 넣어 최대 자릿수를 넘기는 입력은 받지 않는다(숫자를 자르지 않는다, lib/phone.ts editPhoneInput).
 */
export function PhoneInput({ value, onValueChange, ...props }: PhoneInputProps) {
  const ref = React.useRef<HTMLInputElement>(null);
  const pendingCaret = React.useRef<number | null>(null);

  // 값이 바뀐 뒤 커서를 제자리에: 제어 입력은 값이 바뀌면 커서를 끝으로 보낸다
  React.useLayoutEffect(() => {
    const input = ref.current;
    const caret = pendingCaret.current;
    pendingCaret.current = null;
    if (input && caret != null && document.activeElement === input) {
      input.setSelectionRange(caret, caret);
    }
  }, [value]);

  const onChange = (e: React.ChangeEvent<HTMLInputElement>) => {
    const input = e.target;
    const inputType = (e.nativeEvent as InputEvent).inputType;
    const next = editPhoneInput(value, input.value, input.selectionStart ?? input.value.length, inputType);
    pendingCaret.current = next.caret;
    if (next.value === value) {
      // 값이 같으면(최대 자릿수를 넘겨 받지 않은 숫자, 숫자가 아닌 글자 등) 다시 그리지 않으므로 화면 값과 커서를 바로 되돌린다
      input.value = value;
      input.setSelectionRange(next.caret, next.caret);
      pendingCaret.current = null;
      return;
    }
    onValueChange(next.value);
  };

  return (
    <Input
      ref={ref}
      type="tel"
      inputMode="numeric"
      autoComplete="tel"
      value={value}
      onChange={onChange}
      {...props}
    />
  );
}
