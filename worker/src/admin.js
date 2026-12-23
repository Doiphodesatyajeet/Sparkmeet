/**
 * Admin Moderation & Management Handler for Cloudflare Workers
 * Requires verified admin claim and creates immutable audit logs.
 */

import {
  getDocument,
  beginTransaction,
  commitWrites,
  buildSetWrite,
} from "./firestore.js";
import { getGoogleAccessToken } from "./googleAuth.js";

export const PRIMARY_ADMIN_EMAIL = "doiphodesatyajeet1@gmail.com";

export const ALLOWED_REPORT_ACTIONS = [
  "DISMISSED",
  "WARNED",
  "CONTENT_REMOVED",
  "SUSPENDED",
  "BANNED",
  "RESOLVED",
];

export const ALLOWED_FEEDBACK_ACTIONS = [
  "ACKNOWLEDGED",
  "IN_REVIEW",
  "RESOLVED",
  "DISMISSED",
  "ESCALATED",
];

export const ALLOWED_VERIFICATION_STATUSES = [
  "approved",
  "rejected",
  "needs_resubmission",
  "suspended",
  "banned",
  "pending",
  "not_submitted",
];

export const ALLOWED_STATUS_TRANSITIONS = {
  not_submitted: ["pending", "approved", "rejected"],
  pending: ["approved", "rejected", "needs_resubmission"],
  needs_resubmission: ["pending", "approved", "rejected"],
  approved: ["suspended", "banned", "needs_resubmission"],
  rejected: ["pending", "needs_resubmission", "approved"],
  suspended: ["approved", "banned"],
  banned: ["suspended", "approved"],
};

export function isLeapYear(year) {
  return (year % 4 === 0 && year % 100 !== 0) || year % 400 === 0;
}

export function isValidCalendarDate(year, month, day) {
  if (!Number.isInteger(year) || !Number.isInteger(month) || !Number.isInteger(day)) {
    return false;
  }
  if (year < 1900 || year > 2100) return false;
  if (month < 1 || month > 12) return false;
  const daysInMonths = [
    31,
    isLeapYear(year) ? 29 : 28,
    31,
    30,
    31,
    30,
    31,
    31,
    30,
    31,
    30,
    31,
  ];
  const maxDay = daysInMonths[month - 1];
  return day >= 1 && day <= maxDay;
}

export function calculateAgeFromDob(dobValue, nowDate = new Date()) {
  if (dobValue === null || dobValue === undefined || dobValue === "") {
    return { valid: false, age: 0, isAdult: false };
  }

  let year;
  let month;
  let day;

  if (typeof dobValue === "number" && Number.isFinite(dobValue)) {
    const d = new Date(dobValue);
    if (Number.isNaN(d.getTime())) return { valid: false, age: 0, isAdult: false };
    year = d.getUTCFullYear();
    month = d.getUTCMonth() + 1;
    day = d.getUTCDate();
    if (!isValidCalendarDate(year, month, day)) {
      return { valid: false, age: 0, isAdult: false };
    }
  } else if (typeof dobValue === "string") {
    const trimmed = dobValue.trim();
    const match = /^(\d{4})-(0[1-9]|1[0-2])-(0[1-9]|[12]\d|3[01])$/.exec(trimmed);
    if (!match) {
      return { valid: false, age: 0, isAdult: false };
    }
    year = Number.parseInt(match[1], 10);
    month = Number.parseInt(match[2], 10);
    day = Number.parseInt(match[3], 10);
    if (!isValidCalendarDate(year, month, day)) {
      return { valid: false, age: 0, isAdult: false };
    }
  } else {
    return { valid: false, age: 0, isAdult: false };
  }

  const curYear = nowDate.getUTCFullYear();
  const curMonth = nowDate.getUTCMonth() + 1;
  const curDay = nowDate.getUTCDate();

  let age = curYear - year;
  if (curMonth < month || (curMonth === month && curDay < day)) {
    age -= 1;
  }

  const valid = age >= 0 && age <= 120;
  return {
    valid,
    age,
    isAdult: valid && age >= 18,
  };
}

let customIdentityToolkitFetcherForTesting = null;

export function _setCustomIdentityToolkitFetcherForTesting(fetcher) {
  customIdentityToolkitFetcherForTesting = fetcher;
}

/**
 * One-Time Secure Bootstrap Endpoint:
 * Grants admin role ONLY to PRIMARY_ADMIN_EMAIL after verifying email on server.
 * Uses an atomic server-side lock in Firestore (system_locks/admin_bootstrap)
 * to ensure bootstrap cannot be repeated or abused by any other account.
 */
export async function handleAdminBootstrap(env, authUser, _body) {
  if (!authUser || !authUser.uid) {
    throw new Error("Unauthenticated: Please sign in before requesting admin bootstrap.");
  }

  const callerEmail = (authUser.email || "").toLowerCase().trim();
  if (callerEmail !== PRIMARY_ADMIN_EMAIL.toLowerCase()) {
    throw new Error("Permission denied: This account is not authorized as the primary administrator.");
  }

  const isEmailVerified =
    authUser.email_verified === true || authUser.claims?.email_verified === true;
  if (!isEmailVerified) {
    throw new Error("Admin email must be verified before granting administrator privileges.");
  }

  const callerUid = authUser.uid;
  const now = Date.now();
  const tx = await beginTransaction(env);

  const lockDoc = await getDocument(env, "system_locks/admin_bootstrap", tx);
  if (lockDoc?.data?.adminUid && lockDoc.data.adminUid !== callerUid) {
    throw new Error("Primary admin bootstrap is permanently locked to the registered administrator.");
  }

  if (!customIdentityToolkitFetcherForTesting && (!env.GCP_CLIENT_EMAIL || !env.GCP_PRIVATE_KEY)) {
    throw new Error(
      "GCP Service Account credentials (GCP_CLIENT_EMAIL and GCP_PRIVATE_KEY) must be configured in Cloudflare Workers to grant admin custom claims."
    );
  }

  const projectId = env.FIREBASE_PROJECT_ID || "zivox-430e7";
  const identityToolkitUrl = `https://identitytoolkit.googleapis.com/v1/projects/${projectId}/accounts:update`;

  const accessToken = await getGoogleAccessToken(env, [
    "https://www.googleapis.com/auth/identitytoolkit",
  ]);

  const requestPayload = {
    localId: callerUid,
    customAttributes: JSON.stringify({ admin: true, role: "admin" }),
  };

  let res;
  if (customIdentityToolkitFetcherForTesting) {
    res = await customIdentityToolkitFetcherForTesting({
      url: identityToolkitUrl,
      accessToken,
      payload: requestPayload,
      projectId,
    });
  } else {
    try {
      res = await fetch(identityToolkitUrl, {
        method: "POST",
        headers: {
          Authorization: `Bearer ${accessToken}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify(requestPayload),
      });
    } catch (netErr) {
      throw new Error(`Identity Toolkit network connection failed: ${netErr.message}`);
    }
  }

  if (!res || !res.ok) {
    const status = res?.status || 500;
    let safeMessage = `HTTP ${status}`;
    try {
      if (typeof res?.json === "function") {
        const errJson = await res.json();
        if (errJson?.error?.message) {
          safeMessage = `${safeMessage}: ${errJson.error.message}`;
        }
      } else if (typeof res?.text === "function") {
        const text = await res.text();
        if (text) {
          safeMessage = `${safeMessage}: ${text.slice(0, 200)}`;
        }
      }
    } catch (_parseErr) {
      // Safe fallback
    }
    throw new Error(`Identity Toolkit accounts:update failed (${safeMessage})`);
  }

  const writes = [
    buildSetWrite(
      env,
      "system_locks/admin_bootstrap",
      {
        bootstrapped: true,
        adminUid: callerUid,
        adminEmail: PRIMARY_ADMIN_EMAIL,
        bootstrappedAt: now,
      },
      true
    ),
    buildSetWrite(
      env,
      `users/${callerUid}`,
      {
        role: "admin",
        isAdmin: true,
        updatedAt: now,
      },
      true
    ),
  ];

  const logId = `log_${now}_${Math.random().toString(36).slice(2, 9)}`;
  writes.push(
    buildSetWrite(env, `admin_logs/${logId}`, {
      logId,
      adminId: callerUid,
      adminUid: callerUid,
      action: "BOOTSTRAP_PRIMARY_ADMIN",
      targetUserId: callerUid,
      details: `Primary admin claims granted to ${PRIMARY_ADMIN_EMAIL} with server-side atomic lock.`,
      timestamp: now,
    })
  );

  await commitWrites(env, writes, tx);

  return {
    success: true,
    message: "Primary admin custom claims granted and locked successfully.",
    uid: callerUid,
    customClaimsSet: true,
  };
}

/**
 * Resolve User Report Endpoint
 * Requires admin claim, validates action, updates report status & moderates target user.
 */
export async function handleResolveReport(env, authUser, body) {
  if (!authUser.admin && authUser.role !== "admin") {
    throw new Error("Unauthorized: Admin claim required.");
  }

  const reportId = typeof body?.reportId === "string" ? body.reportId.trim() : "";
  if (!reportId) {
    throw new Error("Valid reportId is required.");
  }

  const rawAction = typeof body?.action === "string" ? body.action.trim().toUpperCase() : "DISMISSED";
  if (!ALLOWED_REPORT_ACTIONS.includes(rawAction)) {
    throw new Error(`Action '${rawAction}' is not allowed. Allowed: ${ALLOWED_REPORT_ACTIONS.join(", ")}`);
  }

  const notes = typeof body?.notes === "string" ? body.notes.trim() : "";
  const now = Date.now();
  const tx = await beginTransaction(env);

  const reportDoc = await getDocument(env, `reports/${reportId}`, tx);
  if (!reportDoc?.data) {
    throw new Error("Report not found.");
  }

  const reportData = reportDoc.data;
  if (reportData.isResolved === true || reportData.status === "RESOLVED") {
    throw new Error("Report has already been resolved.");
  }

  const reportedUserId = reportData.reportedUserId || reportData.reportedUid || "";
  const writes = [
    buildSetWrite(
      env,
      `reports/${reportId}`,
      {
        isResolved: true,
        status: "RESOLVED",
        resolvedBy: authUser.uid,
        resolutionAction: rawAction,
        resolutionNotes: notes,
        resolvedAt: now,
      },
      true
    ),
  ];

  if (reportedUserId && reportedUserId !== authUser.uid && (rawAction === "SUSPENDED" || rawAction === "BANNED")) {
    writes.push(
      buildSetWrite(
        env,
        `users/${reportedUserId}`,
        {
          verificationStatus: rawAction === "BANNED" ? "banned" : "suspended",
          isVerified: false,
          isSuspended: rawAction === "SUSPENDED",
          isBanned: rawAction === "BANNED",
          verificationReviewedBy: authUser.uid,
          verificationReviewedAt: now,
          verificationReviewReason: notes || `Report ${reportId}: ${rawAction}`,
          updatedAt: now,
        },
        true
      )
    );
  }

  const logId = `log_${now}_${Math.random().toString(36).slice(2, 9)}`;
  writes.push(
    buildSetWrite(env, `admin_logs/${logId}`, {
      logId,
      adminId: authUser.uid,
      adminUid: authUser.uid,
      action: `REPORT_ACTION_${rawAction}`,
      targetUserId: reportedUserId,
      details: `Report ${reportId} resolved with action ${rawAction}. Notes: ${notes}`,
      timestamp: now,
    })
  );

  await commitWrites(env, writes, tx);

  return {
    success: true,
    reportId,
    action: rawAction,
    resolvedBy: authUser.uid,
  };
}

/**
 * Review Verification Status Endpoint
 * Requires admin claim, enforces adult DOB if approved, and records audit logs.
 */
export async function handleReviewVerificationStatus(env, authUser, body) {
  if (!authUser.admin && authUser.role !== "admin") {
    throw new Error("Unauthorized: Admin claim required.");
  }

  const targetUserId = typeof body?.targetUserId === "string" ? body.targetUserId.trim() : "";
  if (!targetUserId) {
    throw new Error("Valid targetUserId is required.");
  }

  if (targetUserId === authUser.uid) {
    throw new Error("Admins cannot review, modify, or suspend their own account status.");
  }

  const rawStatus = typeof body?.newStatus === "string" ? body.newStatus.trim().toLowerCase() : "";
  if (!ALLOWED_VERIFICATION_STATUSES.includes(rawStatus)) {
    throw new Error(
      `Invalid status '${rawStatus}'. Allowed: ${ALLOWED_VERIFICATION_STATUSES.join(", ")}`
    );
  }

  const reason = typeof body?.reason === "string" ? body.reason.trim() : "";
  const now = Date.now();
  const isApproved = rawStatus === "approved";
  const tx = await beginTransaction(env);

  const targetDoc = await getDocument(env, `users/${targetUserId}`, tx);
  if (!targetDoc?.data) {
    throw new Error(`User document for ${targetUserId} not found.`);
  }

  const currentStatus = (targetDoc.data.verificationStatus || "not_submitted").toLowerCase();
  const validTargets = ALLOWED_STATUS_TRANSITIONS[currentStatus] || ALLOWED_VERIFICATION_STATUSES;
  if (!validTargets.includes(rawStatus)) {
    throw new Error(`Invalid status transition from '${currentStatus}' to '${rawStatus}'.`);
  }

  let verifiedBackendAge = null;
  if (isApproved) {
    const privDoc = await getDocument(env, `users/${targetUserId}/private/details`, tx);
    if (!privDoc?.data) {
      throw new Error(
        "Cannot approve user: canonical private DOB record (/users/{uid}/private/details) is missing."
      );
    }

    const rawDob = privDoc.data.birthDate || privDoc.data.birthday || privDoc.data.dateOfBirth;
    if (!rawDob) {
      throw new Error("Cannot approve user: birthDate is missing from private details.");
    }

    const ageResult = calculateAgeFromDob(rawDob, new Date(now));
    if (!ageResult.valid || !ageResult.isAdult) {
      throw new Error(
        "Cannot approve user: private DOB indicates user is under 18 or invalid calendar date."
      );
    }
    verifiedBackendAge = ageResult.age;
  }

  const writes = [];
  const updatePayload = {
    verificationStatus: rawStatus,
    isVerified: isApproved,
    verificationReviewedBy: authUser.uid,
    verificationReviewedAt: now,
    verificationReviewReason: reason,
    updatedAt: now,
  };

  if (verifiedBackendAge !== null) {
    updatePayload.age = verifiedBackendAge;
  }

  if (rawStatus === "banned") {
    updatePayload.isBanned = true;
  } else if (rawStatus === "suspended") {
    updatePayload.isSuspended = true;
  } else if (isApproved) {
    updatePayload.isBanned = false;
    updatePayload.isSuspended = false;
  }

  writes.push(buildSetWrite(env, `users/${targetUserId}`, updatePayload, true));

  const pvDoc = await getDocument(env, `photo_verifications/${targetUserId}`, tx);
  if (pvDoc?.data) {
    writes.push(
      buildSetWrite(
        env,
        `photo_verifications/${targetUserId}`,
        {
          status:
            rawStatus === "approved"
              ? "Approved"
              : rawStatus === "rejected"
              ? "Rejected"
              : "Needs Resubmission",
          reviewedBy: authUser.uid,
          reviewedAt: now,
          reason,
        },
        true
      )
    );
  }

  const logId = `log_${now}_${Math.random().toString(36).slice(2, 9)}`;
  writes.push(
    buildSetWrite(env, `admin_logs/${logId}`, {
      logId,
      adminId: authUser.uid,
      adminUid: authUser.uid,
      action: `VERIFICATION_${rawStatus.toUpperCase()}`,
      targetUserId,
      previousStatus: currentStatus,
      newStatus: rawStatus,
      details: reason || `Verification transitioned from ${currentStatus} to ${rawStatus}`,
      timestamp: now,
    })
  );

  await commitWrites(env, writes, tx);

  return {
    success: true,
    targetUserId,
    status: rawStatus,
    reviewedBy: authUser.uid,
  };
}

/**
 * Existing Admin Moderation Action handler
 */
export async function handleAdminModerationAction(env, authUser, body) {
  if (!authUser.admin && authUser.role !== "admin") {
    throw new Error("Unauthorized: Admin claim required.");
  }

  const action = typeof body?.action === "string" ? body.action.trim().toUpperCase() : "";
  const targetUserId = typeof body?.targetUserId === "string" ? body.targetUserId.trim() : "";
  const reason = typeof body?.reason === "string" ? body.reason.trim() : "";

  if (!targetUserId) {
    throw new Error("targetUserId is required.");
  }

  const tx = await beginTransaction(env);

  const targetDoc = await getDocument(env, `users/${targetUserId}`, tx);
  if (!targetDoc?.data) {
    throw new Error(`Target user '${targetUserId}' not found.`);
  }

  const now = Date.now();
  const writes = [];
  let actionDetails = reason;

  switch (action) {
    case "BAN": {
      writes.push(
        buildSetWrite(env, `users/${targetUserId}`, {
          isBanned: true,
          banReason: reason || "Terms violation",
          bannedAt: now,
          updatedAt: now,
        }, true)
      );
      break;
    }
    case "UNBAN": {
      writes.push(
        buildSetWrite(env, `users/${targetUserId}`, {
          isBanned: false,
          banReason: null,
          unbannedAt: now,
          updatedAt: now,
        }, true)
      );
      break;
    }
    case "SUSPEND": {
      const days = typeof body?.days === "number" && body.days > 0 ? body.days : 7;
      const suspendUntil = now + days * 24 * 3600 * 1000;
      writes.push(
        buildSetWrite(env, `users/${targetUserId}`, {
          isSuspended: true,
          suspendedUntil: suspendUntil,
          updatedAt: now,
        }, true)
      );
      actionDetails = `Suspended for ${days} days. Reason: ${reason}`;
      break;
    }
    case "VERIFY": {
      const privateDoc = await getDocument(env, `users/${targetUserId}/private/details`, tx);
      const dob = privateDoc?.data?.birthDate || privateDoc?.data?.birthday || privateDoc?.data?.dateOfBirth;
      if (!dob || typeof dob !== "string") {
        throw new Error("User private DOB record is missing. Cannot verify age.");
      }

      const ageResult = calculateAgeFromDob(dob, new Date(now));
      if (!ageResult.valid || !ageResult.isAdult) {
        throw new Error("Cannot verify user: private DOB indicates user is under 18 or invalid calendar date.");
      }

      writes.push(
        buildSetWrite(env, `users/${targetUserId}`, {
          isVerified: true,
          verificationStatus: "approved",
          age: ageResult.age,
          verifiedAt: now,
          updatedAt: now,
        }, true)
      );
      break;
    }
    case "RESET_PHOTO": {
      writes.push(
        buildSetWrite(env, `users/${targetUserId}`, {
          profilePhoto: "",
          photos: [],
          updatedAt: now,
        }, true)
      );
      break;
    }
    case "RESET_BIO": {
      writes.push(
        buildSetWrite(env, `users/${targetUserId}`, {
          bio: "",
          aboutMe: "",
          updatedAt: now,
        }, true)
      );
      break;
    }
    case "TOGGLE_BLUR": {
      const currentBlur = Boolean(targetDoc.data.isPhotoBlurred);
      writes.push(
        buildSetWrite(env, `users/${targetUserId}`, {
          isPhotoBlurred: !currentBlur,
          photoModerationStatus: !currentBlur ? "blurred" : "approved",
          updatedAt: now,
        }, true)
      );
      actionDetails = !currentBlur ? "Blurred photo" : "Unblurred photo";
      break;
    }
    default:
      throw new Error(`Unsupported admin action '${action}'.`);
  }

  const logId = `log_${now}_${Math.random().toString(36).slice(2, 9)}`;
  writes.push(
    buildSetWrite(env, `admin_logs/${logId}`, {
      logId,
      adminUid: authUser.uid,
      adminEmail: authUser.email,
      action,
      targetUserId,
      details: actionDetails,
      timestamp: now,
    })
  );

  await commitWrites(env, writes, tx);

  return {
    success: true,
    action,
    targetUserId,
  };
}

/**
 * Admin Review / Resolve In-App Feedback Endpoint
 * Requires verified admin claim; creates audit log in admin_logs.
 */
export async function handleResolveFeedback(env, authUser, body) {
  if (!authUser?.admin && authUser?.role !== "admin") {
    const err = new Error("Unauthorized: Admin claim required.");
    err.statusCode = 403;
    err.code = "UNAUTHORIZED_ADMIN";
    throw err;
  }

  const feedbackId = typeof body?.feedbackId === "string" ? body.feedbackId.trim() : "";
  if (!feedbackId || !/^[a-zA-Z0-9_-]{3,128}$/.test(feedbackId)) {
    const err = new Error("Valid feedbackId is required.");
    err.statusCode = 400;
    err.code = "INVALID_FEEDBACK_ID";
    throw err;
  }

  const rawAction = typeof body?.action === "string" ? body.action.trim().toUpperCase() : "RESOLVED";
  if (!ALLOWED_FEEDBACK_ACTIONS.includes(rawAction)) {
    const err = new Error(
      `Action '${rawAction}' is not allowed. Allowed: ${ALLOWED_FEEDBACK_ACTIONS.join(", ")}`
    );
    err.statusCode = 400;
    err.code = "INVALID_FEEDBACK_ACTION";
    throw err;
  }

  const notes = typeof body?.notes === "string" ? body.notes.trim().slice(0, 1000) : "";
  const now = Date.now();
  const tx = await beginTransaction(env);

  const feedbackDoc = await getDocument(env, `feedback/${feedbackId}`, tx);
  if (!feedbackDoc?.data) {
    const err = new Error("Feedback record not found.");
    err.statusCode = 404;
    err.code = "FEEDBACK_NOT_FOUND";
    throw err;
  }

  const isResolved = rawAction === "RESOLVED" || rawAction === "DISMISSED";
  const nextStatus = rawAction;

  const logId = `log_${now}_${Math.random().toString(36).slice(2, 9)}`;
  const writes = [
    buildSetWrite(
      env,
      `feedback/${feedbackId}`,
      {
        status: nextStatus,
        isResolved,
        resolutionAction: rawAction,
        resolutionNotes: notes,
        reviewedBy: authUser.uid,
        reviewedAt: now,
        updatedAt: now,
      },
      true
    ),
    buildSetWrite(env, `admin_logs/${logId}`, {
      logId,
      adminId: authUser.uid,
      adminUid: authUser.uid,
      action: `FEEDBACK_ACTION_${rawAction}`,
      targetUserId: feedbackDoc.data.userId || "",
      details: `Feedback ${feedbackId} updated to ${rawAction}. Notes: ${notes}`,
      timestamp: now,
    }),
  ];

  await commitWrites(env, writes, tx);

  return {
    success: true,
    feedbackId,
    status: nextStatus,
    isResolved,
    reviewedBy: authUser.uid,
  };
}
