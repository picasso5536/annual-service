package com.company.leave.absence;

import com.company.leave.absence.domain.AbsenceMaxUnit;
import com.company.leave.absence.domain.AbsenceType;
import com.company.leave.absence.dto.AbsenceTypeDtos;
import com.company.leave.absence.repository.AbsenceTypeRepository;
import com.company.leave.common.exception.BusinessException;
import com.company.leave.common.exception.ErrorCode;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 휴직 종류 관리(관리 › 휴직 종류, 2026-11-17 결정 2. 2026-11-19 시스템 설정에서 옮김): 추가·수정·순서 바꾸기·지우기.
 * <ul>
 *   <li>이름은 앞뒤 공백을 빼고 1~60자, 겹치지 않는다.</li>
 *   <li>최대 기간은 한 번 신청의 상한이다. 숫자와 단위를 함께 두거나 함께 비우고(비우면 한 번에 10년까지), 일은 1~3650,
 *       개월은 1~120(10년)이다(2026-11-20 사용자 결정(점검 L1): 모두 10년, 시작일은 오늘부터 10년 안. 그 전에는 비우면
 *       제한 없음).</li>
 *   <li>쓰인 종류도 지울 수 있다. 휴직 기록은 신청 시점의 이름·구분·연차 계산을 스냅샷으로 남기고 종류 연결만
 *       비워지므로(외래 키 ON DELETE SET NULL) 지난 기록과 연차 계산은 그대로다. 종류가 하나도 없어도 된다.</li>
 * </ul>
 * 기본 다섯 종류(육아휴직·가족돌봄휴직·업무상 재해 휴직·병역 휴직·약정 휴직(개인 사유))는 V38 마이그레이션이 한 번만 넣는다.
 */
@Service
@RequiredArgsConstructor
public class AbsenceTypeService {

    static final int NAME_MAX = 60;

    private final AbsenceTypeRepository repository;

    /** 목록 순서대로(같으면 만든 순). 사원도 신청할 때 고르려고 본다 */
    @Transactional(readOnly = true)
    public List<AbsenceTypeDtos.Item> list() {
        return repository.findAllByOrderBySortOrderAscIdAsc().stream().map(AbsenceTypeDtos.Item::from).toList();
    }

    /** 맨 뒤에 추가 */
    @Transactional
    public AbsenceTypeDtos.Item create(AbsenceTypeDtos.Request req) {
        String name = normalizeName(req.name());
        requireValidMax(req.maxAmount(), req.maxUnit());
        repository.findByName(name).ifPresent(other -> {
            throw duplicate(name);
        });
        AbsenceType saved = repository.save(new AbsenceType(name, req.category(), req.countsAsAttendance(),
                req.maxAmount(), req.maxUnit(), req.reasonRequired(), repository.maxSortOrder() + 1));
        return AbsenceTypeDtos.Item.from(saved);
    }

    /** 수정: 이미 있는 휴직 기록은 그때 값(스냅샷)을 쓰므로 바뀌지 않는다 */
    @Transactional
    public AbsenceTypeDtos.Item update(Long id, AbsenceTypeDtos.Request req) {
        AbsenceType type = get(id);
        String name = normalizeName(req.name());
        requireValidMax(req.maxAmount(), req.maxUnit());
        repository.findByName(name).filter(other -> !other.getId().equals(id)).ifPresent(other -> {
            throw duplicate(name);
        });
        type.update(name, req.category(), req.countsAsAttendance(), req.maxAmount(), req.maxUnit(), req.reasonRequired());
        return AbsenceTypeDtos.Item.from(type);
    }

    /** 순서 바꾸기: 모든 종류를 새 순서로 보낸다(빠지거나 겹치거나 없는 id 면 거절) */
    @Transactional
    public List<AbsenceTypeDtos.Item> reorder(AbsenceTypeDtos.Order req) {
        List<AbsenceType> all = repository.findAll();
        Set<Long> known = new HashSet<>(all.stream().map(AbsenceType::getId).toList());
        if (req.ids().size() != all.size() || !known.equals(new HashSet<>(req.ids()))) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "휴직 종류 목록이 바뀌었습니다. 새로고침한 뒤 다시 해 주세요.");
        }
        Map<Long, AbsenceType> byId = new HashMap<>();
        all.forEach(t -> byId.put(t.getId(), t));
        for (int i = 0; i < req.ids().size(); i++) {
            byId.get(req.ids().get(i)).moveTo(i);
        }
        return list();
    }

    /** 지우기: 쓰인 종류도 지운다(기록은 스냅샷이라 남는다) */
    @Transactional
    public void delete(Long id) {
        repository.delete(get(id));
    }

    private AbsenceType get(Long id) {
        return repository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "휴직 종류를 찾을 수 없습니다."));
    }

    private static String normalizeName(String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "휴직 종류 이름을 입력해 주세요.");
        }
        if (trimmed.length() > NAME_MAX) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "휴직 종류 이름은 " + NAME_MAX + "자까지 쓸 수 있습니다.");
        }
        return trimmed;
    }

    /** 최대 기간: 숫자와 단위를 함께 두거나 함께 비운다. 일 1~3650, 개월 1~120(10년, {@link AbsenceMaxUnit#limit}) */
    private static void requireValidMax(Integer amount, AbsenceMaxUnit unit) {
        if (amount == null && unit == null) {
            return;
        }
        if (amount == null || unit == null) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "최대 기간은 숫자와 단위(일·개월)를 함께 입력하거나 둘 다 비워 주세요.");
        }
        if (amount < 1 || amount > unit.limit()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "최대 기간은 1~" + unit.limit() + unit.label() + " 사이로 입력해 주세요.");
        }
    }

    private static BusinessException duplicate(String name) {
        return new BusinessException(ErrorCode.CONFLICT, "'" + name + "' 휴직 종류가 이미 있습니다.");
    }
}
