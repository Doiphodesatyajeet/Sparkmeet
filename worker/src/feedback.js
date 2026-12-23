/**
 * In-App User Feedback & Child Safety Reporting Handler for Cloudflare Workers
 * Enforces Firebase Auth identity, strict server-side validation, server timestamps,
 * distributed rate limiting, and atomic duplicate submission prevention.
 */

import {
  getDocument,
  beginTransaction,
  commitWrites,
  buildSetWrite,
} from "./firestore.js";
import { enforceDistributedRateLimit } from "./rateLimiter.js";

export const ALLOWED_FEEDBACK_CATEGORIES = [
  "CHILD_SAFETY",
  "SAFETY_CONCERN",
  "BUG_REPORT",
  "ACCOUNT_ISSUE",
  "FEATURE_REQUEST",
  "GENERAL_FEEDBACK",
];

export const MIN_FEEDBACK_MESSAGE_LENGTH = 5;
export const MAX_FEEDBACK_MESSAGE_LENGTH = 2000;
export const DUPLICATE_SUBMISSION_WINDOW_MS = 60_000;
const MAX_FEEDBACK_TX_ATTEMPTS = 3;

const activeUserFeedbackLocks = new Map();

async function withUserFeedbackLock(uid, fn) {
  const previous = activeUserFeedbackLocks.get(uid) || Promise.resolve();
  let releaseCurrent;
  const current = new Promise((resolve) => {
    releaseCurrent = resolve;
  });
  const chained = previous.then(() => current);
  activeUserFeedbackLocks.set(uid, chained);
  try {
    await previous;
    return await fn();
  } finally {
    releaseCurrent();
    if (activeUserFeedbackLocks.get(uid) === chained) {
      activeUserFeedbackLocks.delete(uid);
    }
  }
}

function createFeedbackError(message, statusCode = 400, code = "INVALID_FEEDBACK_REQUEST") {
  const err = new Error(message);
  err.statusCode = statusCode;
  err.code = code;
  return err;
}

function isRetryableTransactionConflict(err) {
  if (!err || typeof err !== "object") return false;
  if (err.statusCode === 409) return true;
  if (typeof err.firestoreStatus === "string" && err.firestoreStatus.toUpperCase() === "ABORTED") {
    return true;
  }
  if (typeof err.code === "string" && err.code.toUpperCase() === "ABORTED") {
    return true;
  }
  const msg = typeof err.message === "string" ? err.message : "";
  return /\bHTTP\s*409\b|\bABORTED\b/i.test(msg);
}

async function sha256Hex(value) {
  const bytes = new TextEncoder().encode(String(value));
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

function sanitizeClientSubmissionId(raw) {
  if (raw === undefined || raw === null || raw === "") {
    return "";
  }
  if (typeof raw !== "string") {
    throw createFeedbackError("Invalid clientSubmissionId format.", 400, "INVALID_SUBMISSION_ID");
  }
  const clean = raw.trim();
  if (!clean) return "";
  if (!/^[a-zA-Z0-9_-]{8,64}$/.test(clean)) {
    throw createFeedbackError(
      "clientSubmissionId must be 8-64 alphanumeric, dash, or underscore characters.",
      400,
      "INVALID_SUBMISSION_ID"
    );
  }
  return clean;
}

function validateAndSanitizeFeedbackPayload(body) {
  if (!body || typeof body !== "object" || Array.isArray(body)) {
    throw createFeedbackError("Valid JSON object body is required.", 400, "INVALID_REQUEST_BODY");
  }

  const rawCategory = typeof body.category === "string" ? body.category.trim().toUpperCase() : "";
  if (!rawCategory || !ALLOWED_FEEDBACK_CATEGORIES.includes(rawCategory)) {
    throw createFeedbackError(
      `Invalid feedback category. Allowed: ${ALLOWED_FEEDBACK_CATEGORIES.join(", ")}`,
      400,
      "INVALID_FEEDBACK_CATEGORY"
    );
  }

  if (typeof body.message !== "string") {
    throw createFeedbackError("Feedback message is required.", 400, "EMPTY_FEEDBACK_MESSAGE");
  }
  const cleanMessage = body.message.trim();
  if (!cleanMessage) {
    throw createFeedbackError("Feedback message cannot be empty.", 400, "EMPTY_FEEDBACK_MESSAGE");
  }
  if (cleanMessage.length < MIN_FEEDBACK_MESSAGE_LENGTH) {
    throw createFeedbackError(
      `Feedback message must be at least ${MIN_FEEDBACK_MESSAGE_LENGTH} characters.`,
      400,
      "FEEDBACK_MESSAGE_TOO_SHORT"
    );
  }
  if (cleanMessage.length > MAX_FEEDBACK_MESSAGE_LENGTH) {
    throw createFeedbackError(
      `Feedback message cannot exceed ${MAX_FEEDBACK_MESSAGE_LENGTH} characters.`,
      400,
      "FEEDBACK_MESSAGE_TOO_LONG"
    );
  }

  const appVersionName =
    typeof body.appVersionName === "string"
      ? body.appVersionName.trim().slice(0, 64)
      : "";

  const parsedVersionCode = Number(body.appVersionCode);
  const appVersionCode =
    Number.isInteger(parsedVersionCode) && parsedVersionCode >= 0 && parsedVersionCode <= 1_000_000_000
      ? parsedVersionCode
      : 0;

  const clientSubmissionId = sanitizeClientSubmissionId(body.clientSubmissionId);

  return {
    category: rawCategory,
    message: cleanMessage,
    appVersionName,
    appVersionCode,
    clientSubmissionId,
  };
}

async function executeSubmitFeedbackTransactionAttempt(env, callerUid, input) {
  const now = Date.now();
  const messageHash = await sha256Hex(`${input.category}:${input.message}`);
  const idempotencyLockPath = input.clientSubmissionId
    ? `system_locks/feedback_${callerUid}_${input.clientSubmissionId}`
    : "";
  const recentLockPath = `system_locks/feedback_recent_${callerUid}`;

  const tx = await beginTransaction(env);

  const [callerUserDoc, idempotencyLockDoc, recentLockDoc] = await Promise.all([
    getDocument(env, `users/${callerUid}`, tx),
    idempotencyLockPath ? getDocument(env, idempotencyLockPath, tx) : Promise.resolve(null),
    getDocument(env, recentLockPath, tx),
  ]);

  if (!callerUserDoc?.data) {
    throw createFeedbackError("User profile not found.", 404, "USER_NOT_FOUND");
  }
  if (callerUserDoc.data.isBanned || callerUserDoc.data.isSuspended) {
    throw createFeedbackError(
      "Account is banned or suspended.",
      403,
      "ACCOUNT_RESTRICTED"
    );
  }

  // 1. Idempotency key deduplication (prevents double-tap or retry creating duplicates)
  if (idempotencyLockDoc?.data?.feedbackId) {
    return {
      success: true,
      duplicate: true,
      feedbackId: idempotencyLockDoc.data.feedbackId,
      category: idempotencyLockDoc.data.category || input.category,
      status: "OPEN",
      submittedAt: Number(idempotencyLockDoc.data.submittedAt || now),
    };
  }

  // 2. Content+category rapid repeat deduplication window (prevents accidental double submit across retries)
  if (
    recentLockDoc?.data?.feedbackId &&
    recentLockDoc.data.messageHash === messageHash &&
    now - Number(recentLockDoc.data.submittedAt || 0) < DUPLICATE_SUBMISSION_WINDOW_MS
  ) {
    return {
      success: true,
      duplicate: true,
      feedbackId: recentLockDoc.data.feedbackId,
      category: recentLockDoc.data.category || input.category,
      status: "OPEN",
      submittedAt: Number(recentLockDoc.data.submittedAt || now),
    };
  }

  const feedbackId = `fb_${now}_${Math.random().toString(36).slice(2, 10)}`;

  const writes = [
    buildSetWrite(
      env,
      `feedback/${feedbackId}`,
      {
        feedbackId,
        userId: callerUid, // Derived strictly from verified Firebase Auth ID token
        category: input.category,
        message: input.message,
        appVersionName: input.appVersionName,
        appVersionCode: input.appVersionCode,
        platform: "android",
        status: "OPEN",
        isResolved: false,
        source: "in_app_feedback",
        createdAt: now,
        updatedAt: now,
      },
      false
    ),
    buildSetWrite(
      env,
      recentLockPath,
      {
        userId: callerUid,
        feedbackId,
        category: input.category,
        messageHash,
        submittedAt: now,
      },
      false
    ),
  ];

  if (idempotencyLockPath) {
    writes.push(
      buildSetWrite(
        env,
        idempotencyLockPath,
        {
          userId: callerUid,
          feedbackId,
          category: input.category,
          submittedAt: now,
        },
        false
      )
    );
  }

  await commitWrites(env, writes, tx);

  return {
    success: true,
    duplicate: false,
    feedbackId,
    category: input.category,
    status: "OPEN",
    submittedAt: now,
  };
}

export async function handleSubmitFeedback(env, authUser, body) {
  const callerUid = typeof authUser?.uid === "string" ? authUser.uid.trim() : "";
  if (!callerUid) {
    throw createFeedbackError("Authentication required.", 401, "UNAUTHENTICATED");
  }

  await enforceDistributedRateLimit(env, "feedback", callerUid, 5, 60000);

  const sanitized = validateAndSanitizeFeedbackPayload(body);

  return await withUserFeedbackLock(callerUid, async () => {
    let lastConflictErr = null;
    for (let attempt = 1; attempt <= MAX_FEEDBACK_TX_ATTEMPTS; attempt++) {
      try {
        return await executeSubmitFeedbackTransactionAttempt(env, callerUid, sanitized);
      } catch (err) {
        if (isRetryableTransactionConflict(err) && attempt < MAX_FEEDBACK_TX_ATTEMPTS) {
          lastConflictErr = err;
          await new Promise((resolve) => setTimeout(resolve, 15 * attempt));
          continue;
        }
        throw err;
      }
    }
    throw (
      lastConflictErr ||
      createFeedbackError(
        "Feedback submission failed due to concurrent update.",
        409,
        "TRANSACTION_CONFLICT"
      )
    );
  });
}
