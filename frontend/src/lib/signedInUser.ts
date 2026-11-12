import { queryClient } from "@/lib/queryClient";
import { useUnsavedChangesStore } from "@/store/unsavedChanges";

/**
 * 같은 브라우저의 탭끼리 "지금 로그인한 사람"을 맞춘다(2026-11-12 Fable 점검 M6·L5).
 *
 * 로그인 쿠키는 모든 탭이 같이 쓰는데 "누구인지"는 탭마다 메모리(store/auth)에만 있다. 공용 PC 에서 A 가 탭을 둔 채
 * 자리를 뜨고 B 가 다른 탭에서 로그인하면, A 의 탭은 화면은 A 인데 요청은 B 로 나가 A 가 신청한 휴가가 B 명의로 만들어졌다.
 * <ul>
 *   <li>로그인에 성공하면 localStorage 에 사용자 id 와 시각만 적는다(이름·이메일은 적지 않는다). 다른 탭은 storage 이벤트로 받아
 *       자기 화면의 사람과 다르면 저장하지 않은 입력까지 버리고 첫 화면으로 새로 연다.</li>
 *   <li>세션 연장·실시간 재연결·새로 받기로 오는 /auth/me 응답의 id 가 화면의 사람과 달라도 같게 처리한다
 *       (저장소를 못 쓰는 브라우저, 이벤트를 놓친 경우).</li>
 *   <li>로그인 화면은 앞사람이 보던 주소(검색어 포함)로 보내지 않는다: 이 탭의 마지막 사용자(sessionStorage, 새로 고쳐도 남는다),
 *       없으면 이 브라우저의 마지막 로그인 사용자가 지금 로그인한 사람과 같을 때만 돌아갈 주소를 쓴다.</li>
 * </ul>
 * 같은 사람이 다시 로그인하거나 새로 고치는 평소 흐름은 바뀌지 않는다.
 */

/** 이 브라우저에서 마지막으로 로그인한 사용자: {"id":12,"at":1731391200000}. 시각은 같은 값이어도 이벤트가 나게 넣는다 */
const SIGNED_IN_KEY = "auth.signedInUser";
/** 이 탭에서 마지막으로 화면에 있던 사용자 id(로그아웃돼도 지우지 않는다: 로그인 화면이 돌아갈 주소의 주인을 알려고) */
const TAB_USER_KEY = "auth.tabUserId";

/** 지금 이 탭 화면의 사용자 id(로그아웃 상태면 null). store/auth 가 바뀔 때마다 알려 준다 */
let shownUserId: number | null = null;
let switching = false;

function parseId(raw: string | null): number | null {
  if (!raw) return null;
  try {
    const id = (JSON.parse(raw) as { id?: unknown }).id;
    return typeof id === "number" ? id : null;
  } catch {
    return null;
  }
}

/** 로그인 성공: 다른 탭에 알린다 */
export function announceSignIn(userId: number) {
  try {
    localStorage.setItem(SIGNED_IN_KEY, JSON.stringify({ id: userId, at: Date.now() }));
  } catch {
    // 저장소를 못 쓰면 다른 탭은 /auth/me 응답으로 알아챈다
  }
}

/** store/auth 의 사용자가 바뀔 때마다 부른다 */
export function rememberShownUser(userId: number | null) {
  shownUserId = userId;
  if (userId == null) return;
  try {
    sessionStorage.setItem(TAB_USER_KEY, String(userId));
  } catch {
    // 못 쓰면 돌아갈 주소의 주인은 이 브라우저의 마지막 로그인 사용자로 판단한다
  }
}

/**
 * 로그인 화면의 돌아갈 주소(from)를 남긴 사람으로 보는 id: 이 탭의 마지막 사용자, 없으면 이 브라우저의 마지막 로그인 사용자.
 * 아무 기록이 없으면 null(처음 쓰는 브라우저에서 메일 링크로 들어온 경우). 로그인하면 기록이 지금 사람으로 바뀌므로 로그인 전에 읽는다.
 */
export function readReturnPathOwner(): number | null {
  try {
    // 없으면 Number(null) = 0 이라 아래 검사에서 걸러진다
    const tabUser = Number(sessionStorage.getItem(TAB_USER_KEY));
    if (Number.isInteger(tabUser) && tabUser > 0) return tabUser;
  } catch {
    // 아래로
  }
  try {
    return parseId(localStorage.getItem(SIGNED_IN_KEY));
  } catch {
    return null;
  }
}

/** 이 탭의 화면은 다른 사람의 것이 됐다: 저장하지 않은 입력·화면 데이터를 버리고 첫 화면으로 새로 연다 */
function switchToOtherUser() {
  if (switching) return;
  switching = true;
  // 다른 사람 명의로 저장될 입력이라 묻지 않고 버린다(브라우저의 "나가시겠습니까" 경고도 나지 않게 먼저)
  useUnsavedChangesStore.getState().discardAll();
  queryClient.clear();
  window.location.replace("/");
}

/** /auth/me 응답을 받을 때마다 부른다(api/client 의 응답 처리) */
export function checkMeResponse(userId: unknown) {
  if (typeof userId !== "number" || shownUserId == null) return;
  if (userId !== shownUserId) switchToOtherUser();
}

if (typeof window !== "undefined") {
  window.addEventListener("storage", (e) => {
    if (e.key !== SIGNED_IN_KEY || shownUserId == null) return;
    const id = parseId(e.newValue);
    if (id != null && id !== shownUserId) switchToOtherUser();
  });
}
