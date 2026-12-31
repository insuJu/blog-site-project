// 탭 사이에는 갱신 결과와 변경 식별자만 공유한다. JWT는 HttpOnly 쿠키에만 둔다.
const key = "writon:session";
const events = new EventTarget();
let memory = "";
const pending = new Map();

export function currentRevision() {
  try {
    return localStorage.getItem(key) ?? memory;
  } catch {
    return memory;
  }
}

function notify(revision) {
  const [state] = revision.split(":");
  if (state === "expired" || state === "logout") {
    events.dispatchEvent(new Event("signed-out"));
  }
}

window.addEventListener("storage", (event) => {
  if (event.key === key && event.newValue === currentRevision()) {
    notify(event.newValue || "");
  }
});

export function onSignedOut(callback) {
  events.addEventListener("signed-out", callback);
  return () => events.removeEventListener("signed-out", callback);
}

export function publishSession(state, code = "", status = 0) {
  memory = `${state}:${code}:${status}:${Date.now()}:${Math.random()}`;
  try {
    localStorage.setItem(key, memory);
  } catch {
    // 저장소가 차단된 환경에서도 현재 탭의 요청은 함께 처리한다.
  }
  notify(memory);
}

async function rotate(auth, revision) {
  // 잠금을 기다리는 동안 다른 탭에서 처리한 결과를 재사용한다.
  const latest = currentRevision();
  if (latest !== revision) {
    const [state, code, status] = latest.split(":");
    if (state === "rotated") return;
    // 로그아웃 또는 계정 전환 이전의 요청을 새 계정으로 보내지 않는다.
    const error = new Error("Session changed while waiting for refresh");
    if (Number(status)) error.response = { status: Number(status), data: { code: code || undefined } };
    if (code) error.code = code;
    throw error;
  }

  try {
    await auth.post("/auth/refresh");
    publishSession("rotated");
  } catch (error) {
    const { status, data } = error.response ?? {};
    if (status === 401 || (status === 404 && data?.code === "ACCOUNT001")) {
      // Web Locks를 지원하지 않는 환경에서 다른 탭이 먼저 교체했을 수 있다.
      if (data?.code === "AUTH007") {
        try {
          const result = await auth.get("/users/me");
          if (result.data?.data) return;
        } catch (checkError) {
          if (![401, 403].includes(checkError.response?.status)) throw checkError;
        }
      }
      publishSession("expired", data?.code, status);
    } else {
      // 일시적인 장애로 로그인 상태를 지우지 않는다.
      publishSession("unavailable", status ? data?.code : error.code, status);
    }
    throw error;
  }
}

export function refreshSession(auth, revision) {
  if (!pending.has(revision)) {
    const run = () => rotate(auth, revision);
    const request = navigator.locks && AbortSignal.timeout
      ? navigator.locks.request(key, { signal: AbortSignal.timeout(25000) }, run)
      : run();
    pending.set(revision, request.finally(() => pending.delete(revision)));
  }
  return pending.get(revision);
}
