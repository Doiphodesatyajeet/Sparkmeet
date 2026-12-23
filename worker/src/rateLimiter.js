/**
 * Cloudflare Durable Object Rate Limiter for Matang Connect
 * Provides atomic, concurrency-safe, distributed per-user, per-endpoint rate limiting.
 */

export class RateLimiterDO {
  constructor(state, env) {
    this.state = state;
    this.storage = state.storage;
  }

  async fetch(request) {
    try {
      const body = await request.json().catch(() => ({}));
      const { action, limit = 30, windowMs = 60000 } = body;
      const now = Date.now();

      let data = await this.storage.get("state");
      if (!data || now >= data.resetAt) {
        data = { count: 0, resetAt: now + windowMs };
      }

      if (action === "check_and_increment") {
        if (data.count >= limit) {
          return new Response(
            JSON.stringify({ allowed: false, resetAt: data.resetAt, error: "Rate limit exceeded." }),
            { status: 429, headers: { "Content-Type": "application/json" } }
          );
        }
        data.count += 1;
        await this.storage.put("state", data);
        return new Response(
          JSON.stringify({ allowed: true, count: data.count, resetAt: data.resetAt }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }

      return new Response(JSON.stringify({ error: "Invalid action" }), {
        status: 400,
        headers: { "Content-Type": "application/json" },
      });
    } catch (err) {
      return new Response(
        JSON.stringify({ error: `Rate limiter internal error: ${err.message}` }),
        { status: 500, headers: { "Content-Type": "application/json" } }
      );
    }
  }
}

let customRateLimiterForTesting = null;

export function _setCustomRateLimiterForTesting(limiter) {
  customRateLimiterForTesting = limiter;
}

function createRateLimitError(message, statusCode, code) {
  const err = new Error(message);
  err.statusCode = statusCode;
  err.code = code;
  return err;
}

export async function enforceDistributedRateLimit(env, endpointKey, userId, limit = 30, windowMs = 60000) {
  if (customRateLimiterForTesting) {
    try {
      return await customRateLimiterForTesting({ endpointKey, userId, limit, windowMs });
    } catch (err) {
      if (err instanceof Error && err.message.includes("Rate limit exceeded")) {
        throw createRateLimitError(err.message, 429, "RATE_LIMIT_EXCEEDED");
      }
      if (typeof err?.statusCode === "number") {
        throw err;
      }
      throw createRateLimitError(
        `Rate limiter failure: ${err?.message || "service unavailable"}`,
        503,
        "RATE_LIMITER_UNAVAILABLE"
      );
    }
  }

  if (!env || !env.RATE_LIMITER) {
    // Fail closed with HTTP 503 if distributed limiter binding is unavailable
    throw createRateLimitError(
      "Distributed rate limiter service unavailable (binding missing).",
      503,
      "RATE_LIMITER_UNAVAILABLE"
    );
  }

  try {
    const id = env.RATE_LIMITER.idFromName(`${endpointKey}:${userId}`);
    const stub = env.RATE_LIMITER.get(id);
    const res = await stub.fetch("https://rate-limiter/check", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ action: "check_and_increment", limit, windowMs }),
    });

    if (res.status === 429) {
      const errData = await res.json().catch(() => ({}));
      throw createRateLimitError(
        errData.error || "Rate limit exceeded. Please try again later.",
        429,
        "RATE_LIMIT_EXCEEDED"
      );
    }
    if (!res.ok) {
      throw createRateLimitError(
        "Distributed rate limiter service unavailable.",
        503,
        "RATE_LIMITER_UNAVAILABLE"
      );
    }
    return await res.json();
  } catch (err) {
    if (err?.statusCode === 429 || (err instanceof Error && err.message.includes("Rate limit exceeded"))) {
      if (!err.statusCode) err.statusCode = 429;
      if (!err.code) err.code = "RATE_LIMIT_EXCEEDED";
      throw err;
    }
    if (err?.statusCode === 503) {
      throw err;
    }
    // Fail closed with HTTP 503 on any network, stub, or storage failure
    throw createRateLimitError(
      `Rate limiter failure: ${err?.message || "service unavailable"}`,
      503,
      "RATE_LIMITER_UNAVAILABLE"
    );
  }
}
