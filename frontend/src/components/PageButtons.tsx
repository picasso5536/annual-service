import { Button } from "@/components/ui/button";

/** 표 아래 이전 · 2 / 5 · 다음(이벤트 로그와 같은 모양). 페이지가 하나면 그리지 않는다. page 는 0부터 */
export default function PageButtons({
  page,
  totalPages,
  onChange,
}: {
  page: number;
  totalPages: number;
  onChange: (page: number) => void;
}) {
  if (totalPages <= 1) return null;
  return (
    <div className="flex items-center justify-center gap-2">
      <Button variant="outline" size="sm" disabled={page === 0} onClick={() => onChange(page - 1)}>
        이전
      </Button>
      <span className="text-sm text-muted-foreground">
        {page + 1} / {totalPages}
      </span>
      <Button variant="outline" size="sm" disabled={page + 1 >= totalPages} onClick={() => onChange(page + 1)}>
        다음
      </Button>
    </div>
  );
}
