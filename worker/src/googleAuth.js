/**
 * Google OAuth2 Access Token generation for Cloudflare Workers
 * Authenticates against Google Cloud APIs using a Service Account Private Key via Web Crypto.
 * Implements deterministic scope-aware token caching.
 */

const cachedTokensByScope = new Map();
let customTokenFetcherForTesting = null;

export function _setCustomTokenFetcherForTesting(fetcher) {
  customTokenFetcherForTesting = fetcher;
}

export function _clearTokenCacheForTesting() {
  cachedTokensByScope.clear();
}

export function _getTokenCacheMapForTesting() {
  return cachedTokensByScope;
}

/**
 * Normalizes an array of scopes into a deterministic, space-delimited string key.
 */
export function normalizeScopeKey(scopes = []) {
  const defaultScopes = [
    "https://www.googleapis.com/auth/datastore",
    "https://www.googleapis.com/auth/androidpublisher",
    "https://www.googleapis.com/auth/firebase.messaging",
  ];
  const combined = Array.from(
    new Set([...defaultScopes, ...scopes].map((s) => (typeof s === "string" ? s.trim() : "")).filter(Boolean))
  ).sort();
  return combined.join(" ");
}

/**
 * Converts a PEM-formatted PKCS#8 private key string to an ArrayBuffer.
 * Normalizes escaped `\n` sequences commonly introduced when storing JSON keys as secrets.
 */
export function pemToArrayBuffer(pem) {
  if (typeof pem !== "string" || !pem.trim()) {
    throw new Error("GCP_PRIVATE_KEY secret is missing or empty.");
  }

  const normalized = pem
    .trim()
    .replace(/^["']|["']$/g, "")
    .replace(/\\r\\n/g, "\n")
    .replace(/\\n/g, "\n");

  const cleanPem = normalized
    .replace(/-----BEGIN PRIVATE KEY-----/g, "")
    .replace(/-----END PRIVATE KEY-----/g, "")
    .replace(/\s+/g, "");

  if (!cleanPem) {
    throw new Error("GCP_PRIVATE_KEY secret does not contain valid PKCS#8 key data.");
  }

  const binaryString = atob(cleanPem);
  const bytes = new Uint8Array(binaryString.length);
  for (let i = 0; i < binaryString.length; i++) {
    bytes[i] = binaryString.charCodeAt(i);
  }
  return bytes.buffer;
}

/**
 * Base64URL string encoder for Uint8Array or String.
 */
function toBase64Url(input) {
  let bytes;
  if (typeof input === "string") {
    bytes = new TextEncoder().encode(input);
  } else if (input instanceof Uint8Array) {
    bytes = input;
  } else if (input instanceof ArrayBuffer) {
    bytes = new Uint8Array(input);
  } else {
    bytes = new TextEncoder().encode(JSON.stringify(input));
  }

  let binary = "";
  for (let i = 0; i < bytes.byteLength; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary)
    .replace(/\+/g, "-")
    .replace(/\//g, "_")
    .replace(/=+$/g, "");
}

/**
 * Generates an OAuth2 access token for Google Cloud APIs with scope-aware caching.
 *
 * @param {Object} env - Worker environment containing GCP_CLIENT_EMAIL and GCP_PRIVATE_KEY
 * @param {string[]} scopes - Requested Google API scopes
 * @returns {Promise<string>} OAuth2 Bearer Access Token
 */
export async function getGoogleAccessToken(env, scopes = []) {
  const scopeKey = normalizeScopeKey(scopes);

  if (customTokenFetcherForTesting) {
    return await customTokenFetcherForTesting(scopes, scopeKey);
  }

  const nowMs = Date.now();
  const cached = cachedTokensByScope.get(scopeKey);
  if (cached && cached.expiresAt > nowMs + 60000) {
    return cached.token;
  }

  const clientEmail = typeof env?.GCP_CLIENT_EMAIL === "string" ? env.GCP_CLIENT_EMAIL.trim() : "";
  const privateKeyPem = typeof env?.GCP_PRIVATE_KEY === "string" ? env.GCP_PRIVATE_KEY : "";

  if (!clientEmail || !privateKeyPem.trim()) {
    throw new Error(
      "GCP_CLIENT_EMAIL and GCP_PRIVATE_KEY secrets must be configured in Cloudflare Workers."
    );
  }

  const nowSec = Math.floor(nowMs / 1000);
  const expSec = nowSec + 3600;

  const header = { alg: "RS256", typ: "JWT" };
  const claimSet = {
    iss: clientEmail,
    scope: scopeKey,
    aud: "https://oauth2.googleapis.com/token",
    exp: expSec,
    iat: nowSec,
  };

  const headerB64 = toBase64Url(header);
  const claimB64 = toBase64Url(claimSet);
  const unsignedToken = `${headerB64}.${claimB64}`;

  // Import PKCS#8 private key into Web Crypto
  const keyBuffer = pemToArrayBuffer(privateKeyPem);
  const cryptoKey = await crypto.subtle.importKey(
    "pkcs8",
    keyBuffer,
    {
      name: "RSASSA-PKCS1-v1_5",
      hash: "SHA-256",
    },
    false,
    ["sign"]
  );

  const signatureBuffer = await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5",
    cryptoKey,
    new TextEncoder().encode(unsignedToken)
  );

  const signatureB64 = toBase64Url(signatureBuffer);
  const signedJwt = `${unsignedToken}.${signatureB64}`;

  // Exchange signed JWT for OAuth2 access token at Google Token Endpoint
  const tokenRes = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: {
      "Content-Type": "application/x-www-form-urlencoded",
    },
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion: signedJwt,
    }),
  });

  if (!tokenRes.ok) {
    const errText = await tokenRes.text();
    throw new Error(`Google OAuth2 token exchange failed (HTTP ${tokenRes.status}): ${errText}`);
  }

  const tokenData = await tokenRes.json();
  if (!tokenData.access_token) {
    throw new Error("Google OAuth2 response did not contain an access_token.");
  }

  const expiresIn = typeof tokenData.expires_in === "number" ? tokenData.expires_in : 3600;
  const expiresAt = nowMs + (expiresIn - 300) * 1000; // refresh 5 mins before expiry

  cachedTokensByScope.set(scopeKey, {
    token: tokenData.access_token,
    expiresAt,
  });

  return tokenData.access_token;
}
