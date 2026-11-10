package com.company.leave.common.search;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 목록 검색어 도우미. 검색어를 공백으로 나눠 단어마다 "표의 어느 칸이든 포함" 조건을 만들고, 단어끼리는 모두 만족(AND)하게 한다.
 * 화면에 한글로 보이는 값(권한·상태·동작 등)은 코드로 저장되므로, 단어가 한글 표시 이름에 포함되면 그 코드로도 찾는다.
 */
public final class SearchKeywords {

    /** 검색어 최대 글자 수(앞뒤 공백 뺀 길이). 화면 검색칸의 maxLength 와 같다. */
    public static final int MAX_LENGTH = 100;
    /** 서로 다른 검색 단어 최대 개수. */
    public static final int MAX_WORDS = 10;
    static final String TOO_LONG = "검색어는 " + MAX_LENGTH + "자, 단어 " + MAX_WORDS + "개까지 입력할 수 있습니다.";

    private SearchKeywords() {
    }

    /**
     * 공백으로 나눈 검색 단어(소문자). 비어 있으면 빈 목록.
     * 100자를 넘거나 서로 다른 단어가 10개를 넘으면 입력 오류(400)다. 단어마다 조건(하위 질의 포함)이 하나씩 붙어,
     * 직원 목록은 단어 300개에 30초가 걸리고 1000개면 조건을 만들다 StackOverflowError(500)가 났다(2026-11-10 점검 L6, testenv 재현).
     */
    public static List<String> tokens(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return List.of();
        }
        String trimmed = keyword.trim();
        if (trimmed.length() > MAX_LENGTH) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, TOO_LONG);
        }
        List<String> tokens = Arrays.stream(trimmed.split("\\s+"))
                .map(t -> t.toLowerCase(Locale.ROOT))
                .filter(t -> !t.isEmpty())
                .distinct()
                .toList();
        if (tokens.size() > MAX_WORDS) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, TOO_LONG);
        }
        return tokens;
    }

    /** 표시 이름에 단어가 들어 있는 코드들(예: "로그" → LOGIN, LOGOUT). */
    public static <T> Set<T> codesMatching(Map<T, String> labels, String token) {
        return labels.entrySet().stream()
                .filter(e -> e.getValue().toLowerCase(Locale.ROOT).replace(" ", "").contains(token.replace(" ", "")))
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());
    }

    /** 부서 검색용 부서 정보(id·상위 id·이름). */
    public record DepartmentNode(Long id, Long parentId, String name) {
    }

    /**
     * 이름에 단어가 들어 있는 부서와 그 하위 부서 전부의 id.
     * 상위 부서 이름으로 찾으면 하위 부서도 함께 나오게 한다(예: "연구소" → 연구소·QA·개발팀).
     */
    public static Set<Long> departmentSubtrees(List<DepartmentNode> departments, String token) {
        Map<Long, List<Long>> children = new HashMap<>();
        for (DepartmentNode node : departments) {
            if (node.parentId() != null) {
                children.computeIfAbsent(node.parentId(), k -> new ArrayList<>()).add(node.id());
            }
        }
        Set<Long> result = new HashSet<>();
        Deque<Long> stack = new ArrayDeque<>();
        departments.stream()
                .filter(node -> node.name() != null && node.name().toLowerCase(Locale.ROOT).contains(token))
                .forEach(node -> stack.push(node.id()));
        while (!stack.isEmpty()) {
            Long id = stack.pop();
            if (result.add(id)) {
                children.getOrDefault(id, List.of()).forEach(stack::push);
            }
        }
        return result;
    }

    /** SQL LIKE 패턴: %단어% (와일드카드 문자는 그대로 검색되도록 이스케이프). */
    public static String likePattern(String token) {
        return "%" + token.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }
}
