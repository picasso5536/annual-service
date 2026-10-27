# 포상 결재를 결재함으로 (포상 관리 › 결재 대기 탭 없앰)

- 날짜: 2026-10-27
- 결정한 사람: 사용자
- 바뀐 것: 포상 신청을 결재하는 곳

## 배경

업무 › 결재함(휴가)과 관리 › 포상 관리(포상)에 같은 이름의 "결재 대기" 탭이 있어 카테고리가 겹쳤다. 인사관리자는
결재할 것을 두 메뉴에서 따로 확인해야 했다.

## 결정

| 항목 | 결정 |
| --- | --- |
| 결재하는 곳 | 결재함에 "포상 결재" 탭(결재 대기 · 포상 결재 · 휴가 목록). 휴가와 섞지 않고 탭을 따로 둔다(승인 창 모양이 달라서) |
| 보는 사람 | 인사관리자·시스템 관리자만. 팀장 결재함에는 탭이 없다(포상은 팀장이 결재하지 않음, 2026-10-23 결정 그대로) |
| 포상 관리 | "결재 대기" 탭을 없앤다. 지급 · 기록 · 회수 · 포상 항목만, 기본 탭은 지급 |
| 메뉴 배지 | 결재함 옆 "대기 N"에 포상 신청 수도 더한다(인사관리자·시스템 관리자) |
| 알림·메일 링크 | 포상 신청·철회 → 결재함 포상 결재 탭, 자동 승인 안내 → 포상 관리 기록 탭. 메일 문장은 "결재함 › 포상 결재에서 결재를 부탁드립니다." |
| 예전 알림 | 이미 받은 알림의 링크(`/admin/awards`)는 그대로 포상 관리(지급 탭)로 간다 |

## 남은 것

- 없음

## 관련

- 코드: `frontend/src/features/leave/ApprovalsPage.tsx`, `frontend/src/features/award/AwardsPage.tsx`(`AwardApprovalTab`),
  `frontend/src/lib/pageSections.ts`(`approvalTabs`), `frontend/src/layouts/AppLayout.tsx`(`PendingApprovalBadge`),
  `award/AwardMessenger`, `mail/AwardMailTemplates`
- 문서: `docs/policy/policy-overview.md` "일반 포상", `docs/developer/developer-guide.md` 22장
