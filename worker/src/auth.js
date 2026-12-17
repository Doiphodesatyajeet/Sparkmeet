/**
 * Firebase Authentication ID Token verification for Cloudflare Workers
 * Uses native Web Crypto (crypto.subtle) without Node.js dependencies.
 */

const GOOGLE_JWKS_URL =
  "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";

let jwksCache = {
  keys: [],
  expiresAt: 0,
};

let customJwksFetcherForTesting = null;

export function _setJwksFetcherForTesting(fetcher) {
  customJwksFetcherForTesting = fetcher;
  jwksCache = { keys: [], expiresAt: 0 };
}

export function _clearJwksCacheForTesting() {
  jwksCache = { keys: [], expiresAt: 0 };
}

/**
 * Base64URL decoder to Uint8Array.
 */
export function base64UrlToUint8Array(str) {
  let base64 = str.replace(/-/g, "+").replace(/_/g, "/");
  while (base64.length % 4 !== 0) {
    base64 += "=";
  }
  const binary = atob(base64);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}

/**
 * Base64URL string to utf-8 JSON object.
 */
export function base64UrlToJson(str) {
  const bytes = base64UrlToUint8Array(str);
  const text = new TextDecoder().decode(bytes);
  return JSON.parse(text);
}

/**
 * Fetch and cache Google's public JWKs for Firebase Auth.
 * Supports forced refresh when Google rotates signing keys (kid cache miss).
 */
async function getGoogleJwks(forceRefresh = false) {
  const now = Date.now();
  if (!forceRefresh && jwksCache.keys.length > 0 && jwksCache.expiresAt > now) {
    return jwksCache.keys;
  }

  if (customJwksFetcherForTesting) {
    const keys = await customJwksFetcherForTesting(forceRefresh);
    const list = Array.isArray(keys) ? keys : [];
    jwksCache = { keys: list, expiresAt: now + 3600000 };
    return list;
  }

  const res = await fetch(GOOGLE_JWKS_URL, {
    cf: forceRefresh
      ? { cacheTtl: 0, cacheEverything: false }
      : { cacheTtl: 3600, cacheEverything: true },
  });
  if (!res.ok) {
    throw new Error(`Failed to fetch Google JWKS: HTTP ${res.status}`);
  }

  const cacheControl = res.headers?.get?.("Cache-Control") || "";
  const maxAgeMatch = cacheControl.match(/max-age=(\d+)/i);
  const maxAgeSec = maxAgeMatch ? Math.min(Math.max(parseInt(maxAgeMatch[1], 10), 60), 86400) : 3600;

  const data = await res.json();
  const keys = Array.isArray(data.keys) ? data.keys : [];
  jwksCache = {
    keys,
    expiresAt: now + maxAgeSec * 1000,
  };
  return keys;
}

/**
 * Verifies a Firebase Auth ID Token using Web Crypto RS256.
 *
 * @param {string} token - The raw Bearer JWT from the Authorization header.
 * @param {string} projectId - Expected Firebase Project ID (e.g. "zivox-430e7").
 * @returns {Promise<{ uid: string, email: string, admin: boolean, claims: Object }>}
 */
export async function verifyFirebaseIdToken(token, projectId) {
  if (!token || typeof token !== "string") {
    throw new Error("Missing or invalid Authorization token.");
  }

  const parts = token.split(".");
  if (parts.length !== 3) {
    throw new Error("Malformed JWT token structure.");
  }

  const [headerB64, payloadB64, signatureB64] = parts;
  let header;
  let payload;
  try {
    header = base64UrlToJson(headerB64);
    payload = base64UrlToJson(payloadB64);
  } catch (parseErr) {
    throw new Error(`Failed to parse JWT JSON: ${parseErr.message}`);
  }

  if (header.alg !== "RS256" || typeof header.kid !== "string" || !header.kid.trim()) {
    throw new Error("Invalid JWT algorithm or missing kid header.");
  }

  // 1. Fetch public keys and find matching kid; force-refresh once on key rotation miss
  let jwks = await getGoogleJwks(false);
  let matchingKey = jwks.find((k) => k && k.kid === header.kid);
  if (!matchingKey) {
    jwks = await getGoogleJwks(true);
    matchingKey = jwks.find((k) => k && k.kid === header.kid);
  }
  if (!matchingKey) {
    throw new Error(`Public key with kid '${header.kid}' not found.`);
  }

  // 2. Import JWK into Web Crypto
  const cryptoKey = await crypto.subtle.importKey(
    "jwk",
    matchingKey,
    {
      name: "RSASSA-PKCS1-v1_5",
      hash: "SHA-256",
    },
    false,
    ["verify"]
  );

  // 3. Verify signature
  const dataBytes = new TextEncoder().encode(`${headerB64}.${payloadB64}`);
  const signatureBytes = base64UrlToUint8Array(signatureB64);

  const isValid = await crypto.subtle.verify(
    "RSASSA-PKCS1-v1_5",
    cryptoKey,
    signatureBytes,
    dataBytes
  );

  if (!isValid) {
    throw new Error("Invalid JWT signature.");
  }

  // 4. Validate standard Firebase ID Token claims
  const nowSec = Math.floor(Date.now() / 1000);
  const expectedIssuer = `https://securetoken.google.com/${projectId}`;

  if (payload.iss !== expectedIssuer) {
    throw new Error(`Invalid issuer. Expected '${expectedIssuer}', got '${payload.iss}'.`);
  }

  if (payload.aud !== projectId) {
    throw new Error(`Invalid audience. Expected '${projectId}', got '${payload.aud}'.`);
  }

  if (!payload.sub || typeof payload.sub !== "string" || payload.sub.trim() === "") {
    throw new Error("Missing or empty subject (uid) in token payload.");
  }

  if (
    typeof payload.user_id === "string" &&
    payload.user_id.trim() !== "" &&
    payload.user_id !== payload.sub
  ) {
    throw new Error("Token user_id does not match subject (uid).");
  }

  if (typeof payload.exp !== "number" || payload.exp <= nowSec) {
    throw new Error(`Token has expired (exp: ${payload.exp}, now: ${nowSec}).`);
  }

  // Clock skew tolerance: 300 seconds (5 minutes)
  if (typeof payload.iat === "number" && payload.iat > nowSec + 300) {
    throw new Error("Token issued in the future (iat check failed).");
  }

  if (typeof payload.auth_time === "number" && payload.auth_time > nowSec + 300) {
    throw new Error("Token auth_time is in the future.");
  }

  const isAdmin = Boolean(payload.admin === true || payload.role === "admin");

  return {
    uid: payload.sub,
    email: payload.email || "",
    email_verified: Boolean(payload.email_verified),
    admin: isAdmin,
    role: payload.role || (isAdmin ? "admin" : "user"),
    claims: payload,
  };
}
