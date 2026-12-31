// npm run test:auth — 설치된 Chrome과 임시 HTTP 서버에서 쿠키를 공유하는 두 탭을 검증한다.
import assert from "node:assert/strict";
import { createServer } from "node:http";
import { resolve } from "node:path";
import test from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import { chromium } from "playwright-core";
import { build } from "vite";

test("Writon session rotation in two Chrome tabs", { timeout: 60000 }, async (t) => {
  const entry = resolve("auth-fixture.js").replaceAll("\\", "/");
  const bundle = await build({
    configFile: false,
    logLevel: "error",
    define: { "import.meta.env.VITE_API_BASE_URL": '""' },
    esbuild: { jsx: "automatic" },
    build: { write: false, rollupOptions: { input: entry } },
    plugins: [{
      name: "auth-fixture",
      resolveId(id) { if (id === entry) return id; },
      load(id) {
        if (id === entry) return `
          import { createElement } from "react";
          import { createRoot } from "react-dom/client";
          import client from "./src/api/client";
          import { AuthProvider, useAuth } from "./src/contexts/AuthContext";
          window.client = client;
          function View() {
            window.auth = useAuth();
            return auth.loading ? "loading" : auth.isAuthenticated ? "in" : "out";
          }
          createRoot(document.body).render(createElement(AuthProvider, null, createElement(View)));
        `;
      },
    }],
  });

  let mode = "normal";
  let generation = 0;
  let calls = 0;
  let requests = 0;
  const cookie = (name, value) => name + "=" + value + "; HttpOnly; SameSite=Lax; Path=/";
  const pair = () => [cookie("accessToken", "a" + generation), cookie("refreshToken", "r" + generation)];
  const server = createServer(async (req, res) => {
    const reply = (status, data, cookies = []) => {
      res.writeHead(status, { "Content-Type": "application/json", "Set-Cookie": cookies });
      res.end(JSON.stringify(data));
    };
    if (req.url === "/") {
      res.writeHead(200, { "Content-Type": "text/html" });
      return res.end('<body><script type="module" src="/app.js"></script></body>');
    }
    if (req.url === "/app.js") {
      res.writeHead(200, { "Content-Type": "text/javascript" });
      return res.end(bundle.output[0].code);
    }
    const cookies = (req.headers.cookie ?? "").split("; ");
    if (req.url === "/api/users/me" && !cookies.some(c => c.startsWith("refreshToken="))) return reply(401, {});
    if (req.url === "/api/auth/login") {
      generation++;
      return reply(200, {}, pair());
    }
    if (req.url === "/api/auth/refresh") {
      calls++;
      await delay(200);
      if (mode === "offline") return reply(503, {});
      if (mode === "timeout") return;
      if (mode === "recursive") return reply(401, { code: "AUTH003" });
      if (mode === "revoked" || !cookies.includes("refreshToken=r" + generation)) {
        if (mode === "normal") await delay(80);
        return reply(401, { code: "AUTH007" });
      }
      generation++;
      return reply(200, {}, pair());
    }
    if (req.url === "/api/work") requests++;
    if (mode === "repeat" || !cookies.includes("accessToken=a" + generation)) {
      return reply(401, { code: "AUTH003" });
    }
    if (req.url === "/api/auth/logout") {
      return reply(200, {}, pair().map(value => value + "; Max-Age=0"));
    }
    return reply(200, { data: { username: "tester" } });
  });
  await new Promise(done => server.listen(0, "127.0.0.1", done));
  t.after(() => { server.close(); server.closeAllConnections(); });
  const browser = await chromium.launch({ channel: "chrome", headless: true });
  t.after(() => browser.close());
  const context = await browser.newContext();
  const url = "http://127.0.0.1:" + server.address().port;
  const tabs = await Promise.all([context.newPage(), context.newPage()]);
  const state = value => Promise.all(tabs.map(page =>
    page.waitForFunction(v => document.body.innerText.trim() === v, value, { timeout: 3000 })));
  await tabs[0].goto(url);
  await tabs[0].waitForFunction(() => window.auth && !auth.loading);
  await tabs[0].evaluate(() => auth.login({ username: "tester" }));
  await tabs[1].goto(url);
  await state("in");

  async function batch(scenario, expected, count = 1) {
    mode = scenario;
    calls = requests = 0;
    await context.clearCookies({ name: "accessToken" });
    const results = await Promise.all(tabs.map(page => page.evaluate(() =>
      Promise.all(Array.from({ length: 3 }, () => client.get("/work").then(
        r => r.status, e => e.response?.data?.code ?? e.response?.status ?? e.code ?? "rejected"
      )))
    )));
    assert.equal(calls, count, scenario);
    assert.equal(results.flat().length, 6);
    if (expected) assert.deepEqual(results.flat(), Array(6).fill(expected), scenario);
    else assert.ok(results.flat().every(value => value !== 200), scenario);
    t.diagnostic(scenario + ": " + calls + " refresh, " + results.flat().join(", "));
  }

  await batch("normal", 200);
  assert.equal(requests, 12);
  assert.equal(await tabs[0].evaluate(() => document.cookie), "");
  await batch("normal", 200);
  await batch("offline", 503);
  await state("in");
  await batch("normal", 200);
  await batch("repeat", "AUTH003");
  assert.equal(requests, 12);
  await batch("revoked", "AUTH007");
  await state("out");
  mode = "normal";
  await tabs[0].evaluate(() => auth.login({ username: "tester" }));
  await tabs[1].reload();
  await state("in");
  await batch("timeout", "ECONNABORTED");
  await state("in");
  await batch("normal", 200);
  await tabs[0].evaluate(() => auth.logout());
  await state("out");
  assert.equal((await context.cookies()).length, 0);
  await tabs[0].evaluate(() => auth.login({ username: "tester" }));
  await tabs[1].reload();
  await state("in");
  // Web Locks가 없는 탭끼리 같은 쿠키를 보내면 한쪽은 AUTH007을 받는다.
  await Promise.all(tabs.map(page => page.evaluate(() =>
    Object.defineProperty(navigator, "locks", { configurable: true, value: undefined })
  )));
  await batch("normal", 200, 2);
  await state("in");
  await Promise.all(tabs.map(page => page.evaluate(() => delete navigator.locks)));
  await batch("recursive", "AUTH003");
  await state("out");
});
