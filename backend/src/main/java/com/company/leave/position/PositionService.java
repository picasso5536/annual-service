package com.company.leave.position;

import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 직급 목록 관리(시스템 설정 › 직급, 2026-10-27 사용자 결정): 추가·이름 바꾸기·순서 바꾸기·지우기.
 * 이름은 앞뒤 공백을 빼고 겹치지 않아야 한다. 쓰는 사용자(퇴사자 포함)가 있는 직급은 지우지 못한다.
 */
@Service
public class PositionService {

    private final PositionRepository positionRepository;

    public PositionService(PositionRepository positionRepository) {
        this.positionRepository = positionRepository;
    }

    /** 목록 순서대로, 직급마다 쓰는 사용자 수와 함께 */
    @Transactional(readOnly = true)
    public List<PositionDtos.Item> list() {
        Map<Long, Long> counts = new HashMap<>();
        for (Object[] row : positionRepository.countEmployeesByPosition()) {
            counts.put((Long) row[0], (Long) row[1]);
        }
        return positionRepository.findAllByOrderBySortOrderAscNameAsc().stream()
                .map(p -> toItem(p, counts.getOrDefault(p.getId(), 0L)))
                .toList();
    }

    /** 맨 뒤에 추가 */
    @Transactional
    public PositionDtos.Item create(PositionDtos.Request req) {
        String name = normalize(req.name());
        if (positionRepository.existsByName(name)) {
            throw duplicate(name);
        }
        Position saved = positionRepository.save(new Position(name, positionRepository.maxSortOrder() + 1));
        return toItem(saved, 0);
    }

    /** 이름 바꾸기: 이 직급을 쓰는 사용자에게 바로 반영된다 */
    @Transactional
    public PositionDtos.Item rename(Long id, PositionDtos.Request req) {
        Position position = get(id);
        String name = normalize(req.name());
        positionRepository.findByName(name).filter(other -> !other.getId().equals(id)).ifPresent(other -> {
            throw duplicate(name);
        });
        position.rename(name);
        return toItem(position, positionRepository.countEmployees(id));
    }

    /** 순서 바꾸기: 모든 직급을 새 순서로 보낸다(빠지거나 겹치거나 없는 id 면 거절) */
    @Transactional
    public List<PositionDtos.Item> reorder(PositionDtos.Order req) {
        List<Position> all = positionRepository.findAll();
        Set<Long> known = new HashSet<>(all.stream().map(Position::getId).toList());
        if (req.ids().size() != all.size() || !known.equals(new HashSet<>(req.ids()))) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "직급 목록이 바뀌었습니다. 새로고침한 뒤 다시 해 주세요.");
        }
        Map<Long, Position> byId = new HashMap<>();
        all.forEach(p -> byId.put(p.getId(), p));
        for (int i = 0; i < req.ids().size(); i++) {
            byId.get(req.ids().get(i)).moveTo(i);
        }
        return list();
    }

    /** 지우기: 쓰는 사용자가 있으면 막는다(2026-10-27 사용자 결정) */
    @Transactional
    public void delete(Long id) {
        Position position = get(id);
        long used = positionRepository.countEmployees(id);
        if (used > 0) {
            throw new BusinessException(ErrorCode.CONFLICT,
                    "'" + position.getName() + "' 직급을 쓰는 사용자가 " + used + "명 있어 지울 수 없습니다. 사용자 관리에서 직급을 먼저 바꿔 주세요.");
        }
        positionRepository.delete(position);
    }

    private Position get(Long id) {
        return positionRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "직급을 찾을 수 없습니다."));
    }

    private static String normalize(String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "직급 이름을 입력해 주세요.");
        }
        return trimmed;
    }

    private static BusinessException duplicate(String name) {
        return new BusinessException(ErrorCode.CONFLICT, "'" + name + "' 직급이 이미 있습니다.");
    }

    private static PositionDtos.Item toItem(Position p, long employeeCount) {
        return new PositionDtos.Item(p.getId(), p.getName(), p.getSortOrder(), employeeCount);
    }
}
