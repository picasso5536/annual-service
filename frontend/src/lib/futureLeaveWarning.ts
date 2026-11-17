import { leaveApi } from "@/api/leave";

/**
 * 연차 기간 기준(부여 기준·회계연도 시작일·입사일)을 바꾸기 전 경고 문장(Fable 점검 2026-11-12 L10, 막지 않고 알리기만).
 * 휴가는 신청할 때 연차 기간을 정해 두므로, 기준을 바꿔도 이미 낸 휴가는 다시 계산하지 않는다.
 * 끝나지 않은 휴가(아직 시작하지 않았거나 진행 중, 2026-11-12 재점검 N5)가 없으면 undefined(경고 없음).
 * 건수를 못 읽으면 건수 없이 같은 내용을 알린다.
 *
 * @param employeeId 입사일을 바꾸는 직원. 없으면 모든 직원(정책 변경)
 */
export async function futureLeaveWarning(employeeId?: number): Promise<string | undefined> {
  const count = await leaveApi.futureCount(employeeId).catch(() => null);
  if (count === 0) return undefined;
  const subject = count === null ? "끝나지 않은 휴가(진행 중 포함)는" : `끝나지 않은 휴가(진행 중 포함) ${count}건은`;
  return (
    `${subject} 연차 기간을 다시 계산하지 않습니다. 신청할 때 정한 연차 기간에서 빼고, 나중에 취소하면 그 기간으로 돌려줍니다.\n` +
    "새 기준으로 계산하려면 그 휴가를 취소한 뒤 다시 신청해야 합니다."
  );
}
