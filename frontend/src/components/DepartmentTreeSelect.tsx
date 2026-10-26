import type { Department } from "@/types";

/** 부서와 그 아래 모든 하위 부서의 id(자신 포함). */
function subtreeIds(d: Department): number[] {
  return [d.id, ...d.children.flatMap(subtreeIds)];
}

/**
 * 부서 트리 체크박스. 상위 부서를 체크하면 하위 부서가 모두 함께 체크되고(해제도 함께),
 * 하위 부서는 하나씩 따로 해제할 수 있다. 선택 값은 체크된 부서 id 그대로다(서버가 하위 부서를 다시 펼치지 않는다).
 */
export default function DepartmentTreeSelect({
  tree,
  selected,
  onChange,
  all,
}: {
  tree: Department[];
  selected: Set<number>;
  onChange: (next: Set<number>) => void;
  /** 고르지 않은 상태가 "전체"인 곳: 최상위 부서(하나일 때) 줄을 "전체"로 보여 주고, 누르면 선택을 비운다 */
  all?: AllOption;
}) {
  const toggle = (d: Department) => {
    const next = new Set(selected);
    const ids = subtreeIds(d);
    if (selected.has(d.id)) {
      ids.forEach((id) => next.delete(id));
    } else {
      ids.forEach((id) => next.add(id));
    }
    onChange(next);
  };

  if (tree.length === 0) {
    return <p className="text-sm text-muted-foreground">부서가 없습니다.</p>;
  }
  const rootAll = all && tree.length === 1 ? all : undefined;
  return (
    <ul className="space-y-0.5">
      {tree.map((d) => (
        <Node key={d.id} dept={d} depth={0} selected={selected} onToggle={toggle} all={rootAll} />
      ))}
    </ul>
  );
}

/**
 * "전체" 줄(2026-10-26 사용자 요청): 최상위 부서는 회사 전체라 체크하면 "아무것도 고르지 않음(전체)"과 결과가 같았다.
 * 두 가지가 같은 뜻으로 함께 있지 않게, 최상위 부서 줄을 "전체"로 보여 주고 고르지 않은 상태일 때 체크로 보인다.
 */
export interface AllOption {
  /** 지금 아무것도 고르지 않았음(= 전체) */
  active: boolean;
  /** "전체"를 누름: 선택을 비운다 */
  onSelect: () => void;
}

function Node({
  dept,
  depth,
  selected,
  onToggle,
  all,
}: {
  dept: Department;
  depth: number;
  selected: Set<number>;
  onToggle: (d: Department) => void;
  all?: AllOption;
}) {
  const checked = all ? all.active : selected.has(dept.id);
  // 자신은 빠졌지만 아래에 체크된 부서가 있으면 일부 선택 표시
  const partial = !checked && subtreeIds(dept).slice(all ? 0 : 1).some((id) => selected.has(id));
  return (
    <li>
      <label
        className="flex cursor-pointer items-center gap-2 rounded px-1 py-1 text-sm hover:bg-accent"
        style={{ paddingLeft: `${depth * 1.25 + 0.25}rem` }}
      >
        <input
          type="checkbox"
          className="h-4 w-4"
          checked={checked}
          ref={(el) => {
            if (el) el.indeterminate = partial;
          }}
          onChange={() => (all ? all.onSelect() : onToggle(dept))}
        />
        {all ? (
          <span>
            전체 <span className="text-xs text-muted-foreground">({dept.name})</span>
          </span>
        ) : (
          <span>{dept.name}</span>
        )}
        <span className="text-xs text-muted-foreground">{dept.memberCount}명</span>
      </label>
      {dept.children.length > 0 && (
        <ul className="space-y-0.5">
          {dept.children.map((c) => (
            <Node key={c.id} dept={c} depth={depth + 1} selected={selected} onToggle={onToggle} />
          ))}
        </ul>
      )}
    </li>
  );
}
