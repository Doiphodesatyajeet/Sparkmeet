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

export async function enforceDistributedRateLimit(env, endpointKey, userId, limit = 30, windowMs = 60000) {
  if (customRateLimiterForTesting) {
    return await customRateLimiterForTesting({ endpointKey, userId, limit, windowMs });
  }

  if (!env || !env.RATE_LIMITER) {
    // Fail closed if distributed limiter binding is unavailable
    throw new Error("Distributed rate limiter service unavailable (binding missing).");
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
      throw new Error(errData.error || "Rate limit exceeded. Please try again later.");
    }
    if (!res.ok) {
      throw new Error("Distributed rate limiter service unavailable.");
    }
    return await res.json();
  } catch (err) {
    if (err instanceof Error && err.message.includes("Rate limit exceeded")) {
      throw err;
    }
    // Fail closed on any network, stub, or storage failure
    throw new Error(`Rate limiter failure: ${err.message || "service unavailable"}`);
  }
}
