import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { createRequire } from "node:module";
import { join } from "node:path";

const requireFromCollector = createRequire(new URL("../../collector/package.json", import.meta.url));
const { chromium } = requireFromCollector("playwright");

const frontend = "http://127.0.0.1:15173";
const backend = "http://127.0.0.1:18080";
const runtime = "http://127.0.0.1:18787";
const allowedOrigins = new Set([frontend, backend, runtime]);

const browser = await chromium.launch();
try {
  const context = await browser.newContext({
    viewport: { width: 1440, height: 1000 },
    serviceWorkers: "block",
  });
  await context.route("**/*", (route) =>
    allowedOrigins.has(new URL(route.request().url()).origin) ? route.continue() : route.abort(),
  );

  const page = await context.newPage();
  await page.goto(frontend + "/connect");
  await page.waitForURL(frontend + "/login");

  await page.goto(frontend + "/signup");
  await page.locator("#signup-org").fill("ReviewNary CI Test");
  await page.locator("#signup-name").fill("Test Operator");
  await page.locator("#signup-email").fill(`reviewnary-ci-${randomUUID()}@example.invalid`);
  await page.locator("#signup-password").fill(randomUUID());
  await page.locator("#signup-terms").check();
  const [signup] = await Promise.all([
    page.waitForResponse((response) =>
      response.url() === backend + "/api/auth/signup" && response.request().method() === "POST",
    ),
    page.getByRole("button", { name: "계정 만들기", exact: true }).click(),
  ]);
  assert.equal(signup.ok(), true, `Synthetic signup returned HTTP ${signup.status()}`);
  await page.waitForURL(frontend + "/connect");
  await page.getByRole("heading", { name: "채널 연결", exact: true }).waitFor();
  await page.screenshot({ path: join(process.argv[2], "channel-connection.png") });
} finally {
  await browser.close();
}
