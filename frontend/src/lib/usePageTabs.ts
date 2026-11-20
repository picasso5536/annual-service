import { useEffect, useState } from "react";
import { useSearchParams } from "react-router-dom";
import { sectionOf, type PageSection } from "@/lib/pageSections";

/**
 * 화면 안의 탭(관리 › 휴가 관리·휴직 관리, 2026-11-19 사용자 요청)을 주소 ?tab= 과 맞춘다. 첫 탭이 기본이라 주소에서 ?tab= 을 뺀다.
 * 모르는 값이나 이 역할에 없는 탭(팀장이 ?tab=types 로 온 경우)이면 첫 탭을 보여 주고 주소도 그 탭으로 고친다.
 * 한 번 연 탭은 visited 에 남는다: 시스템 설정처럼 다른 탭으로 옮겨도 숨기기만 해서 입력·검색 조건이 그대로 남는다
 * (저장하지 않은 입력이 탭을 옮기는 순간 사라지지 않게, PolicyPage 와 같은 방식).
 */
export function usePageTabs(tabs: PageSection[]): {
  tab: string;
  changeTab: (value: string) => void;
  visited: Set<string>;
} {
  const [params, setParams] = useSearchParams();
  const raw = params.get("tab");
  const tab = sectionOf(tabs, raw).value;
  const first = tabs[0].value;
  const changeTab = (value: string) => setParams(value === first ? {} : { tab: value }, { replace: true });

  // 주소의 값이 지금 탭과 다르면(모르는 값·권한 밖 탭·대소문자) 주소를 고친다. 다른 검색어(?status= 등)는 그대로 둔다
  useEffect(() => {
    if (raw === null || raw === tab) return;
    setParams(
      (prev) => {
        const next = new URLSearchParams(prev);
        if (tab === first) next.delete("tab");
        else next.set("tab", tab);
        return next;
      },
      { replace: true },
    );
  }, [raw, tab, first, setParams]);

  const [visited, setVisited] = useState<Set<string>>(() => new Set([tab]));
  if (!visited.has(tab)) setVisited(new Set(visited).add(tab));
  return { tab, changeTab, visited };
}
