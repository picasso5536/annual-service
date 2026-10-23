import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";

/** 시각을 시·분 두 칸으로 고른다(사용자 요청 2026-10-23: "시간, 분을 분리해서 selectbox"). 값은 "HH:mm", 비면 "". */
export default function TimeSelect({
  id,
  value,
  onChange,
  fromHour = 6,
  toHour = 22,
  minuteStep = 10,
  disabled,
  label = "시각",
}: {
  id?: string;
  value: string;
  onChange: (value: string) => void;
  /** 고를 수 있는 시(포함). 근무 시간 밖은 서버가 안내한다 */
  fromHour?: number;
  toHour?: number;
  /** 분 간격(기본 10분) */
  minuteStep?: number;
  disabled?: boolean;
  /** 화면 읽기용 이름: "시작 시각" → "시작 시각 시", "시작 시각 분" */
  label?: string;
}) {
  const [hour, minute] = value ? value.split(":") : ["", ""];
  const hours = Array.from({ length: toHour - fromHour + 1 }, (_, i) => String(fromHour + i).padStart(2, "0"));
  const minutes = Array.from({ length: Math.ceil(60 / minuteStep) }, (_, i) => String(i * minuteStep).padStart(2, "0"));
  // 시만 고르면 분은 00 으로, 분만 고르면 시는 첫 시로 채워 늘 "HH:mm" 을 보낸다
  const set = (h: string, m: string) => onChange(`${h || hours[0]}:${m || "00"}`);

  return (
    <div className="flex items-center gap-1">
      <Select value={hour} onValueChange={(h) => set(h, minute)} disabled={disabled}>
        <SelectTrigger id={id} className="w-[84px]" aria-label={`${label} 시`}>
          <SelectValue placeholder="시" />
        </SelectTrigger>
        <SelectContent>
          {hours.map((h) => (
            <SelectItem key={h} value={h}>
              {h}시
            </SelectItem>
          ))}
        </SelectContent>
      </Select>
      <span className="text-muted-foreground">:</span>
      <Select value={minute} onValueChange={(m) => set(hour, m)} disabled={disabled}>
        <SelectTrigger className="w-[84px]" aria-label={`${label} 분`}>
          <SelectValue placeholder="분" />
        </SelectTrigger>
        <SelectContent>
          {minutes.map((m) => (
            <SelectItem key={m} value={m}>
              {m}분
            </SelectItem>
          ))}
        </SelectContent>
      </Select>
    </div>
  );
}
