import { useEffect, useMemo, useState } from "react";
import { useArrowKeyNavigation } from "@/lib/useArrowKeyNavigation";

/**
 * 목록 표 한 페이지 줄 수(2026-11-10 사용자 요청: 팀·결재 대기·포상 결재·휴가 목록·내 신청 내역을 15건으로 통일).
 * 서버에서 페이지로 받는 표(휴가 목록·내 신청 내역)도 이 값을 쓴다.
 */
export const LIST_PAGE_SIZE = 15;

/**
 * 이미 다 받아 둔 목록을 화면에서 15건씩 자른다(팀원·결재 대기·포상 결재). 정렬·검색은 전체에서 한 뒤 자른다.
 * resetKey 가 바뀌면(검색·필터·정렬) 첫 페이지로, 건수가 줄어 지금 페이지가 없어지면 마지막 페이지로 간다.
 * ←/→ 키로도 넘긴다(이벤트 로그와 같음). arrowKeys=false 면 키를 쓰지 않는다(탭이 숨어 있을 때 등).
 */
export function useClientPaging<T>(rows: T[], resetKey: unknown[], arrowKeys = true) {
  const [page, setPage] = useState(0);
  const totalPages = Math.max(1, Math.ceil(rows.length / LIST_PAGE_SIZE));
  const currentPage = Math.min(page, totalPages - 1);
  const pageRows = useMemo(
    () => rows.slice(currentPage * LIST_PAGE_SIZE, (currentPage + 1) * LIST_PAGE_SIZE),
    [rows, currentPage],
  );
  // eslint-disable-next-line react-hooks/exhaustive-deps
  useEffect(() => setPage(0), resetKey);
  useArrowKeyNavigation({
    onPrev: arrowKeys && currentPage > 0 ? () => setPage(currentPage - 1) : null,
    onNext: arrowKeys && currentPage + 1 < totalPages ? () => setPage(currentPage + 1) : null,
  });
  return { pageRows, page: currentPage, totalPages, setPage };
}
