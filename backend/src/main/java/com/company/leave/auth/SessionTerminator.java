package com.company.leave.auth;

import com.company.leave.realtime.RealtimeHub;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.stereotype.Service;

/**
 * 사용자별 서버 세션 강제 종료(로그아웃·퇴사·비밀번호 변경 등).
 * 지운 뒤에는 그 사용자의 열린 화면에 실시간으로 알려 바로 로그인 화면으로 가게 한다({@link RealtimeHub#signOut}).
 * 남기는 세션이 있으면(본인 비밀번호 변경) 그 세션의 화면에는 보내지 않는다({@link RealtimeHub#signOutExcept}).
 * 세션의 principal 인덱스는 이메일(변경 가능) 대신 직원 ID 로 둔다 → {@link #principalName(Long)}.
 */
@Service
@RequiredArgsConstructor
public class SessionTerminator {

    private final FindByIndexNameSessionRepository<? extends Session> sessionRepository;
    private final RealtimeHub realtimeHub;

    /** 세션 인덱스(PRINCIPAL_NAME)에 기록하는 값. 로그인 시 세션 속성으로 명시 저장한다. */
    public static String principalName(Long employeeId) {
        return String.valueOf(employeeId);
    }

    /** 해당 사용자의 모든 세션 삭제. */
    public void terminateAll(Long employeeId) {
        terminateAllExcept(employeeId, null);
    }

    /**
     * 현재 세션은 새 ID 로 재발급해 유지하고, 같은 사용자의 다른 세션(다른 기기)은 모두 삭제.
     * 순서 주의: ID 를 먼저 바꾸면 저장소(DB)에는 아직 옛 ID 로 남아 있어 현재 세션까지 지우게 되므로,
     * 현재 ID 기준으로 다른 세션을 먼저 지운 뒤 ID 를 바꾼다.
     */
    public void renewCurrentAndTerminateOthers(Long employeeId, HttpServletRequest request) {
        String oldId = request.getSession().getId();
        terminateAllExcept(employeeId, oldId);
        String newId = request.changeSessionId();
        // 이 브라우저의 실시간 연결은 옛 세션 ID 로 기억돼 있다. 새 ID 로 바꿔 두지 않으면 뒤이은 자동 로그아웃이
        // 그 연결을 찾지 못한다(L10). 이 연결은 위에서 signed-out 을 보낼 대상에서 빠져 열린 채 남는다
        realtimeHub.renameSession(oldId, newId);
    }

    /**
     * 해당 사용자의 세션 중 keepSessionId 를 제외하고 모두 삭제. 지운 것이 있으면 남긴 세션으로 연 실시간 연결을 뺀 나머지에만
     * "signed-out" 을 보낸다: 남긴 브라우저에도 보내면 그 화면이 로그인 상태를 다시 확인하다 로그인 화면으로 튕긴다.
     * keepSessionId 가 null 이면(로그아웃·퇴사 등) 그 사람의 모든 연결에 보낸다.
     */
    public void terminateAllExcept(Long employeeId, String keepSessionId) {
        List<String> ids = sessionRepository.findByPrincipalName(principalName(employeeId)).keySet().stream()
                .filter(id -> !id.equals(keepSessionId))
                .toList();
        ids.forEach(sessionRepository::deleteById);
        if (ids.isEmpty()) {
            return;
        }
        if (keepSessionId == null) {
            realtimeHub.signOut(employeeId);
        } else {
            realtimeHub.signOutExcept(employeeId, keepSessionId);
        }
    }

    /**
     * 세션 하나가 끝났다(자동 로그아웃, 세션 삭제는 호출한 쪽이 한다): 그 세션으로 연 실시간 연결만 닫는다.
     * 같은 사람의 다른 기기 연결은 남긴다.
     */
    public void sessionEnded(Long employeeId, String sessionId) {
        realtimeHub.signOutSession(employeeId, sessionId);
    }
}
