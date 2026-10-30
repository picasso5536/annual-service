import { DAY_BASIS_LABEL, DAY_BASIS_SHORT_LABEL, type SpecialRuleDayBasis } from "@/types";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";

const BASES: SpecialRuleDayBasis[] = ["WORKDAYS", "CALENDAR_DAYS"];

/**
 * 경조사·공가 규정의 일수 기준 고르기: 근무일 기준(주말·공휴일 제외) / 달력일 기준(주말·공휴일 포함).
 * 고른 칸은 짧게("근무일") 보이고, 마우스를 올리면 전체 안내가 보인다.
 */
export default function DayBasisSelect({
  id,
  value,
  onChange,
  className,
  ariaLabel,
}: {
  id?: string;
  value: SpecialRuleDayBasis;
  onChange: (v: SpecialRuleDayBasis) => void;
  className?: string;
  ariaLabel?: string;
}) {
  return (
    <Select value={value} onValueChange={(v) => onChange(v as SpecialRuleDayBasis)}>
      <SelectTrigger id={id} className={className} aria-label={ariaLabel} title={DAY_BASIS_LABEL[value]}>
        <SelectValue>{DAY_BASIS_SHORT_LABEL[value]}</SelectValue>
      </SelectTrigger>
      <SelectContent>
        {BASES.map((b) => (
          <SelectItem key={b} value={b}>
            {DAY_BASIS_LABEL[b]}
          </SelectItem>
        ))}
      </SelectContent>
    </Select>
  );
}
