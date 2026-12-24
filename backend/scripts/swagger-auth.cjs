// 실행 전 docs/swagger.md의 일회용 로컬 환경과 테스트 계정을 준비한다.
const { randomBytes, randomUUID } = require("node:crypto");
const { chromium } = require("playwright-core");

// 전용 통합 테스트는 일회용 자격 증명을 파일이나 명령행에 남기지 않고 표준 입력으로 전달한다.
let fixture;
if (process.argv.includes("--guest")) {
  try {
    fixture = JSON.parse(require("node:fs").readFileSync(0, "utf8"));
    check(fixture.active && fixture.reject && fixture.expired && fixture.phone && fixture.password);
  } catch {
    throw new Error("일회용 테스트 입력을 확인하세요.");
  }
}
const { SWAGGER_PORT, CHROME_PATH } = process.env;
const SWAGGER_PHONE = fixture?.phone ?? process.env.SWAGGER_PHONE;
const SWAGGER_PASSWORD = fixture?.password ?? process.env.SWAGGER_PASSWORD;
if (!/^\d{1,5}$/.test(SWAGGER_PORT) || !/^010\d{8}$/.test(SWAGGER_PHONE) || !SWAGGER_PASSWORD || !CHROME_PATH) {
  throw new Error("Swagger 테스트 환경변수를 확인하세요.");
}
const base = "http://127.0.0.1:" + SWAGGER_PORT;
let step = "Chrome 시작";

function check(condition) {
  if (!condition) throw new Error("verification failed");
}

async function verify(browser) {
  const page = await browser.newPage();
  page.setDefaultTimeout(10000);
  // 인증 정보가 로컬 테스트 서버 밖으로 나가지 않도록 외부 요청을 차단한다.
  await page.route("**/*", route => new URL(route.request().url()).origin === base
    ? route.continue() : route.abort());

  async function execute(id, method, path, status, token, body, key) {
    step = id + " HTTP " + status;
    const block = page.locator('.opblock[id$="-' + id + '"]');
    if (!await block.locator(".opblock-body").isVisible()) {
      await block.locator(".opblock-summary-control").click();
    }
    if (!await block.locator("button.execute").isVisible()) {
      await block.locator(".try-out__btn").click();
    }
    if (key) {
      await block.locator('tr[data-param-name="Idempotency-Key"] input').fill(key);
    }
    if (body) await block.locator("textarea.body-param__text").fill(JSON.stringify(body));
    const [response] = await Promise.all([
      page.waitForResponse(res => res.url() === base + "/api/v1" + path && res.request().method() === method),
      block.locator("button.execute").click()
    ]);
    const auth = await response.request().headerValue("authorization");
    check(auth === (token ? "Bearer " + token : null));
    if (key) check(await response.request().headerValue("idempotency-key") === key);
    if (response.status() !== status) step += " (actual " + response.status() + ")";
    check(response.status() === status);
    console.log(step + " OK");
    return response;
  }

  step = "Swagger UI";
  await page.goto(base + "/swagger-ui.html");
  const me = (status, token) => execute("me", "GET", "/me", status, token);
  async function authorize(name, value) {
    step = name + " Authorize";
    await page.locator(".auth-wrapper button.authorize").click();
    const modal = page.locator(".dialog-ux");
    const form = modal.locator(".auth-container").filter({ hasText: name });
    await form.locator("input").fill(value);
    await form.locator("button.authorize").click();
    await form.locator("button.authorize").waitFor({ state: "hidden" });
    await modal.locator("button.close-modal").click();
  }

  async function guestFlow(links, logoutMember) {
    const root = "/guest/request";
    const preview = (token, status) => execute("previewRequest", "GET", root, status, token);
    const decide = (token, decision) => execute("answerRequest", "POST", root + "/decision", 200, token, { decision });
    const work = (token, status) => execute("readWork", "GET", root + "/work", status, token);
    const save = (key, body, status) => execute("writeProgress", "POST", root + "/records",
      status, links.active, body, key);

    // 회원 JWT도 등록된 상태에서 문자 링크 전용 헤더와 수락 전 공개 범위를 검증한다.
    const summary = await (await preview(links.active, 200)).json();
    check(summary.status === "PENDING" && !("sharedInfo" in summary) && !("records" in summary));
    check((await (await work(links.active, 403)).json()).code === "REQUEST_FORBIDDEN");
    check((await (await decide(links.active, "ACCEPT")).json()).status === "ACCEPTED");
    const detail = await (await work(links.active, 200)).json();
    check(detail.requestId === summary.requestId && detail.sharedInfo.length === 1 &&
      detail.sharedInfo[0].value === "test-value" && detail.records.length === 0);

    const key = randomUUID();
    const note = { type: "NOTE", note: "진행 기록" };
    const saved = await (await save(key, note, 201)).json();
    check(saved.status === "IN_PROGRESS" && saved.records.length === 1 && saved.records[0].note === note.note);
    check(JSON.stringify(await (await save(key, note, 201)).json()) === JSON.stringify(saved));
    const conflict = await save(key, { type: "NOTE", note: "변경된 기록" }, 409);
    check((await conflict.json()).code === "IDEMPOTENCY_KEY_REUSED");
    const done = await (await save(randomUUID(), { type: "COMPLETE" }, 201)).json();
    check(done.status === "COMPLETED" && done.records.length === 2);
    check((await (await save(randomUUID(), note, 409)).json()).code === "WORK_COMPLETED");
    check((await (await work(links.active, 200)).json()).status === "COMPLETED");
    check((await (await preview(links.active, 200)).json()).status === "COMPLETED");

    await logoutMember();

    // 새로고침 후 인증 값이 사라지고 다른 업무의 링크만 사용되는지 확인한다.
    await page.reload();
    await preview(null, 401);
    await authorize("TaskLink", links.reject);
    const rejected = await (await decide(links.reject, "REJECT")).json();
    check(rejected.status === "REJECTED" && rejected.requestId !== summary.requestId);
    await work(links.reject, 403);
    await page.reload();
    await authorize("TaskLink", links.expired);
    check((await (await preview(links.expired, 410)).json()).code === "ACCESS_ENDED");
  }

  await me(401);
  // 다른 인증 방식의 값은 회원 API와 공개 로그인 요청에 포함되면 안 된다.
  await authorize("TaskLink", fixture?.active ?? randomBytes(32).toString("base64url"));
  await me(401);
  const login = await execute("login", "POST", "/auth/login", 200, null,
    { phone: SWAGGER_PHONE, password: SWAGGER_PASSWORD });
  const { accessToken, member } = await login.json();
  check(accessToken && member.userId);

  await authorize("Member", accessToken);
  const profile = await (await me(200, accessToken)).json();
  check(profile.userId === member.userId && profile.phoneMasked === member.phoneMasked);
  if (process.env.SWAGGER_NOTIFICATIONS === "true") {
    const inbox = await execute("notifications", "GET", "/me/notifications", 200, accessToken);
    check(Array.isArray((await inbox.json()).items));
  }
  async function logoutMember() {
    const logout = await execute("logout", "DELETE", "/auth/session", 204, accessToken);
    check((await logout.body()).length === 0);
    // Swagger 화면에 남은 토큰을 그대로 보내 서버 쪽 회수를 확인한다.
    const denied = await me(401, accessToken);
    check((await denied.json()).code === "AUTH_REQUIRED");
  }
  if (fixture) await guestFlow(fixture, logoutMember);
  else await logoutMember();
  await page.reload();
  await me(401);
}

(async () => {
  delete process.env.SWAGGER_PASSWORD;
  const browser = await chromium.launch({ executablePath: CHROME_PATH, headless: true });
  try {
    await verify(browser);
  } finally {
    await browser.close();
  }
})().catch(() => {
  // Playwright 오류 상세에는 요청 본문이나 입력값이 포함될 수 있다.
  console.error("검증 실패 단계: " + step);
  process.exitCode = 1;
});
