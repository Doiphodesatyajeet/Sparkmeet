/**
 * Cloud Firestore REST API v1 Driver for Cloudflare Workers
 * Supports atomic transactions, document reads, and writes without Node.js firebase-admin.
 */

import { getGoogleAccessToken } from "./googleAuth.js";

let customFirestoreDriverForTesting = null;

export function _setFirestoreDriverForTesting(driver) {
  customFirestoreDriverForTesting = driver;
}

function getBaseUrl(env) {
  const projectId = env.FIREBASE_PROJECT_ID || "zivox-430e7";
  return `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents`;
}

/**
 * Converts a JS primitive/object to a Firestore typed value object.
 */
export function toFirestoreValue(val) {
  if (val === null || val === undefined) {
    return { nullValue: null };
  }
  if (typeof val === "boolean") {
    return { booleanValue: val };
  }
  if (typeof val === "number") {
    if (Number.isInteger(val)) {
      return { integerValue: String(val) };
    }
    return { doubleValue: val };
  }
  if (typeof val === "string") {
    return { stringValue: val };
  }
  if (Array.isArray(val)) {
    return {
      arrayValue: {
        values: val.map(toFirestoreValue),
      },
    };
  }
  if (typeof val === "object") {
    return {
      mapValue: {
        fields: toFirestoreFields(val),
      },
    };
  }
  return { stringValue: String(val) };
}

/**
 * Converts a JS object to a Firestore fields map.
 */
export function toFirestoreFields(obj) {
  const fields = {};
  for (const [k, v] of Object.entries(obj)) {
    if (v !== undefined) {
      fields[k] = toFirestoreValue(v);
    }
  }
  return fields;
}

/**
 * Converts a Firestore typed value object to a standard JS value.
 */
export function fromFirestoreValue(valObj) {
  if (!valObj || typeof valObj !== "object") return null;
  if ("nullValue" in valObj) return null;
  if ("booleanValue" in valObj) return Boolean(valObj.booleanValue);
  if ("integerValue" in valObj) return parseInt(valObj.integerValue, 10);
  if ("doubleValue" in valObj) return parseFloat(valObj.doubleValue);
  if ("stringValue" in valObj) return valObj.stringValue;
  if ("timestampValue" in valObj) return valObj.timestampValue;
  if ("arrayValue" in valObj) {
    const list = valObj.arrayValue?.values || [];
    return list.map(fromFirestoreValue);
  }
  if ("mapValue" in valObj) {
    return fromFirestoreFields(valObj.mapValue?.fields || {});
  }
  return null;
}

/**
 * Converts a Firestore fields map to a standard JS object.
 */
export function fromFirestoreFields(fieldsObj) {
  const result = {};
  if (!fieldsObj || typeof fieldsObj !== "object") return result;
  for (const [k, v] of Object.entries(fieldsObj)) {
    result[k] = fromFirestoreValue(v);
  }
  return result;
}

function assertSafeDocPath(docPath) {
  if (typeof docPath !== "string" || !docPath.trim()) {
    throw new Error("Invalid Firestore document path.");
  }
  const clean = docPath.replace(/^\/+|\/+$/g, "");
  if (clean.includes("..") || clean.includes("//") || clean.includes("?") || clean.includes("#")) {
    throw new Error("Unsafe Firestore document path.");
  }
  return clean;
}

async function buildFirestoreHttpError(prefix, res) {
  let firestoreStatus = "";
  let detailMsg = "";
  try {
    const errJson = await res.json();
    if (errJson?.error) {
      if (typeof errJson.error.status === "string") {
        firestoreStatus = errJson.error.status;
      }
      if (typeof errJson.error.message === "string") {
        detailMsg = errJson.error.message;
      }
    }
  } catch {
    // Ignore non-JSON error responses
  }
  const suffix = firestoreStatus ? ` ${firestoreStatus}` : "";
  const err = new Error(`${prefix} (HTTP ${res.status}${suffix})`);
  err.statusCode = res.status;
  if (firestoreStatus) err.firestoreStatus = firestoreStatus;
  if (detailMsg) err.firestoreMessage = detailMsg;
  return err;
}

/**
 * Fetch a single document by its path (e.g. "users/alice").
 */
export async function getDocument(env, docPath, transactionId = null) {
  const safePath = assertSafeDocPath(docPath);
  if (customFirestoreDriverForTesting) {
    return await customFirestoreDriverForTesting.getDocument(safePath, transactionId);
  }

  const token = await getGoogleAccessToken(env, ["https://www.googleapis.com/auth/datastore"]);
  let url = `${getBaseUrl(env)}/${safePath}`;
  if (transactionId) {
    url += `?transaction=${encodeURIComponent(transactionId)}`;
  }

  const res = await fetch(url, {
    method: "GET",
    headers: {
      Authorization: `Bearer ${token}`,
      Accept: "application/json",
    },
  });

  if (res.status === 404) {
    return null;
  }
  if (!res.ok) {
    throw await buildFirestoreHttpError("Firestore getDocument failed", res);
  }

  const doc = await res.json();
  return {
    name: doc.name,
    data: fromFirestoreFields(doc.fields || {}),
    createTime: doc.createTime,
    updateTime: doc.updateTime,
  };
}

/**
 * Begins an atomic Firestore read-write transaction and returns the transaction ID.
 */
export async function beginTransaction(env) {
  if (customFirestoreDriverForTesting) {
    return await customFirestoreDriverForTesting.beginTransaction();
  }

  const token = await getGoogleAccessToken(env, ["https://www.googleapis.com/auth/datastore"]);
  const res = await fetch(`${getBaseUrl(env)}:beginTransaction`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${token}`,
      "Content-Type": "application/json",
    },
    body: JSON.stringify({
      options: {
        readWrite: {},
      },
    }),
  });

  if (!res.ok) {
    throw await buildFirestoreHttpError("Firestore beginTransaction failed", res);
  }

  const data = await res.json();
  if (!data.transaction) {
    throw new Error("Firestore beginTransaction returned an empty transaction handle.");
  }
  return data.transaction;
}

/**
 * Commits a set of writes within an optional transaction.
 */
export async function commitWrites(env, writes, transactionId = null) {
  if (customFirestoreDriverForTesting) {
    return await customFirestoreDriverForTesting.commitWrites(writes, transactionId);
  }

  const token = await getGoogleAccessToken(env, ["https://www.googleapis.com/auth/datastore"]);
  const payload = { writes };
  if (transactionId) {
    payload.transaction = transactionId;
  }

  const res = await fetch(`${getBaseUrl(env)}:commit`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${token}`,
      "Content-Type": "application/json",
    },
    body: JSON.stringify(payload),
  });

  if (!res.ok) {
    throw await buildFirestoreHttpError("Firestore commit failed", res);
  }

  return await res.json();
}

/**
 * Builds a write object for updating/setting a document.
 */
export function buildSetWrite(env, docPath, data, merge = true) {
  const safePath = assertSafeDocPath(docPath);
  const projectId = env.FIREBASE_PROJECT_ID || "zivox-430e7";
  const fullName = `projects/${projectId}/databases/(default)/documents/${safePath}`;

  const write = {
    update: {
      name: fullName,
      fields: toFirestoreFields(data),
    },
  };

  if (merge) {
    write.updateMask = {
      fieldPaths: Object.keys(data),
    };
  }

  return write;
}

/**
 * Builds a write object for deleting a document.
 */
export function buildDeleteWrite(env, docPath) {
  const safePath = assertSafeDocPath(docPath);
  const projectId = env.FIREBASE_PROJECT_ID || "zivox-430e7";
  const fullName = `projects/${projectId}/databases/(default)/documents/${safePath}`;
  return {
    delete: fullName,
  };
}

/**
 * Helper to dispatch an FCM message via HTTP v1 API.
 */
export async function sendFcmNotification(env, { token, title, body, data = {} }) {
  if (!token || typeof token !== "string" || token.trim() === "") return false;
  if (customFirestoreDriverForTesting?.sendFcmNotification) {
    return await customFirestoreDriverForTesting.sendFcmNotification({ token, title, body, data });
  }

  const accessToken = await getGoogleAccessToken(env);
  const projectId = env.FIREBASE_PROJECT_ID || "zivox-430e7";
  const url = `https://fcm.googleapis.com/v1/projects/${projectId}/messages:send`;

  const payload = {
    message: {
      token: token.trim(),
      notification: {
        title,
        body,
      },
      data: {
        ...data,
        click_action: "FLUTTER_NOTIFICATION_CLICK",
      },
    },
  };

  try {
    const res = await fetch(url, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${accessToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify(payload),
    });
    return res.ok;
  } catch (_e) {
    return false;
  }
}
