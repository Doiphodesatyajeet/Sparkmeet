/**
 * SparkMeet Cloudflare Workers Serverless API Gateway
 * Compatible with Firebase Spark Free plan and zero-trust security rules.
 */

import { verifyFirebaseIdToken } from "./auth.js";
import { handlePerformSwipeAction } from "./swipe.js";
import { handleSendChatMessageSecure } from "./chat.js";
import { handleVerifyAndActivateSubscription, handleGooglePlayRtdnWebhook } from "./billing.js";
import { handleGenerateCloudinarySignature } from "./cloudinary.js";
import { handleGetQuotaStatus } from "./entitlement.js";
import { handleSubmitFeedback } from "./feedback.js";
export { RateLimiterDO } from "./rateLimiter.js";

import {
  handleCreateRewardedAdSession,
  handleCancelRewardedAdSession,
  handleGetRewardedAdSessionStatus,
  handleAdmobRewardedSsvCallback,
} from "./admob.js";
import {
  handleAdminModerationAction,
  handleAdminBootstrap,
  handleResolveFeedback,
  handleResolveReport,
  handleReviewVerificationStatus,
} from "./admin.js";

const MAX_JSON_BODY_BYTES = 16 * 1024;

function corsHeaders() {
  return {
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
    "Access-Control-Allow-Headers": "Authorization, Content-Type, Accept",
    "Content-Type": "application/json",
  };
}

function jsonResponse(data, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: corsHeaders(),
  });
}

function errorResponse(err, status = 400) {
  const message = err?.message || String(err) || "Unknown error";
  const payload = {
    success: false,
    error: message,
  };
  if (typeof err?.code === "string" && err.code) {
    payload.code = err.code;
  }
  if (err?.details && typeof err.details === "object") {
    payload.details = err.details;
  }
  return new Response(
    JSON.stringify(payload),
    {
      status,
      headers: corsHeaders(),
    }
  );
}

export default {
  async fetch(request, env, _ctx) {
    // 1. Handle CORS preflight
    if (request.method === "OPTIONS") {
      return new Response(null, {
        status: 204,
        headers: corsHeaders(),
      });
    }

    const url = new URL(request.url);
    const pathname = url.pathname;

    // 2. Health check endpoint
    if (pathname === "/" || pathname === "/health") {
      return jsonResponse({
        status: "OK",
        service: "sparkmeet-cloudflare-worker",
        project: env.FIREBASE_PROJECT_ID || "zivox-430e7",
        timestamp: Date.now(),
      });
    }

    // 3. AdMob SSV Webhook (public GET request from Google AdMob servers)
    if (pathname === "/api/v1/admobRewardedSsvCallback") {
      try {
        return await handleAdmobRewardedSsvCallback(env, request.url);
      } catch (err) {
        const status =
          typeof err?.statusCode === "number" && err.statusCode >= 400 && err.statusCode <= 599
            ? err.statusCode
            : 400;
        return errorResponse(err, status);
      }
    }

    // 3b. Google Play RTDN Pub/Sub Push Webhook (authenticated via Google Pub/Sub OIDC JWT)
    if (pathname === "/api/v1/googlePlayRtdnWebhook") {
      if (request.method !== "POST") {
        return errorResponse(new Error("Method not allowed. Use POST."), 405);
      }
      try {
        const contentLengthHeader = request.headers.get("Content-Length");
        if (contentLengthHeader !== null) {
          const declaredLength = Number(contentLengthHeader);
          if (Number.isFinite(declaredLength) && declaredLength > MAX_JSON_BODY_BYTES) {
            return errorResponse(new Error("Request payload too large."), 413);
          }
        }
        const rawRtdnBody = await request.text();
        if (new TextEncoder().encode(rawRtdnBody).byteLength > MAX_JSON_BODY_BYTES) {
          return errorResponse(new Error("Request payload too large."), 413);
        }
        const res = await handleGooglePlayRtdnWebhook(env, request, rawRtdnBody);
        return jsonResponse(res);
      } catch (err) {
        const status =
          typeof err?.statusCode === "number" && err.statusCode >= 400 && err.statusCode <= 599
            ? err.statusCode
            : 503;
        return errorResponse(err, status);
      }
    }

    // 4. All other endpoints require authentication
    if (!pathname.startsWith("/api/v1/")) {
      return errorResponse(new Error(`Route not found: ${pathname}`), 404);
    }

    const authHeader = request.headers.get("Authorization") || "";
    if (!authHeader.startsWith("Bearer ")) {
      return errorResponse(
        new Error("Missing or invalid Authorization header. Expected 'Bearer <idToken>'"),
        401
      );
    }

    const idToken = authHeader.slice(7).trim();
    let authUser;
    try {
      const projectId = env.FIREBASE_PROJECT_ID || "zivox-430e7";
      authUser = await verifyFirebaseIdToken(idToken, projectId);
    } catch (authErr) {
      return errorResponse(new Error(`Authentication failed: ${authErr.message}`), 401);
    }

    // Parse JSON body for POST requests with conservative size limit
    let body = {};
    const endpoint = pathname.replace("/api/v1/", "").trim();
    if (request.method === "POST") {
      const contentLengthHeader = request.headers.get("Content-Length");
      if (contentLengthHeader !== null) {
        const declaredLength = Number(contentLengthHeader);
        if (Number.isFinite(declaredLength) && declaredLength > MAX_JSON_BODY_BYTES) {
          return errorResponse(new Error("Request payload too large."), 413);
        }
      }

      const rawBody = await request.text();
      if (new TextEncoder().encode(rawBody).byteLength > MAX_JSON_BODY_BYTES) {
        return errorResponse(new Error("Request payload too large."), 413);
      }

      if (
        endpoint === "verifyAndActivateSubscription" ||
        endpoint === "submitFeedback" ||
        endpoint === "resolveFeedback"
      ) {
        if (!rawBody.trim()) {
          return errorResponse(new Error("Valid JSON object body is required."), 400);
        }
        try {
          body = JSON.parse(rawBody);
        } catch (_e) {
          return errorResponse(new Error("Malformed JSON request body."), 400);
        }
      } else if (rawBody.trim()) {
        try {
          body = JSON.parse(rawBody);
        } catch (_e) {
          body = {};
        }
      }
    }

    try {
      switch (endpoint) {
        // --- Swipes & Matches ---
        case "performSwipeAction": {
          const res = await handlePerformSwipeAction(env, authUser, body);
          return jsonResponse(res);
        }

        // --- Cloudinary Secure Upload Signatures ---
        case "generateCloudinarySignature": {
          if (request.method !== "POST") {
            return errorResponse(new Error("Method not allowed. Use POST."), 405);
          }
          const res = await handleGenerateCloudinarySignature(env, request, authUser, body);
          return jsonResponse(res);
        }

        // --- Realtime Chat ---
        case "sendChatMessageSecure": {
          const res = await handleSendChatMessageSecure(env, authUser, body);
          return jsonResponse(res);
        }

        // --- Google Play In-App Billing ---
        case "verifyAndActivateSubscription": {
          if (request.method !== "POST") {
            return errorResponse(new Error("Method not allowed. Use POST."), 405);
          }
          const res = await handleVerifyAndActivateSubscription(env, authUser, body);
          return jsonResponse(res);
        }

        // --- AdMob Rewarded Video Quotas ---
        case "createRewardedAdSession": {
          const res = await handleCreateRewardedAdSession(env, authUser, body);
          return jsonResponse(res);
        }

        case "cancelRewardedAdSession": {
          const res = await handleCancelRewardedAdSession(env, authUser, body);
          return jsonResponse(res);
        }

        case "getRewardedAdSessionStatus": {
          const res = await handleGetRewardedAdSessionStatus(env, authUser, body);
          return jsonResponse(res);
        }

        // --- Quota & Entitlement Status ---
        case "getQuotaStatus": {
          const res = await handleGetQuotaStatus(env, authUser);
          return jsonResponse(res);
        }

        // --- Boost Activation (Direct unverified activation permanently disabled; use Rewarded Ad SSV purpose="SPOTLIGHT") ---
        case "activateUserBoost": {
          const err = new Error(
            "Direct unverified boost activation is disabled. Complete a verified Spotlight session via AdMob SSV."
          );
          err.statusCode = 403;
          err.code = "UNVERIFIED_BOOST_FORBIDDEN";
          throw err;
        }

        // --- Admin Moderation Actions ---
        case "adminModerationAction": {
          const res = await handleAdminModerationAction(env, authUser, body);
          return jsonResponse(res);
        }

        case "adminBanUser": {
          const res = await handleAdminModerationAction(env, authUser, {
            action: "BAN",
            targetUserId: body.targetUserId,
            reason: body.reason,
          });
          return jsonResponse(res);
        }

        case "adminUnbanUser": {
          const res = await handleAdminModerationAction(env, authUser, {
            action: "UNBAN",
            targetUserId: body.targetUserId,
          });
          return jsonResponse(res);
        }

        case "adminSuspendUser": {
          const res = await handleAdminModerationAction(env, authUser, {
            action: "SUSPEND",
            targetUserId: body.targetUserId,
            days: body.days,
          });
          return jsonResponse(res);
        }

        case "adminVerifyUser": {
          const res = await handleAdminModerationAction(env, authUser, {
            action: "VERIFY",
            targetUserId: body.targetUserId,
          });
          return jsonResponse(res);
        }

        case "adminResetUserPhoto": {
          const res = await handleAdminModerationAction(env, authUser, {
            action: "RESET_PHOTO",
            targetUserId: body.targetUserId,
          });
          return jsonResponse(res);
        }

        case "adminResetUserBio": {
          const res = await handleAdminModerationAction(env, authUser, {
            action: "RESET_BIO",
            targetUserId: body.targetUserId,
          });
          return jsonResponse(res);
        }

        case "adminTogglePhotoBlur": {
          const res = await handleAdminModerationAction(env, authUser, {
            action: "TOGGLE_BLUR",
            targetUserId: body.targetUserId,
          });
          return jsonResponse(res);
        }

        case "bootstrapPrimaryAdmin": {
          const res = await handleAdminBootstrap(env, authUser, body);
          return jsonResponse(res);
        }

        // --- In-App User Feedback & Child Safety ---
        case "submitFeedback": {
          if (request.method !== "POST") {
            return errorResponse(new Error("Method not allowed. Use POST."), 405);
          }
          const res = await handleSubmitFeedback(env, authUser, body);
          return jsonResponse(res);
        }

        case "resolveFeedback": {
          if (request.method !== "POST") {
            return errorResponse(new Error("Method not allowed. Use POST."), 405);
          }
          const res = await handleResolveFeedback(env, authUser, body);
          return jsonResponse(res);
        }

        case "resolveReport": {
          const res = await handleResolveReport(env, authUser, body);
          return jsonResponse(res);
        }

        case "reviewVerificationStatus": {
          const res = await handleReviewVerificationStatus(env, authUser, body);
          return jsonResponse(res);
        }

        default:
          return errorResponse(new Error(`Unknown API endpoint: ${endpoint}`), 404);
      }
    } catch (handlerErr) {
      const status =
        typeof handlerErr?.statusCode === "number" &&
        handlerErr.statusCode >= 400 &&
        handlerErr.statusCode <= 599
          ? handlerErr.statusCode
          : 400;
      return errorResponse(handlerErr, status);
    }
  },
};
