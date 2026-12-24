// 실행 전 docs/swagger.md의 일회용 로컬 환경과 테스트 계정을 준비한다.
const { randomBytes } = require("node:crypto");
const { chromium } = require("playwright-core");

const { SWAGGER_PORT, SWAGGER_PHONE, SWAGGER_PASSWORD, CHROME_PATH } = process.env;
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

  async function execute(id, method, path, status, token, body) {
    step = id + " HTTP " + status;
    const block = page.locator('.opblock[id$="-' + id + '"]');
    if (!await block.locator(".opblock-body").isVisible()) {
      await block.locator(".opblock-summary-control").click();
    }
    if (!await block.locator("button.execute").isVisible()) {
      await block.locator(".try-out__btn").click();
    }
    if (body) await block.locator("textarea.body-param__text").fill(JSON.stringify(body));
    const [response] = await Promise.all([
      page.waitForResponse(res => res.url() === base + "/api/v1" + path && res.request().method() === method),
      block.locator("button.execute").click()
    ]);
    const auth = await response.request().headerValue("authorization");
    check(auth === (token ? "Bearer " + token : null));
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

  await me(401);
  // 다른 인증 방식의 값은 회원 API와 공개 로그인 요청에 포함되면 안 된다.
  await authorize("TaskLink", randomBytes(32).toString("base64url"));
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
  const logout = await execute("logout", "DELETE", "/auth/session", 204, accessToken);
  check((await logout.body()).length === 0);
  // Swagger 화면에 남은 토큰을 그대로 보내 서버 쪽 회수를 확인한다.
  const denied = await me(401, accessToken);
  check((await denied.json()).code === "AUTH_REQUIRED");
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
