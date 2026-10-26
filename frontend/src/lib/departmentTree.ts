import type { Department } from "@/types";

/** 부서 선택 목록의 한 줄. depth 0 = 최상위 */
export interface DepartmentOption {
  id: number;
  name: string;
  depth: number;
  /** 상위부터 이어 붙인 이름: "개발 › 234" */
  path: string;
  /** 지금 팀장(없으면 null = 공석) */
  leadId: number | null;
  leadName: string | null;
}

/**
 * keep 에 든 부서만 남긴 트리. keep 밖 부서는 빼고 그 아래의 keep 부서를 위로 올린다(리포트 팀장 범위: 맡은 팀과 하위만
 * 고를 수 있게. 위 부서를 남기면 체크할 수 있어 서버가 범위 밖으로 막는다).
 */
export function scopedTree(tree: Department[], keep: Set<number>): Department[] {
  return tree.flatMap((d) => {
    const children = scopedTree(d.children ?? [], keep);
    return keep.has(d.id) ? [{ ...d, children }] : children;
  });
}

/**
 * 부서 트리(GET /departments?view=tree)를 부서 관리 트리와 같은 순서(상위 다음 하위, 같은 단계는 서버 정렬순)의
 * 평평한 목록으로 바꾼다. excludeSubtreeOf 부서와 그 하위는 뺀다(부서 이동 때 자기 아래로는 옮길 수 없음).
 */
export function flattenDepartments(tree: Department[], excludeSubtreeOf?: number): DepartmentOption[] {
  const options: DepartmentOption[] = [];
  const walk = (nodes: Department[], depth: number, parentPath: string) => {
    for (const d of nodes) {
      if (d.id === excludeSubtreeOf) continue;
      const path = parentPath ? `${parentPath} › ${d.name}` : d.name;
      options.push({ id: d.id, name: d.name, depth, path, leadId: d.leadId ?? null, leadName: d.leadName ?? null });
      walk(d.children ?? [], depth + 1, path);
    }
  };
  walk(tree, 0, "");
  return options;
}
