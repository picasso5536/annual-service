/** 부서·사람 고르기(리포트 › 연차현황표, 포상 지급, 개인 설정 › 휴가 메일 참조)가 함께 쓰는 사람 모양과 부서 체크 반영 */

/** 오른쪽 목록의 사람 한 명 */
export interface PickerPerson {
  id: number;
  name: string;
  departmentId: number | null;
  /** 소속 부서 전부(여러 팀을 맡은 팀장은 맡은 팀 모두). 없으면 departmentId 하나 */
  departmentIds?: number[];
  departmentName: string | null;
  /** 검색에만 쓰는 직급 */
  position?: string | null;
}

/**
 * 부서 체크가 바뀌었을 때 사람 선택을 맞춘다: 새로 체크된 부서(하위 부서는 트리가 함께 체크한다)의 사람은 더하고,
 * 해제된 부서의 사람은 뺀다. people 에 없는 사람(고를 수 없는 사람)은 건드리지 않는다.
 */
export function applyDepartmentChange(
  prevDepartments: Set<number>,
  nextDepartments: Set<number>,
  people: PickerPerson[],
  selected: Set<number>,
): Set<number> {
  const added = new Set([...nextDepartments].filter((id) => !prevDepartments.has(id)));
  const removed = new Set([...prevDepartments].filter((id) => !nextDepartments.has(id)));
  const ids = new Set(selected);
  for (const p of people) {
    // 동시 소속(여러 팀을 맡은 팀장)은 소속 부서 중 하나라도 체크되면 함께 체크하고, 모두 해제될 때만 뺀다
    const mine = p.departmentIds ?? (p.departmentId != null ? [p.departmentId] : []);
    if (mine.length === 0) continue;
    if (mine.some((id) => added.has(id))) ids.add(p.id);
    else if (mine.some((id) => removed.has(id)) && !mine.some((id) => nextDepartments.has(id))) ids.delete(p.id);
  }
  return ids;
}

