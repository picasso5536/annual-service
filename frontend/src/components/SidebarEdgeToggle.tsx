/**
 * 사이드바 오른쪽 가장자리의 접기·펼치기 띠(2026-11-20 사용자 요청). 마우스를 올리면 좌우 화살표 포인터와 옅은 줄이 보이고,
 * 누르면 사이드바를 접거나 편다. 헤더·제목 줄의 단추와 같은 동작이다. 사이드바(position: fixed) 안에 둔다.
 */
export function SidebarEdgeToggle({ collapsed, label, onToggle }: { collapsed: boolean; label: string; onToggle: () => void }) {
  const text = collapsed ? `${label} 펼치기` : `${label} 접기`;
  return (
    <button
      type="button"
      onClick={onToggle}
      aria-label={text}
      title={text}
      aria-expanded={!collapsed}
      className="absolute inset-y-0 right-0 z-10 w-1.5 cursor-ew-resize transition-colors hover:bg-primary/30 focus:outline-none focus-visible:bg-primary/40"
    />
  );
}
