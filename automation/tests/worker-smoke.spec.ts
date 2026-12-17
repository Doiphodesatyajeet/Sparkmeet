import { test, expect } from "@playwright/test";
test.describe("SparkMeet Worker public safety checks", () => {
  test("health endpoint reports the expected service", async ({ request }) => {
    const response = await request.get("/health");
    expect(response.status()).toBe(200);
    const body = await response.json();
    expect(body.status).toBe("OK");
    expect(body.service).toBe("sparkmeet-cloudflare-worker");
    expect(body.project).toBe("zivox-430e7");
  });
  test("root health endpoint is also available", async ({ request }) => {
    const response = await request.get("/");
    expect(response.status()).toBe(200);
    const body = await response.json();
    expect(body.status).toBe("OK");
  });
  test("protected API rejects requests without a bearer token", async ({ request }) => {
    const response = await request.post("/api/v1/verifyAndActivateSubscription", { data: {} });
    expect(response.status()).toBe(401);
    const body = await response.json();
    expect(body.success).toBe(false);
  });
  test("unknown non-API route returns 404", async ({ request }) => {
    const response = await request.get("/automation-health-check-not-a-route");
    expect(response.status()).toBe(404);
  });
  test("CORS preflight is accepted", async ({ request }) => {
    const response = await request.fetch("/api/v1/performSwipeAction", {
      method: "OPTIONS",
      headers: { Origin: "https://example.com", "Access-Control-Request-Method": "POST" }
    });
    expect(response.status()).toBe(204);
    expect(response.headers()["access-control-allow-methods"]).toContain("POST");
  });
});
