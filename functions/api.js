const { RecommendationSyncError } = require("./recommendation-sync");
const { IdentityError } = require("./identity");
const { ModerationError } = require("./moderation");
const { AuthorizationError } = require("./authorization");
const { CreatorMediaError } = require("./creator-media");

const API_PREFIX = "/v1";

function json(res, statusCode, body) {
  res.status(statusCode);
  res.set("Content-Type", "application/json; charset=utf-8");
  res.set("Cache-Control", "no-store");
  res.set("X-Content-Type-Options", "nosniff");
  res.set("Referrer-Policy", "no-referrer");
  return res.send(JSON.stringify(body));
}

function getHeader(req, name) {
  if (typeof req.get === "function") return req.get(name) || "";
  return (req.headers && (req.headers[name.toLowerCase()] || req.headers[name])) || "";
}

function createApiHandler({ verifyIdToken, verifyDeletionRetry, isAccountDeletionInProgress, createCreatorMedia, listMyCreatorMedia, listDiscoverableCreatorMedia, listProfileCreatorMedia, listCreatorMediaModerationQueue, listCreatorMediaGateReviewQueue, moderateCreatorMedia, reviewCreatorMediaRights, reviewCreatorMediaSafety, getCreatorMediaPlaybackUrl, markCreatorMediaUploaded, syncPrivateAccountProfile, setProfilePicture, claimUsername, getCurrentPublicProfile, updatePublicProfile, getPublicProfileByUsername, followUser, unfollowUser, respondToFollowRequest, listFollowRequests, listFollowingUsers, blockUser, unblockUser, reportUser, listBlockedUsers, createPost, listPosts, listFollowingPosts, getMyPost, createPostComment, listPostComments, deletePostComment, setPostLike, deletePost, reportPost, getPostAudioUrl, getRecommendationModel, setRecommendationModel, deleteAccount, listModerationReports, updateModerationReport, listStaffMembers, listStaffAudit, assignStaffMembership, removeStaffMembership, moderatePost, listNotifications, markNotificationRead, deleteNotification, registerDevice, unregisterDevice, getNotificationPreferences, updateNotificationPreferences, searchDiscoverableUsers, searchDiscoverableVideos, createPulseMoment, joinPulseMoment, leavePulseMoment, listActivePulseMoments, getContactEmail, bindVerifiedContactEmail, enrollUsernamePassword, getUsernamePasswordStatus, exchangeUsernamePassword, updateUsernamePassword, allowedOrigins = [] }) {
  const originSet = new Set(allowedOrigins);

  async function accountAccessGate(uid, res) {
    if (!isAccountDeletionInProgress) return null;
    try {
      if (await isAccountDeletionInProgress(uid)) {
        return json(res, 423, {
          error: {
            code: "account_deletion_in_progress",
            message: "This account is being deleted. Finish or retry account deletion before using Mobster."
          }
        });
      }
    } catch (_) {
      return json(res, 503, {
        error: {
          code: "account_state_unavailable",
          message: "Mobster account status could not be verified. Try again shortly."
        }
      });
    }
    return null;
  }

  return async function mobsterApi(req, res) {
    const origin = getHeader(req, "Origin");
    res.set("Vary", "Origin");

    if (origin) {
      if (!originSet.has(origin)) {
        return json(res, 403, { error: { code: "origin_not_allowed", message: "This origin is not allowed." } });
      }
      res.set("Access-Control-Allow-Origin", origin);
      res.set("Access-Control-Allow-Methods", "GET, POST, PUT, PATCH, DELETE, OPTIONS");
      res.set("Access-Control-Allow-Headers", "Authorization, Content-Type");
      res.set("Access-Control-Max-Age", "3600");
    }

    if (req.method === "OPTIONS") return res.status(204).send("");

    const path = String(req.path || req.url || "/").split("?")[0].replace(/\/$/, "") || "/";
    if (path === API_PREFIX + "/auth/username") {
      if (req.method !== "POST") {
        res.set("Allow", "POST, OPTIONS");
        return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
      }
      const body = req.body;
      if (!body || typeof body !== "object" || Array.isArray(body) ||
          Object.keys(body).some(key => !["username", "password"].includes(key)) ||
          typeof body.username !== "string" || typeof body.password !== "string") {
        return json(res, 400, { error: { code: "invalid_request", message: "Provide a username and password." } });
      }
      if (!exchangeUsernamePassword) return json(res, 503, { error: { code: "unavailable", message: "Username sign-in is not available yet." } });
      try {
        const data = await exchangeUsernamePassword({
          username: body.username, password: body.password,
          clientAddress: req.ip || (req.socket && req.socket.remoteAddress) || "unknown"
        });
        return json(res, 200, { data });
      } catch (error) {
        const status = error && error.code === "rate_limited" ? 429
          : error && ["invalid_credentials", "invalid_username"].includes(error.code) ? 401
          : error && error.code === "weak_password" ? 400 : 400;
        return json(res, status, { error: { code: error.code || "authentication_failed", message: error.message || "Username or password is incorrect." } });
      }
    }

    if (path === API_PREFIX + "/me/contact-email" || path === API_PREFIX + "/me/username-credential") {
      const bearer = String(getHeader(req, "Authorization")).match(/^Bearer\s+([^\s]+)$/i);
      if (!bearer) return json(res, 401, { error: { code: "unauthenticated", message: "Sign in to your Mobster account first." } });
      let claims;
      try { claims = await verifyIdToken(bearer[1], true); } catch (_) {
        return json(res, 401, { error: { code: "unauthenticated", message: "Your Mobster session has expired. Sign in again." } });
      }
      if (!claims || typeof claims.uid !== "string" || !claims.uid) {
        return json(res, 401, { error: { code: "unauthenticated", message: "Sign in to your Mobster account first." } });
      }
      const blocked = await accountAccessGate(claims.uid, res);
      if (blocked) return blocked;
      if (path === API_PREFIX + "/me/contact-email") {
        if (req.method === "GET") {
          if (!getContactEmail) return json(res, 503, { error: { code: "unavailable", message: "Contact email settings are unavailable." } });
          try {
            const data = await getContactEmail({ uid: claims.uid });
            const email = data.email || "";
            const at = email.indexOf("@");
            const maskedEmail = at > 1 ? email.slice(0, 1) + "•••" + email.slice(at - 1) : "";
            return json(res, 200, { data: { email: maskedEmail, verified: data.verified, verifiedAt: data.verifiedAt } });
          } catch (_) {
            return json(res, 503, { error: { code: "unavailable", message: "Contact email settings could not be loaded." } });
          }
        }
        if (req.method === "POST") {
          const body = req.body;
          if (!body || typeof body !== "object" || Array.isArray(body) || Object.keys(body).length !== 0) {
            return json(res, 400, { error: { code: "invalid_request", message: "Refresh your verified email sign-in before continuing." } });
          }
          if (claims.email_verified !== true || typeof claims.email !== "string") {
            return json(res, 403, { error: { code: "email_not_verified", message: "Verify your email address with Firebase, then refresh your session." } });
          }
          if (!bindVerifiedContactEmail) return json(res, 503, { error: { code: "unavailable", message: "Contact email verification is unavailable." } });
          try {
            await bindVerifiedContactEmail({ uid: claims.uid, email: claims.email, emailVerified: claims.email_verified });
            return json(res, 200, { data: { verified: true } });
          } catch (error) {
            const status = error.code === "email_in_use" ? 409 : error.code === "email_not_verified" ? 403 : 400;
            return json(res, status, { error: { code: error.code || "contact_email_failed", message: error.message || "Contact email could not be saved." } });
          }
        }
        res.set("Allow", "GET, POST, OPTIONS");
        return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
      }
      if (path === API_PREFIX + "/me/username-credential" && req.method === "GET") {
        if (!getUsernamePasswordStatus) return json(res, 503, { error: { code: "unavailable", message: "Username sign-in status is unavailable." } });
        try {
          return json(res, 200, { data: await getUsernamePasswordStatus({ uid: claims.uid }) });
        } catch (_) {
          return json(res, 503, { error: { code: "unavailable", message: "Username sign-in status could not be loaded." } });
        }
      }
      if (req.method === "POST") {
        const body = req.body;
        if (!body || typeof body !== "object" || Array.isArray(body) ||
            Object.keys(body).some(key => !["username", "password"].includes(key)) ||
            typeof body.username !== "string" || typeof body.password !== "string") {
          return json(res, 400, { error: { code: "invalid_request", message: "Provide your Mobster username and a new password." } });
        }
        if (claims.email_verified !== true) return json(res, 403, { error: { code: "email_not_verified", message: "Verify your contact email before setting up username sign-in." } });
        if (!enrollUsernamePassword) return json(res, 503, { error: { code: "unavailable", message: "Username sign-in setup is unavailable." } });
        const authTime = Number(claims.auth_time);
        const nowSeconds = Math.floor(Date.now() / 1000);
        if (!Number.isFinite(authTime) || authTime <= 0 || authTime > nowSeconds + 60 || nowSeconds - authTime > 86400) {
          return json(res, 401, { error: { code: "recent_login_required", message: "Sign in again before setting up username and password sign-in." } });
        }
        try {
          const data = await enrollUsernamePassword({ uid: claims.uid, username: body.username, password: body.password, verifiedEmail: claims.email });
          return json(res, 200, { data });
        } catch (error) {
          const status = error.code === "username_unavailable" ? 409 : 400;
          return json(res, status, { error: { code: error.code || "credential_setup_failed", message: error.message || "Username sign-in could not be set up." } });
        }
      }
      if (req.method === "PUT") {
        const body = req.body;
        if (!body || typeof body !== "object" || Array.isArray(body) ||
            Object.keys(body).some(key => key !== "password") || typeof body.password !== "string") {
          return json(res, 400, { error: { code: "invalid_request", message: "Provide a new password." } });
        }
        if (!updateUsernamePassword) return json(res, 503, { error: { code: "unavailable", message: "Password update is unavailable." } });
        const authTime = Number(claims.auth_time);
        const nowSeconds = Math.floor(Date.now() / 1000);
        if (!Number.isFinite(authTime) || authTime <= 0 || authTime > nowSeconds + 60 || nowSeconds - authTime > 300) {
          return json(res, 401, { error: { code: "recent_login_required", message: "Sign in again before changing your password." } });
        }
        try {
          const data = await updateUsernamePassword({ uid: claims.uid, password: body.password });
          return json(res, 200, { data });
        } catch (error) {
          return json(res, 400, { error: { code: error.code || "password_update_failed", message: error.message || "Password could not be updated." } });
        }
      }
      res.set("Allow", "POST, PUT, OPTIONS");
      return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
    }

    if (path === API_PREFIX + "/health") {
      if (req.method !== "GET") {
        res.set("Allow", "GET, OPTIONS");
        return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
      }
      return json(res, 200, { data: { status: "ok", apiVersion: "v1" } });
    }


    if (path === API_PREFIX + "/me/account") {
      if (req.method !== "DELETE") {
        res.set("Allow", "DELETE, OPTIONS");
        return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
      }
      const bearer = String(getHeader(req, "Authorization")).match(/^Bearer\s+([^\s]+)$/i);
      if (!bearer) return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      let claims;
      let deletionRetry = false;
      try {
        claims = await verifyIdToken(bearer[1], true);
      } catch (_) {
        if (!verifyDeletionRetry) {
          return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
        }
        try {
          claims = await verifyDeletionRetry(bearer[1]);
          deletionRetry = true;
        } catch (_) {
          return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
        }
      }
      if (!claims || typeof claims.uid !== "string" || !claims.uid) {
        return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      }
      const body = req.body;
      const emptyBody = body === undefined || body === null || body === "" ||
        (typeof body === "object" && !Array.isArray(body) && Object.keys(body).length === 0);
      if (!emptyBody) {
        return json(res, 400, { error: { code: "invalid_request", message: "Account deletion does not accept a request body." } });
      }
      const authTime = Number(claims.auth_time);
      const nowSeconds = Math.floor(Date.now() / 1000);
      const recentAuthentication = Number.isFinite(authTime) && authTime > 0 &&
        authTime <= nowSeconds + 60 && nowSeconds - authTime <= 300;
      if (!recentAuthentication && !deletionRetry && verifyDeletionRetry) {
        try {
          const retryClaims = await verifyDeletionRetry(bearer[1]);
          if (!retryClaims || retryClaims.uid !== claims.uid) throw new Error("Deletion retry identity mismatch.");
          claims = retryClaims;
          deletionRetry = true;
        } catch (_) {
          return json(res, 401, { error: { code: "recent_login_required", message: "Sign in again before deleting your Mobster account." } });
        }
      }
      if (!recentAuthentication && !deletionRetry) {
        return json(res, 401, { error: { code: "recent_login_required", message: "Sign in again before deleting your Mobster account." } });
      }
      if (!deleteAccount) return json(res, 503, { error: { code: "unavailable", message: "Account deletion is unavailable." } });
      try {
        await deleteAccount({ uid: claims.uid });
        return json(res, 200, { data: { deleted: true } });
      } catch (error) {
        if (error && error.code === "account_deletion_in_progress") {
          return json(res, 409, { error: { code: error.code, message: "Account deletion is already running. Wait briefly, then retry." } });
        }
        if (error && error.code === "account_recovery_failed") {
          return json(res, 500, { error: { code: "account_recovery_failed", message: "Account cleanup failed and sign-in could not be restored. Retry deletion or contact Mobster support." } });
        }
        return json(res, 500, { error: { code: "account_deletion_failed", message: "Account data could not be fully deleted. You can safely retry." } });
      }
    }


    const livePulseMatch = path.match(/^\/v1\/live\/([^/]+)\/pulse(?:\/([^/]+)\/(join|participation))?$/);
    if (livePulseMatch) {
      const bearer = String(getHeader(req, "Authorization")).match(/^Bearer\s+([^\s]+)$/i);
      if (!bearer) return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      let claims;
      try { claims = await verifyIdToken(bearer[1], true); } catch (_) {
        return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      }
      if (!claims || typeof claims.uid !== "string" || !claims.uid) {
        return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      }
      const accessBlocked = await accountAccessGate(claims.uid, res);
      if (accessBlocked) return accessBlocked;
      let streamId, momentId;
      try {
        streamId = decodeURIComponent(livePulseMatch[1]);
        momentId = livePulseMatch[2] ? decodeURIComponent(livePulseMatch[2]) : null;
      } catch (_) {
        return json(res, 400, { error: { code: "invalid_request", message: "The Pulse path is invalid." } });
      }
      try {
        if (!momentId && req.method === "GET") {
          if (!listActivePulseMoments) return json(res, 503, { error: { code: "unavailable", message: "Pulse is unavailable." } });
          return json(res, 200, { data: await listActivePulseMoments({ uid: claims.uid, streamId }) });
        }
        if (!momentId && req.method === "POST") {
          const body = req.body;
          if (!body || typeof body !== "object" || Array.isArray(body) ||
              Object.keys(body).some(key => !["expression", "provider", "providerStreamId"].includes(key)) ||
              typeof body.expression !== "string" || typeof body.provider !== "string" ||
              typeof body.providerStreamId !== "string") {
            return json(res, 400, { error: { code: "invalid_request", message: "Provide a Pulse expression and provider stream identity." } });
          }
          if (!createPulseMoment) return json(res, 503, { error: { code: "unavailable", message: "Pulse is unavailable." } });
          return json(res, 201, { data: await createPulseMoment({ uid: claims.uid, streamId, provider: body.provider, providerStreamId: body.providerStreamId, expression: body.expression }) });
        }
        if (momentId && livePulseMatch[3] === "join" && req.method === "POST") {
          const body = req.body;
          if (!body || typeof body !== "object" || Array.isArray(body) ||
              Object.keys(body).some(key => !["expression", "provider", "providerStreamId"].includes(key)) ||
              typeof body.expression !== "string" || typeof body.provider !== "string" ||
              typeof body.providerStreamId !== "string") {
            return json(res, 400, { error: { code: "invalid_request", message: "Provide a Pulse expression and provider stream identity." } });
          }
          if (!joinPulseMoment) return json(res, 503, { error: { code: "unavailable", message: "Pulse is unavailable." } });
          return json(res, 200, { data: await joinPulseMoment({ uid: claims.uid, streamId, momentId, provider: body.provider, providerStreamId: body.providerStreamId, expression: body.expression }) });
        }
        if (momentId && livePulseMatch[3] === "participation" && req.method === "DELETE") {
          if (req.body !== undefined && req.body !== null &&
              (typeof req.body !== "object" || Array.isArray(req.body) || Object.keys(req.body).length)) {
            return json(res, 400, { error: { code: "invalid_request", message: "Leaving a Pulse does not accept a body." } });
          }
          if (!leavePulseMoment) return json(res, 503, { error: { code: "unavailable", message: "Pulse is unavailable." } });
          return json(res, 200, { data: await leavePulseMoment({ uid: claims.uid, streamId, momentId }) });
        }
        res.set("Allow", momentId ? "POST, DELETE, OPTIONS" : "GET, POST, OPTIONS");
        return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
      } catch (error) {
        if (error && error.name === "PulseError") {
          const status = error.code === "unauthenticated" ? 401
            : error.code === "moment_not_found" ? 404
            : error.code === "moment_expired" ? 410
            : error.code === "rate_limited" ? 429
            : ["stream_not_live", "stream_unavailable", "stream_unverifiable"].includes(error.code) ? 409 : 400;
          return json(res, status, { error: { code: error.code, message: error.message } });
        }
        console.error("Mobster Pulse request failed.", error);
        return json(res, 500, { error: { code: "internal", message: "The Pulse action could not be completed." } });
      }
    }

    const recommendationRoute = path === "/v1/me/recommendation-model";
    if (recommendationRoute) {
      const bearer = String(getHeader(req, "Authorization")).match(/^Bearer\s+([^\s]+)$/i);
      if (!bearer) return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      let claims;
      try { claims = await verifyIdToken(bearer[1], true); } catch (_) {
        return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      }
      if (!claims || typeof claims.uid !== "string" || !claims.uid) {
        return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      }
      const accessBlocked = await accountAccessGate(claims.uid, res);
      if (accessBlocked) return accessBlocked;
      try {
        if (req.method === "GET") {
          if (!getRecommendationModel) return json(res, 503, { error: { code: "unavailable", message: "Recommendation sync is unavailable." } });
          return json(res, 200, { data: await getRecommendationModel({ uid: claims.uid }) });
        }
        if (req.method === "PUT") {
          if (!req.body || typeof req.body !== "object" || Array.isArray(req.body) ||
              Object.keys(req.body).some((key) => !["enabled", "model"].includes(key)) ||
              typeof req.body.enabled !== "boolean") {
            return json(res, 400, { error: { code: "invalid_request", message: "Provide an enabled consent choice and an optional model." } });
          }
          if (!setRecommendationModel) return json(res, 503, { error: { code: "unavailable", message: "Recommendation sync is unavailable." } });
          return json(res, 200, { data: await setRecommendationModel({
            uid: claims.uid, enabled: req.body.enabled,
            model: req.body.model === undefined ? null : req.body.model
          }) });
        }
        res.set("Allow", "GET, PUT, OPTIONS");
        return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
      } catch (error) {
        if (error instanceof RecommendationSyncError) {
          const status = error.code === "unauthenticated" ? 401
            : error.code === "account_deletion_in_progress" ? 423 : 400;
          return json(res, status, { error: { code: error.code, message: error.message } });
        }
        return json(res, 500, { error: { code: "internal", message: "The recommendation model could not be synchronized." } });
      }
    }





    const postModerationRoute = /^\/v1\/staff\/posts\/[^/]+$/.test(path);
    if (postModerationRoute) {
      const bearer = String(getHeader(req, "Authorization")).match(/^Bearer\s+([^\s]+)$/i);
      if (!bearer) return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      let claims;
      try { claims = await verifyIdToken(bearer[1], true); } catch (_) {
        return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      }
      if (!claims || typeof claims.uid !== "string" || !claims.uid) {
        return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      }
      const accessBlocked = await accountAccessGate(claims.uid, res);
      if (accessBlocked) return accessBlocked;
      if (req.method !== "PATCH") {
        res.set("Allow", "PATCH, OPTIONS");
        return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
      }
      const body = req.body;
      if (!body || typeof body !== "object" || Array.isArray(body) ||
          Object.keys(body).some(key => !["action", "note"].includes(key)) ||
          typeof body.action !== "string" || (body.note !== undefined && typeof body.note !== "string")) {
        return json(res, 400, { error: { code: "invalid_request", message: "Provide a moderation action and optional note only." } });
      }
      if (!moderatePost) return json(res, 503, { error: { code: "unavailable", message: "Post moderation is unavailable." } });
      let postId;
      try { postId = decodeURIComponent(path.match(/^\/v1\/staff\/posts\/([^/]+)$/)[1]); }
      catch (_) { return json(res, 400, { error: { code: "invalid_request", message: "The post ID is invalid." } }); }
      try {
        return json(res, 200, { data: await moderatePost({
          uid: claims.uid, claims, postId, action: body.action, note: body.note === undefined ? "" : body.note
        }) });
      } catch (error) {
        if (error instanceof AuthorizationError) {
          const status = error.code === "unauthenticated" ? 401 : error.code === "account_deletion_in_progress" ? 423 : 403;
          return json(res, status, { error: { code: error.code, message: error.message } });
        }
        if (error instanceof IdentityError) {
          const status = error.code === "post_not_found" ? 404
            : error.code === "post_state_conflict" ? 409 : 400;
          return json(res, status, { error: { code: error.code, message: error.message } });
        }
        console.error("Mobster staff post moderation failed.", error);
        return json(res, 500, { error: { code: "internal", message: "The post could not be moderated." } });
      }
    }

    const adminStaffRoute = path === "/v1/admin/staff" || /^\/v1\/admin\/staff\/[^/]+$/.test(path);
    if (adminStaffRoute) {
      const bearer = String(getHeader(req, "Authorization")).match(/^Bearer\s+([^\s]+)$/i);
      if (!bearer) return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      let claims;
      try { claims = await verifyIdToken(bearer[1], true); } catch (_) {
        return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      }
      if (!claims || typeof claims.uid !== "string" || !claims.uid) {
        return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      }
      const accessBlocked = await accountAccessGate(claims.uid, res);
      if (accessBlocked) return accessBlocked;
      try {
        if (path === "/v1/admin/staff") {
          if (req.method !== "POST") {
            res.set("Allow", "POST, OPTIONS");
            return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
          }
          const body = req.body;
          if (!body || typeof body !== "object" || Array.isArray(body) ||
              Object.keys(body).some(key => !["uid", "role", "permissions"].includes(key)) ||
              typeof body.uid !== "string" || typeof body.role !== "string" ||
              !Array.isArray(body.permissions)) {
            return json(res, 400, { error: { code: "invalid_request", message: "Provide a target uid, manager or employee role, and explicit permissions." } });
          }
          if (!assignStaffMembership) return json(res, 503, { error: { code: "unavailable", message: "Staff assignment is unavailable." } });
          return json(res, 200, { data: await assignStaffMembership({
            actorUid: claims.uid, targetUid: body.uid, role: body.role, permissions: body.permissions
          }) });
        }
        if (req.method !== "DELETE") {
          res.set("Allow", "DELETE, OPTIONS");
          return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
        }
        if (req.body !== undefined && req.body !== null &&
            (typeof req.body !== "object" || Array.isArray(req.body) || Object.keys(req.body).length)) {
          return json(res, 400, { error: { code: "invalid_request", message: "Staff removal does not accept a request body." } });
        }
        const match = path.match(/^\/v1\/admin\/staff\/([^/]+)$/);
        let targetUid;
        try { targetUid = decodeURIComponent(match[1]); }
        catch (_) { return json(res, 400, { error: { code: "invalid_request", message: "The target UID is invalid." } }); }
        if (!removeStaffMembership) return json(res, 503, { error: { code: "unavailable", message: "Staff removal is unavailable." } });
        return json(res, 200, { data: await removeStaffMembership({ actorUid: claims.uid, targetUid }) });
      } catch (error) {
        if (error instanceof AuthorizationError) {
          const status = error.code === "unauthenticated" ? 401 : error.code === "account_deletion_in_progress" ? 423 : 403;
          return json(res, status, { error: { code: error.code, message: error.message } });
        }
        console.error("Mobster administrator staff operation failed.", error);
        return json(res, 500, { error: { code: "internal", message: "Staff access could not be changed." } });
      }
    }

    const staffDirectoryRoute = path === "/v1/staff/members" || path === "/v1/staff/audit";
    if (staffDirectoryRoute) {
      const bearer = String(getHeader(req, "Authorization")).match(/^Bearer\s+([^\s]+)$/i);
      if (!bearer) return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      let claims;
      try { claims = await verifyIdToken(bearer[1], true); } catch (_) {
        return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      }
      if (!claims || typeof claims.uid !== "string" || !claims.uid) {
        return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      }
      const accessBlocked = await accountAccessGate(claims.uid, res);
      if (accessBlocked) return accessBlocked;
      if (req.method !== "GET") {
        res.set("Allow", "GET, OPTIONS");
        return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
      }
      const action = path === "/v1/staff/members" ? listStaffMembers : listStaffAudit;
      if (!action) return json(res, 503, { error: { code: "unavailable", message: "Staff directory is unavailable." } });
      const cursor = req.query && typeof req.query.cursor === "string" ? req.query.cursor : null;
      const limit = req.query && req.query.limit !== undefined ? Number(req.query.limit) : 20;
      try {
        return json(res, 200, { data: await action({ uid: claims.uid, claims, cursor, limit }) });
      } catch (error) {
        if (error instanceof AuthorizationError) {
          const status = error.code === "unauthenticated" ? 401 : error.code === "account_deletion_in_progress" ? 423 : 403;
          return json(res, status, { error: { code: error.code, message: error.message } });
        }
        if (error && ["invalid_limit", "invalid_cursor"].includes(error.code)) {
          return json(res, 400, { error: { code: error.code, message: error.message } });
        }
        console.error("Mobster staff directory request failed.", error);
        return json(res, 500, { error: { code: "internal", message: "The staff directory could not be retrieved." } });
      }
    }

    const creatorModerationRoute = path === "/v1/staff/creator-media" ||
      ["/v1/staff/creator-media/rights", "/v1/staff/creator-media/safety"].includes(path) ||
      /^\/v1\/staff\/creator-media\/[^/]+(?:\/(?:rights|safety))?$/.test(path);
    if (creatorModerationRoute) {
      const authorization = String(getHeader(req, "Authorization"));
      const tokenMatch = authorization.match(/^Bearer\s+([^\s]+)$/i);
      if (!tokenMatch) return json(res, 401, { error: { code: "unauthenticated", message: "Sign in to Mobster first." } });
      let claims;
      try { claims = await verifyIdToken(tokenMatch[1], true); }
      catch (_) { return json(res, 401, { error: { code: "unauthenticated", message: "Your Mobster session is invalid or expired." } }); }
      if (!claims || typeof claims.uid !== "string" || !claims.uid) {
        return json(res, 401, { error: { code: "unauthenticated", message: "Sign in to Mobster first." } });
      }
      const blocked = await accountAccessGate(claims.uid, res);
      if (blocked) return blocked;
      try {
        if (path === "/v1/staff/creator-media" && req.method === "GET") {
          if (!listCreatorMediaModerationQueue) return json(res, 503, { error: { code: "unavailable", message: "Creator moderation is unavailable." } });
          const data = await listCreatorMediaModerationQueue({
            uid: claims.uid, claims,
            limit: Number.parseInt(String((req.query || {}).limit || "30"), 10)
          });
          return json(res, 200, { data });
        }
        if ((path === "/v1/staff/creator-media/rights" || path === "/v1/staff/creator-media/safety") && req.method === "GET") {
          if (!listCreatorMediaGateReviewQueue) return json(res, 503, { error: { code: "unavailable", message: "Creator media review queues are unavailable." } });
          const gate = path.endsWith("/rights") ? "rights" : "safety";
          const data = await listCreatorMediaGateReviewQueue({
            uid: claims.uid, claims, gate,
            limit: Number.parseInt(String((req.query || {}).limit || "30"), 10)
          });
          return json(res, 200, { data });
        }
        const safetyMatch = path.match(/^\/v1\/staff\/creator-media\/([^/]+)\/safety$/);
        if (safetyMatch && req.method === "PATCH") {
          const body = req.body;
          if (!reviewCreatorMediaSafety || !body || typeof body !== "object" || Array.isArray(body) ||
              Object.keys(body).some(key => !["decision", "evidenceRef", "note"].includes(key)) ||
              typeof body.decision !== "string" || typeof body.evidenceRef !== "string" ||
              (body.note !== undefined && typeof body.note !== "string")) {
            return json(res, 400, { error: { code: "invalid_request", message: "Provide a safety decision, evidence reference and optional note." } });
          }
          const data = await reviewCreatorMediaSafety({
            uid: claims.uid, claims, mediaId: decodeURIComponent(safetyMatch[1]),
            decision: body.decision, evidenceRef: body.evidenceRef, note: body.note || ""
          });
          return json(res, 200, { data });
        }
        const rightsMatch = path.match(/^\/v1\/staff\/creator-media\/([^/]+)\/rights$/);
        if (rightsMatch && req.method === "PATCH") {
          const body = req.body;
          if (!reviewCreatorMediaRights || !body || typeof body !== "object" || Array.isArray(body) ||
              Object.keys(body).some(key => !["decision", "note"].includes(key)) ||
              typeof body.decision !== "string" ||
              (body.note !== undefined && typeof body.note !== "string")) {
            return json(res, 400, { error: { code: "invalid_request", message: "Provide only a rights decision and optional note." } });
          }
          const data = await reviewCreatorMediaRights({
            uid: claims.uid, claims, mediaId: decodeURIComponent(rightsMatch[1]),
            decision: body.decision, note: body.note || ""
          });
          return json(res, 200, { data });
        }
        const match = path.match(/^\/v1\/staff\/creator-media\/([^/]+)$/);
        if (match && req.method === "PATCH") {
          const body = req.body;
          if (!moderateCreatorMedia || !body || typeof body !== "object" || Array.isArray(body) ||
              Object.keys(body).some(key => !["decision", "note"].includes(key)) ||
              typeof body.decision !== "string" ||
              (body.note !== undefined && typeof body.note !== "string")) {
            return json(res, 400, { error: { code: "invalid_request", message: "Provide only a moderation decision and optional note." } });
          }
          const data = await moderateCreatorMedia({
            uid: claims.uid, claims, mediaId: decodeURIComponent(match[1]),
            decision: body.decision, note: body.note || ""
          });
          return json(res, 200, { data });
        }
        res.set("Allow", path === "/v1/staff/creator-media" ? "GET, OPTIONS" : "PATCH, OPTIONS");
        return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
      } catch (error) {
        if (error instanceof CreatorMediaError) {
          const status = error.code === "media_not_found" ? 404 : 400;
          return json(res, status, { error: { code: error.code, message: error.message } });
        }
        if (error instanceof AuthorizationError) {
          const status = error.code === "unauthenticated" ? 401
            : error.code === "account_deletion_in_progress" ? 423 : 403;
          return json(res, status, { error: { code: error.code, message: error.message } });
        }
        return json(res, 500, { error: { code: "internal", message: "Creator moderation could not be completed." } });
      }
    }

    const moderationRoute = path === "/v1/staff/reports" || /^\/v1\/staff\/reports\/[^/]+\/[^/]+$/.test(path);
    if (moderationRoute) {
      const bearer = String(getHeader(req, "Authorization")).match(/^Bearer\s+([^\s]+)$/i);
      if (!bearer) return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      let claims;
      try { claims = await verifyIdToken(bearer[1], true); } catch (_) {
        return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      }
      if (!claims || typeof claims.uid !== "string" || !claims.uid) {
        return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      }
      const accessBlocked = await accountAccessGate(claims.uid, res);
      if (accessBlocked) return accessBlocked;
      try {
        if (path === "/v1/staff/reports") {
          if (req.method !== "GET") {
            res.set("Allow", "GET, OPTIONS");
            return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
          }
          if (!listModerationReports) return json(res, 503, { error: { code: "unavailable", message: "Moderation reports are unavailable." } });
          const type = req.query && typeof req.query.type === "string" ? req.query.type : "posts";
          const cursor = req.query && typeof req.query.cursor === "string" ? req.query.cursor : null;
          const limit = req.query && req.query.limit !== undefined ? Number(req.query.limit) : 20;
          return json(res, 200, { data: await listModerationReports({ uid: claims.uid, claims, type, cursor, limit }) });
        }
        const match = path.match(/^\/v1\/staff\/reports\/([^/]+)\/([^/]+)$/);
        if (!match || req.method !== "PATCH") {
          res.set("Allow", "PATCH, OPTIONS");
          return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
        }
        if (!req.body || typeof req.body !== "object" || Array.isArray(req.body) ||
            Object.keys(req.body).some(key => !["status", "note"].includes(key)) ||
            typeof req.body.status !== "string" ||
            (req.body.note !== undefined && typeof req.body.note !== "string")) {
          return json(res, 400, { error: { code: "invalid_request", message: "Provide a status and optional moderation note only." } });
        }
        if (!updateModerationReport) return json(res, 503, { error: { code: "unavailable", message: "Moderation actions are unavailable." } });
        let type, reportId;
        try { type = decodeURIComponent(match[1]); reportId = decodeURIComponent(match[2]); }
        catch (_) { return json(res, 400, { error: { code: "invalid_request", message: "The report path is invalid." } }); }
        return json(res, 200, { data: await updateModerationReport({
          uid: claims.uid, claims, type, reportId, status: req.body.status,
          note: req.body.note === undefined ? "" : req.body.note
        }) });
      } catch (error) {
        if (error instanceof AuthorizationError) {
          const status = error.code === "unauthenticated" ? 401 : error.code === "account_deletion_in_progress" ? 423 : 403;
          return json(res, status, { error: { code: error.code, message: error.message } });
        }
        if (error instanceof ModerationError) {
          const statuses = { invalid_report_type: 400, invalid_limit: 400, invalid_cursor: 400,
            invalid_report_id: 400, invalid_status: 400, invalid_note: 400,
            report_not_found: 404, report_already_processed: 409 };
          return json(res, statuses[error.code] || 400, { error: { code: error.code, message: error.message } });
        }
        console.error("Mobster moderation API request failed.", error);
        return json(res, 500, { error: { code: "internal", message: "The moderation request could not be completed." } });
      }
    }

    const socialRoute = path === "/v1/me/follow-requests" || path === "/v1/me/following" || path === "/v1/me/feed" || path === "/v1/me/blocks" || path === "/v1/me/posts" || path === "/v1/me/notifications" || /^\/v1\/me\/notifications\/[^/]+$/.test(path) || path === "/v1/me/devices" || /^\/v1\/me\/devices\/[^/]+$/.test(path) || path === "/v1/me/notification-preferences" || path === "/v1/discover/users" || path === "/v1/discover/videos" ||
      /^\/v1\/profiles\/[^/]+\/(follow|report)$/.test(path) ||
      /^\/v1\/me\/blocks\/[^/]+$/.test(path) ||
      /^\/v1\/me\/follow-requests\/[^/]+\/(accept|decline)$/.test(path) ||
      /^\/v1\/profiles\/[^/]+\/posts$/.test(path) ||
      /^\/v1\/me\/posts\/[^/]+$/.test(path) ||
      /^\/v1\/posts\/[^/]+\/(report|audio|like|comments)$/.test(path) ||
      /^\/v1\/posts\/[^/]+\/comments\/[^/]+$/.test(path);
    if (socialRoute) {
      const bearer = String(getHeader(req, "Authorization")).match(/^Bearer\s+([^\s]+)$/i);
      if (!bearer) return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      let claims;
      try { claims = await verifyIdToken(bearer[1], true); } catch (_) {
        return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      }
      if (!claims || typeof claims.uid !== "string" || !claims.uid) return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      const accessBlocked = await accountAccessGate(claims.uid, res);
      if (accessBlocked) return accessBlocked;
      const decodeName = (raw) => { try { return decodeURIComponent(raw); } catch (_) { throw new IdentityError("invalid_username", "Invalid username."); } };
      try {
        let postCommentsMatch = path.match(/^\/v1\/posts\/([^/]+)\/comments$/);
        if (postCommentsMatch) {
          const postId = decodeName(postCommentsMatch[1]);
          if (req.method === "GET") {
            if (!listPostComments) return json(res, 503, { error: { code: "unavailable", message: "Post comments are unavailable." } });
            const cursor = req.query && typeof req.query.cursor === "string" ? req.query.cursor : null;
            const limitValue = req.query && req.query.limit !== undefined ? Number(req.query.limit) : 20;
            if (!Number.isInteger(limitValue) || limitValue < 1 || limitValue > 30) return json(res, 400, { error: { code: "invalid_request", message: "Comment page limit must be between 1 and 30." } });
            return json(res, 200, { data: await listPostComments({ uid: claims.uid, postId, cursor, limit: limitValue }) });
          }
          if (req.method === "POST") {
            const body = req.body;
            if (!body || typeof body !== "object" || Array.isArray(body) ||
                Object.keys(body).some(key => !["text", "commentId"].includes(key)) ||
                typeof body.text !== "string" ||
                (body.commentId !== undefined && typeof body.commentId !== "string")) {
              return json(res, 400, { error: { code: "invalid_request", message: "Provide comment text and an optional commentId only." } });
            }
            if (!createPostComment) return json(res, 503, { error: { code: "unavailable", message: "Post comments are unavailable." } });
            return json(res, 201, { data: await createPostComment({
              uid: claims.uid, postId, text: body.text, commentId: body.commentId
            }) });
          }
          res.set("Allow", "GET, POST, OPTIONS");
          return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
        }
        let postCommentMatch = path.match(/^\/v1\/posts\/([^/]+)\/comments\/([^/]+)$/);
        if (postCommentMatch) {
          if (req.method !== "DELETE") { res.set("Allow", "DELETE, OPTIONS"); return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } }); }
          if (req.body !== undefined && req.body !== null &&
              (typeof req.body !== "object" || Array.isArray(req.body) || Object.keys(req.body).length)) {
            return json(res, 400, { error: { code: "invalid_request", message: "Comment deletion does not accept a body." } });
          }
          if (!deletePostComment) return json(res, 503, { error: { code: "unavailable", message: "Comment deletion is unavailable." } });
          return json(res, 200, { data: await deletePostComment({
            uid: claims.uid, postId: decodeName(postCommentMatch[1]), commentId: decodeName(postCommentMatch[2])
          }) });
        }
        let postLikeMatch = path.match(/^\/v1\/posts\/([^/]+)\/like$/);
        if (postLikeMatch) {
          if (!["POST", "DELETE"].includes(req.method)) { res.set("Allow", "POST, DELETE, OPTIONS"); return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } }); }
          if (req.body !== undefined && req.body !== null &&
              (typeof req.body !== "object" || Array.isArray(req.body) || Object.keys(req.body).length)) {
            return json(res, 400, { error: { code: "invalid_request", message: "Post reactions do not accept a request body." } });
          }
          if (!setPostLike) return json(res, 503, { error: { code: "unavailable", message: "Post reactions are unavailable." } });
          return json(res, 200, { data: await setPostLike({
            uid: claims.uid, postId: decodeName(postLikeMatch[1]), liked: req.method === "POST"
          }) });
        }
        let postAudioMatch = path.match(/^\/v1\/posts\/([^/]+)\/audio$/);
        if (postAudioMatch) {
          if (req.method !== "GET") { res.set("Allow", "GET, OPTIONS"); return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } }); }
          if (!getPostAudioUrl) return json(res, 503, { error: { code: "unavailable", message: "Post audio is unavailable." } });
          return json(res, 200, { data: await getPostAudioUrl({
            uid: claims.uid, postId: decodeName(postAudioMatch[1])
          }) });
        }
        let reportPostMatch = path.match(/^\/v1\/posts\/([^/]+)\/report$/);
        if (reportPostMatch) {
          if (req.method !== "POST") { res.set("Allow", "POST, OPTIONS"); return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } }); }
          const body = req.body;
          if (!body || typeof body !== "object" || Array.isArray(body) ||
              Object.keys(body).some(key => !["reason", "details"].includes(key)) ||
              typeof body.reason !== "string" ||
              (body.details !== undefined && typeof body.details !== "string")) {
            return json(res, 400, { error: { code: "invalid_request", message: "Provide a report reason and optional details only." } });
          }
          if (!reportPost) return json(res, 503, { error: { code: "unavailable", message: "Post reporting is unavailable." } });
          return json(res, 202, { data: await reportPost({
            uid: claims.uid, postId: decodeName(reportPostMatch[1]), reason: body.reason,
            details: body.details === undefined ? "" : body.details
          }) });
        }
        if (path === "/v1/me/posts") {
          if (req.method !== "POST") { res.set("Allow", "POST, OPTIONS"); return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } }); }
          const body = req.body;
          if (!body || typeof body !== "object" || Array.isArray(body) ||
              Object.keys(body).some(key => !["type", "text", "title", "artist", "rightsConfirmed", "postId", "mediaPath"].includes(key)) ||
              typeof body.type !== "string" || typeof body.postId !== "string" ||
              (body.text !== undefined && typeof body.text !== "string") ||
              (body.title !== undefined && typeof body.title !== "string") ||
              (body.artist !== undefined && typeof body.artist !== "string") ||
              (body.rightsConfirmed !== undefined && typeof body.rightsConfirmed !== "boolean") ||
              (body.mediaPath !== undefined && typeof body.mediaPath !== "string")) {
            return json(res, 400, { error: { code: "invalid_request", message: "Provide a supported post type, postId, optional text/title/artist metadata, audio rights confirmation and optional audio mediaPath only." } });
          }
          if (!createPost) return json(res, 503, { error: { code: "unavailable", message: "Post publishing is unavailable." } });
          return json(res, 201, { data: await createPost({
            uid: claims.uid, type: body.type, text: body.text === undefined ? "" : body.text,
            title: body.title === undefined ? "" : body.title, artist: body.artist === undefined ? "" : body.artist,
            rightsConfirmed: body.rightsConfirmed === true,
            postId: body.postId, mediaPath: body.mediaPath
          }) });
        }
        let postMatch = path.match(/^\/v1\/me\/posts\/([^/]+)$/);
        if (postMatch) {
          const postId = decodeName(postMatch[1]);
          if (req.method === "GET") {
            if (!getMyPost) return json(res, 503, { error: { code: "unavailable", message: "Post lookup is unavailable." } });
            return json(res, 200, { data: await getMyPost({ uid: claims.uid, postId }) });
          }
          if (req.method !== "DELETE") { res.set("Allow", "GET, DELETE, OPTIONS"); return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } }); }
          if (req.body && typeof req.body === "object" && Object.keys(req.body).length) return json(res, 400, { error: { code: "invalid_request", message: "Deleting a post does not accept a body." } });
          if (!deletePost) return json(res, 503, { error: { code: "unavailable", message: "Post deletion is unavailable." } });
          return json(res, 200, { data: await deletePost({ uid: claims.uid, postId }) });
        }
        postMatch = path.match(/^\/v1\/profiles\/([^/]+)\/posts$/);
        if (postMatch) {
          if (req.method !== "GET") { res.set("Allow", "GET, OPTIONS"); return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } }); }
          if (!listPosts) return json(res, 503, { error: { code: "unavailable", message: "Posts are unavailable." } });
          const cursor = req.query && typeof req.query.cursor === "string" ? req.query.cursor : null;
          const limitValue = req.query && req.query.limit !== undefined ? Number(req.query.limit) : 20;
          const typeValue = req.query && typeof req.query.type === "string" ? req.query.type : undefined;
          if (!Number.isInteger(limitValue) || limitValue < 1 || limitValue > 30) return json(res, 400, { error: { code: "invalid_request", message: "Post page limit must be between 1 and 30." } });
          if (typeValue !== undefined && !["all", "text", "voice", "audio"].includes(typeValue)) return json(res, 400, { error: { code: "invalid_post_filter", message: "Choose all, text, voice or audio posts." } });
          return json(res, 200, { data: await listPosts({
            uid: claims.uid, requestedUsername: decodeName(postMatch[1]), cursor, limit: limitValue,
            ...(typeValue && typeValue !== "all" ? { type: typeValue } : {})
          }) });
        }
        if (path === "/v1/me/feed") {
          if (req.method !== "GET") { res.set("Allow", "GET, OPTIONS"); return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } }); }
          if (!listFollowingPosts) return json(res, 503, { error: { code: "unavailable", message: "The community feed is unavailable." } });
          const cursor = req.query && typeof req.query.cursor === "string" ? req.query.cursor : null;
          const limitValue = req.query && req.query.limit !== undefined ? Number(req.query.limit) : 20;
          const typeValue = req.query && typeof req.query.type === "string" ? req.query.type : undefined;
          if (!Number.isInteger(limitValue) || limitValue < 1 || limitValue > 30) return json(res, 400, { error: { code: "invalid_request", message: "Feed page limit must be between 1 and 30." } });
          if (typeValue !== undefined && !["all", "text", "voice", "audio"].includes(typeValue)) return json(res, 400, { error: { code: "invalid_post_filter", message: "Choose all, text, voice or audio posts." } });
          return json(res, 200, { data: await listFollowingPosts({
            uid: claims.uid, cursor, limit: limitValue,
            ...(typeValue && typeValue !== "all" ? { type: typeValue } : {})
          }) });
        }
        if (path === "/v1/me/following") {
          if (req.method !== "GET") { res.set("Allow", "GET, OPTIONS"); return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } }); }
          if (!listFollowingUsers) return json(res, 503, { error: { code: "unavailable", message: "Following accounts are unavailable." } });
          return json(res, 200, { data: await listFollowingUsers({ uid: claims.uid }) });
        }
        if (path === "/v1/me/blocks") {
          if (req.method !== "GET") { res.set("Allow", "GET, OPTIONS"); return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } }); }
          if (!listBlockedUsers) return json(res, 503, { error: { code: "unavailable", message: "Blocked accounts are unavailable." } });
          return json(res, 200, { data: await listBlockedUsers({ uid: claims.uid }) });
        }



        if (path === "/v1/discover/users") {
          if (req.method !== "GET") {
            res.set("Allow", "GET, OPTIONS");
            return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
          }
          if (!searchDiscoverableUsers) return json(res, 503, { error: { code: "unavailable", message: "User discovery is unavailable." } });
          const query = req.query && typeof req.query.q === "string" ? req.query.q.trim() : "";
          const cursor = req.query && typeof req.query.cursor === "string" ? req.query.cursor : null;
          const limit = req.query && req.query.limit !== undefined ? Number(req.query.limit) : 20;
          if (query.length < 2 || query.length > 80 ||
              !Number.isInteger(limit) || limit < 1 || limit > 30 ||
              (cursor !== null && (!cursor || cursor.length > 256))) {
            return json(res, 400, { error: { code: "invalid_query", message: "Provide a 2–80 character query, a valid cursor and a limit from 1 to 30." } });
          }
          return json(res, 200, { data: await searchDiscoverableUsers({ uid: claims.uid, query, cursor, limit }) });
        }
        if (path === "/v1/discover/videos") {
          if (req.method !== "GET") {
            res.set("Allow", "GET, OPTIONS");
            return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
          }
          if (!searchDiscoverableVideos) {
            return json(res, 503, { error: { code: "unavailable", message: "Video discovery is unavailable." } });
          }
          const query = req.query && typeof req.query.q === "string" ? req.query.q.trim() : "";
          const cursor = req.query && typeof req.query.cursor === "string" ? req.query.cursor : null;
          const limit = req.query && req.query.limit !== undefined ? Number(req.query.limit) : 20;
          if (query.length > 200 || !Number.isInteger(limit) || limit < 1 || limit > 20 ||
              (cursor !== null && (!cursor || cursor.length > 256))) {
            return json(res, 400, { error: { code: "invalid_query", message: "Provide a query of at most 200 characters, a valid cursor and a limit from 1 to 20." } });
          }
          const regionCode = req.query && typeof req.query.region === "string" ? req.query.region : undefined;
          const language = req.query && typeof req.query.lang === "string" ? req.query.lang : undefined;
          try {
            const data = await searchDiscoverableVideos({
              uid: claims.uid, query, cursor, limit, regionCode, language
            });
            return json(res, 200, { data });
          } catch (error) {
            const status = Number.isInteger(error.status) ? error.status
              : String(error.code || "").startsWith("invalid_") ? 400 : 502;
            return json(res, status, {
              error: {
                code: error.code || "discovery_failed",
                message: error.message || "Video discovery could not be completed."
              }
            });
          }
        }
        if (path === "/v1/me/devices") {
          if (req.method !== "POST") {
            res.set("Allow", "POST, OPTIONS");
            return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
          }
          const body = req.body;
          if (!body || typeof body !== "object" || Array.isArray(body) ||
              Object.keys(body).some(key => !["token", "platform"].includes(key)) ||
              typeof body.token !== "string" || typeof body.platform !== "string") {
            return json(res, 400, { error: { code: "invalid_request", message: "Provide a push token and platform only." } });
          }
          if (!registerDevice) return json(res, 503, { error: { code: "unavailable", message: "Device registration is unavailable." } });
          return json(res, 201, { data: await registerDevice({ uid: claims.uid, token: body.token, platform: body.platform }) });
        }
        const deviceMatch = path.match(/^\/v1\/me\/devices\/([^/]+)$/);
        if (deviceMatch) {
          if (req.method !== "DELETE") {
            res.set("Allow", "DELETE, OPTIONS");
            return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
          }
          if (req.body && typeof req.body === "object" && Object.keys(req.body).length) {
            return json(res, 400, { error: { code: "invalid_request", message: "Device removal does not accept a body." } });
          }
          if (!unregisterDevice) return json(res, 503, { error: { code: "unavailable", message: "Device registration is unavailable." } });
          return json(res, 200, { data: await unregisterDevice({ uid: claims.uid, deviceId: decodeName(deviceMatch[1]) }) });
        }
        if (path === "/v1/me/notification-preferences") {
          if (req.method === "GET") {
            if (!getNotificationPreferences) return json(res, 503, { error: { code: "unavailable", message: "Notification preferences are unavailable." } });
            return json(res, 200, { data: await getNotificationPreferences({ uid: claims.uid }) });
          }
          if (req.method === "PATCH") {
            if (!updateNotificationPreferences) return json(res, 503, { error: { code: "unavailable", message: "Notification preferences are unavailable." } });
            return json(res, 200, { data: await updateNotificationPreferences({ uid: claims.uid, patch: req.body }) });
          }
          res.set("Allow", "GET, PATCH, OPTIONS");
          return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
        }
        const notificationIdMatch = path.match(/^\/v1\/me\/notifications\/([^/]+)$/);
        if (path === "/v1/me/notifications") {
          if (req.method !== "GET") {
            res.set("Allow", "GET, OPTIONS");
            return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
          }
          if (!listNotifications) return json(res, 503, { error: { code: "unavailable", message: "Notifications are unavailable." } });
          const cursor = req.query && typeof req.query.cursor === "string" ? req.query.cursor : null;
          const limit = req.query && req.query.limit !== undefined ? Number(req.query.limit) : 20;
          if (!Number.isInteger(limit) || limit < 1 || limit > 50) return json(res, 400, { error: { code: "invalid_limit", message: "Notification page limit must be between 1 and 50." } });
          return json(res, 200, { data: await listNotifications({ uid: claims.uid, cursor, limit }) });
        }
        if (notificationIdMatch) {
          if (!["PATCH", "DELETE"].includes(req.method)) {
            res.set("Allow", "PATCH, DELETE, OPTIONS");
            return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
          }
          let notificationId;
          try { notificationId = decodeName(notificationIdMatch[1]); }
          catch (_) { return json(res, 400, { error: { code: "invalid_request", message: "The notification ID is invalid." } }); }
          if (req.method === "PATCH") {
            if (!req.body || typeof req.body !== "object" || Array.isArray(req.body) ||
                Object.keys(req.body).length !== 1 || typeof req.body.read !== "boolean") {
              return json(res, 400, { error: { code: "invalid_request", message: "Provide only a boolean read field." } });
            }
            if (!markNotificationRead) return json(res, 503, { error: { code: "unavailable", message: "Notifications are unavailable." } });
            return json(res, 200, { data: await markNotificationRead({ uid: claims.uid, notificationId, read: req.body.read }) });
          }
          if (req.body && typeof req.body === "object" && Object.keys(req.body).length) {
            return json(res, 400, { error: { code: "invalid_request", message: "Notification deletion does not accept a body." } });
          }
          if (!deleteNotification) return json(res, 503, { error: { code: "unavailable", message: "Notifications are unavailable." } });
          return json(res, 200, { data: await deleteNotification({ uid: claims.uid, notificationId }) });
        }
        if (path === "/v1/me/follow-requests") {
          if (req.method !== "GET") { res.set("Allow", "GET, OPTIONS"); return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } }); }
          if (!listFollowRequests) return json(res, 503, { error: { code: "unavailable", message: "Follow requests are unavailable." } });
          return json(res, 200, { data: await listFollowRequests({ uid: claims.uid }) });
        }
        let m = path.match(/^\/v1\/profiles\/([^/]+)\/follow$/);
        if (m) {
          if (!["POST", "DELETE"].includes(req.method)) { res.set("Allow", "POST, DELETE, OPTIONS"); return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } }); }
          if (req.body && typeof req.body === "object" && Object.keys(req.body).length) return json(res, 400, { error: { code: "invalid_request", message: "This endpoint does not accept a body." } });
          const action = req.method === "POST" ? followUser : unfollowUser;
          if (!action) return json(res, 503, { error: { code: "unavailable", message: "Follow actions are unavailable." } });
          return json(res, 200, { data: await action({ uid: claims.uid, requestedUsername: decodeName(m[1]) }) });
        }
        m = path.match(/^\/v1\/me\/follow-requests\/([^/]+)\/(accept|decline)$/);
        if (m) {
          if (req.method !== "POST") { res.set("Allow", "POST, OPTIONS"); return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } }); }
          if (req.body && typeof req.body === "object" && Object.keys(req.body).length) return json(res, 400, { error: { code: "invalid_request", message: "This endpoint does not accept a body." } });
          if (!respondToFollowRequest) return json(res, 503, { error: { code: "unavailable", message: "Follow requests are unavailable." } });
          return json(res, 200, { data: await respondToFollowRequest({ uid: claims.uid, requesterUsername: decodeName(m[1]), decision: m[2] }) });
        }
        m = path.match(/^\/v1\/me\/blocks\/([^/]+)$/);
        if (m) {
          if (!["POST", "DELETE"].includes(req.method)) { res.set("Allow", "POST, DELETE, OPTIONS"); return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } }); }
          if (req.body && typeof req.body === "object" && Object.keys(req.body).length) return json(res, 400, { error: { code: "invalid_request", message: "This endpoint does not accept a body." } });
          const action = req.method === "POST" ? blockUser : unblockUser;
          if (!action) return json(res, 503, { error: { code: "unavailable", message: "Block controls are unavailable." } });
          return json(res, 200, { data: await action({ uid: claims.uid, requestedUsername: decodeName(m[1]) }) });
        }
        m = path.match(/^\/v1\/profiles\/([^/]+)\/report$/);
        if (m) {
          if (req.method !== "POST") { res.set("Allow", "POST, OPTIONS"); return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } }); }
          if (!req.body || typeof req.body !== "object" || Array.isArray(req.body) ||
              Object.keys(req.body).some((key) => !["reason", "details"].includes(key)) || typeof req.body.reason !== "string") {
            return json(res, 400, { error: { code: "invalid_request", message: "Provide a reason and optional details only." } });
          }
          if (!reportUser) return json(res, 503, { error: { code: "unavailable", message: "Reporting is unavailable." } });
          return json(res, 202, { data: await reportUser({ uid: claims.uid, requestedUsername: decodeName(m[1]), reason: req.body.reason, details: req.body.details === undefined ? "" : req.body.details }) });
        }
      } catch (error) {
        if (error instanceof IdentityError) {
          const status = { profile_not_found:404, follow_request_not_found:404, interaction_unavailable:404,
            account_deletion_in_progress:423, cannot_follow_self:400, cannot_block_self:400, cannot_report_self:400, invalid_username:400,
            reserved_username:400, invalid_decision:400, invalid_report_reason:400, invalid_report_details:400, invalid_post_type:400, invalid_post_id:400, invalid_post_text:400, invalid_post_media:400, invalid_post_metadata:400, invalid_audio_rights_declaration:400, invalid_post_filter:400, invalid_post_like:400, post_audio_unavailable:404, post_already_exists:409, post_not_found:404, invalid_cursor:400, invalid_limit:400, invalid_notification_state:400, notification_not_found:404, invalid_device_token:400, invalid_device_platform:400, device_not_found:404, invalid_notification_preferences:400, invalid_discovery_query:400 }[error.code] || 400;
          return json(res, status, { error: { code: error.code, message: error.message || "The social action could not be completed." } });
        }
        return json(res, 500, { error: { code: "internal", message: "The request could not be completed." } });
      }
    }

    const creatorPlaybackMatch = path.match(/^\/v1\/creator-media\/([^/]+)\/playback$/);
    if (creatorPlaybackMatch) {
      if (req.method !== "GET") {
        res.set("Allow", "GET, OPTIONS");
        return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
      }
      const authorization = String(getHeader(req, "Authorization"));
      const tokenMatch = authorization.match(/^Bearer\s+([^\s]+)$/i);
      if (!tokenMatch) return json(res, 401, { error: { code: "unauthenticated", message: "Sign in to Mobster first." } });
      let claims;
      try { claims = await verifyIdToken(tokenMatch[1], true); }
      catch (_) { return json(res, 401, { error: { code: "unauthenticated", message: "Your Mobster session is invalid or expired." } }); }
      if (!claims || typeof claims.uid !== "string" || !claims.uid) {
        return json(res, 401, { error: { code: "unauthenticated", message: "Sign in to Mobster first." } });
      }
      const blocked = await accountAccessGate(claims.uid, res);
      if (blocked) return blocked;
      if (!getCreatorMediaPlaybackUrl) return json(res, 503, { error: { code: "unavailable", message: "Video playback is unavailable." } });
      try {
        const data = await getCreatorMediaPlaybackUrl({
          uid: claims.uid, mediaId: decodeURIComponent(creatorPlaybackMatch[1])
        });
        return json(res, 200, { data });
      } catch (error) {
        if (error instanceof CreatorMediaError) {
          const status = error.code === "unauthenticated" ? 401
            : error.code === "account_deletion_in_progress" ? 423
            : error.code === "media_unavailable" ? 503 : 404;
          return json(res, status, { error: { code: error.code, message: error.message } });
        }
        return json(res, 500, { error: { code: "internal", message: "Video playback could not be authorized." } });
      }
    }


    const profileCreatorMediaPrefix = "/v1/profiles/";
    const profileCreatorMediaSuffix = "/creator-media";
    if (path.startsWith(profileCreatorMediaPrefix) && path.endsWith(profileCreatorMediaSuffix)) {
      const encodedProfileUsername = path.slice(profileCreatorMediaPrefix.length, -profileCreatorMediaSuffix.length);
      if (!encodedProfileUsername || encodedProfileUsername.includes("/")) {
        return json(res, 404, { error: { code: "profile_not_found", message: "Profile not found." } });
      }
      let requestedProfileUsername;
      try { requestedProfileUsername = decodeURIComponent(encodedProfileUsername); }
      catch (_) { return json(res, 400, { error: { code: "invalid_username", message: "Profile username is invalid." } }); }
      if (req.method !== "GET") {
        res.set("Allow", "GET, OPTIONS");
        return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
      }
      const authorization = String(getHeader(req, "Authorization"));
      const tokenMatch = authorization.match(/^Bearer\s+([^\s]+)$/i);
      if (!tokenMatch) return json(res, 401, { error: { code: "unauthenticated", message: "Sign in to Mobster first." } });
      let claims;
      try { claims = await verifyIdToken(tokenMatch[1], true); }
      catch (_) { return json(res, 401, { error: { code: "unauthenticated", message: "Your Mobster session is invalid or expired." } }); }
      if (!claims || typeof claims.uid !== "string" || !claims.uid) {
        return json(res, 401, { error: { code: "unauthenticated", message: "Sign in to Mobster first." } });
      }
      const blocked = await accountAccessGate(claims.uid, res);
      if (blocked) return blocked;
      if (!listProfileCreatorMedia) return json(res, 503, { error: { code: "unavailable", message: "Profile videos are unavailable." } });
      try {
        const data = await listProfileCreatorMedia({
          uid: claims.uid, username: requestedProfileUsername,
          cursor: (req.query || {}).cursor || null,
          limit: Number.parseInt(String((req.query || {}).limit || "20"), 10)
        });
        return json(res, 200, { data });
      } catch (error) {
        if (error instanceof CreatorMediaError) {
          const status = error.code === "unauthenticated" ? 401 : error.code === "invalid_cursor" ? 400 : 404;
          return json(res, status, { error: { code: error.code, message: error.message } });
        }
        return json(res, 500, { error: { code: "internal", message: "Profile videos could not be loaded." } });
      }
    }

    if (path === "/v1/discover/creator-media") {
      if (req.method !== "GET") {
        res.set("Allow", "GET, OPTIONS");
        return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
      }
      const authorization = String(getHeader(req, "Authorization"));
      const tokenMatch = authorization.match(/^Bearer\s+([^\s]+)$/i);
      if (!tokenMatch) return json(res, 401, { error: { code: "unauthenticated", message: "Sign in to Mobster first." } });
      let claims;
      try { claims = await verifyIdToken(tokenMatch[1], true); }
      catch (_) { return json(res, 401, { error: { code: "unauthenticated", message: "Your Mobster session is invalid or expired." } }); }
      if (!claims || typeof claims.uid !== "string" || !claims.uid) {
        return json(res, 401, { error: { code: "unauthenticated", message: "Sign in to Mobster first." } });
      }
      const blocked = await accountAccessGate(claims.uid, res);
      if (blocked) return blocked;
      if (!listDiscoverableCreatorMedia) {
        return json(res, 503, { error: { code: "unavailable", message: "Creator media discovery is not available." } });
      }
      try {
        const data = await listDiscoverableCreatorMedia({
          uid: claims.uid,
          cursor: (req.query || {}).cursor || null,
          limit: Number.parseInt(String((req.query || {}).limit || "20"), 10)
        });
        return json(res, 200, { data });
      } catch (error) {
        if (error instanceof CreatorMediaError) {
          const status = error.code === "unauthenticated" ? 401 : error.code === "invalid_cursor" ? 400 : 400;
          return json(res, status, { error: { code: error.code, message: error.message } });
        }
        return json(res, 500, { error: { code: "internal", message: "Creator media discovery could not be completed." } });
      }
    }

    const creatorMediaRoute = path === "/v1/me/creator-media" ||
      /^\/v1\/me\/creator-media\/[^/]+\/complete$/.test(path);
    if (creatorMediaRoute) {
      const authorization = String(getHeader(req, "Authorization"));
      const tokenMatch = authorization.match(/^Bearer\s+([^\s]+)$/i);
      if (!tokenMatch) return json(res, 401, { error: { code: "unauthenticated", message: "Sign in to Mobster first." } });
      let claims;
      try { claims = await verifyIdToken(tokenMatch[1], true); }
      catch (_) { return json(res, 401, { error: { code: "unauthenticated", message: "Your Mobster session is invalid or expired." } }); }
      if (!claims || typeof claims.uid !== "string" || !claims.uid) {
        return json(res, 401, { error: { code: "unauthenticated", message: "Sign in to Mobster first." } });
      }
      const blocked = await accountAccessGate(claims.uid, res);
      if (blocked) return blocked;
      try {
        if (path === "/v1/me/creator-media" && req.method === "POST") {
          if (!createCreatorMedia) return json(res, 503, { error: { code: "unavailable", message: "Creator uploads are not available." } });
          const data = await createCreatorMedia({ uid: claims.uid, input: req.body });
          return json(res, 201, { data });
        }
        if (path === "/v1/me/creator-media" && req.method === "GET") {
          if (!listMyCreatorMedia) return json(res, 503, { error: { code: "unavailable", message: "Creator uploads are not available." } });
          const data = await listMyCreatorMedia({
            uid: claims.uid,
            limit: Number.parseInt(String((req.query || {}).limit || "50"), 10)
          });
          return json(res, 200, { data });
        }
        const completeMatch = path.match(/^\/v1\/me\/creator-media\/([^/]+)\/complete$/);
        if (completeMatch && req.method === "POST") {
          if (!markCreatorMediaUploaded) return json(res, 503, { error: { code: "unavailable", message: "Upload verification is not available." } });
          if (req.body && typeof req.body === "object" && Object.keys(req.body).length) {
            return json(res, 400, { error: { code: "invalid_request", message: "Upload completion does not accept client-supplied metadata." } });
          }
          const data = await markCreatorMediaUploaded({ uid: claims.uid, mediaId: decodeURIComponent(completeMatch[1]) });
          return json(res, 200, { data });
        }
        res.set("Allow", path === "/v1/me/creator-media" ? "GET, POST, OPTIONS" : "POST, OPTIONS");
        return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
      } catch (error) {
        if (error instanceof CreatorMediaError) {
          const status = error.code === "media_not_found" || error.code === "upload_not_found" ? 404
            : error.code === "unauthenticated" ? 401
            : error.code === "account_deletion_in_progress" ? 423
            : error.code === "upload_verification_failed" ? 422 : 400;
          return json(res, status, { error: { code: error.code, message: error.message } });
        }
        return json(res, 500, { error: { code: "internal", message: "The creator media request could not be completed." } });
      }
    }

    const publicProfileMatch = path.match(/^\/v1\/profiles\/([^/]+)$/);
    if (publicProfileMatch) {
      if (req.method !== "GET") {
        res.set("Allow", "GET, OPTIONS");
        return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
      }
      if (!getPublicProfileByUsername) {
        return json(res, 503, { error: { code: "unavailable", message: "Profile lookup is unavailable." } });
      }
      try {
        let viewerUid;
        const authorization = String(getHeader(req, "Authorization"));
        if (authorization) {
          const tokenMatch = authorization.match(/^Bearer\s+([^\s]+)$/i);
          if (!tokenMatch) return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
          let claims;
          try { claims = await verifyIdToken(tokenMatch[1], true); }
          catch (_) { return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } }); }
          if (!claims || typeof claims.uid !== "string" || !claims.uid) return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
          const accessBlocked = await accountAccessGate(claims.uid, res);
          if (accessBlocked) return accessBlocked;
          viewerUid = claims.uid;
        }
        const username = decodeURIComponent(publicProfileMatch[1]);
        const profile = await getPublicProfileByUsername({ requestedUsername: username, viewerUid });
        return json(res, 200, { data: profile });
      } catch (error) {
        if (error instanceof IdentityError) {
          const status = error.code === "profile_not_found" ? 404
            : error.code === "account_deletion_in_progress" ? 423 : 400;
          return json(res, status, { error: { code: error.code, message: error.message } });
        }
        return json(res, 500, { error: { code: "internal", message: "The request could not be completed." } });
      }
    }

    if ([API_PREFIX + "/me", API_PREFIX + "/me/account-profile", API_PREFIX + "/me/username", API_PREFIX + "/me/profile", API_PREFIX + "/me/profile-picture"].includes(path)) {
      const isAccountProfileRoute = path.endsWith("/account-profile");
      const isUsernameRoute = path.endsWith("/username");
      const isProfilePictureRoute = path.endsWith("/profile-picture");
      const isProfileRoute = path.endsWith("/profile") && !isProfilePictureRoute;
      const allowedMethod = (isUsernameRoute || isAccountProfileRoute) ? "POST" : (isProfileRoute ? null : "GET");
      const methodAllowed = isProfileRoute ? ["GET", "PATCH"].includes(req.method)
        : isProfilePictureRoute ? ["PUT", "DELETE"].includes(req.method)
        : req.method === allowedMethod;
      if (!methodAllowed) {
        const allow = isProfileRoute ? "GET, PATCH, OPTIONS"
          : isProfilePictureRoute ? "PUT, DELETE, OPTIONS" : allowedMethod + ", OPTIONS";
        res.set("Allow", allow);
        return json(res, 405, { error: { code: "method_not_allowed", message: "Method not allowed." } });
      }

      const authorization = String(getHeader(req, "Authorization"));
      const match = authorization.match(/^Bearer\s+([^\s]+)$/i);
      if (!match) {
        return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      }

      let claims;
      try {
        claims = await verifyIdToken(match[1], true);
      } catch (_) {
        return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      }
      if (!claims || typeof claims.uid !== "string" || !claims.uid) {
        return json(res, 401, { error: { code: "unauthenticated", message: "A valid Mobster access token is required." } });
      }
      const accessBlocked = await accountAccessGate(claims.uid, res);
      if (accessBlocked) return accessBlocked;

      if (isAccountProfileRoute) {
        if (!syncPrivateAccountProfile) return json(res, 503, { error: { code: "unavailable", message: "Account profile sync is unavailable." } });
        if (req.body && typeof req.body === "object" && Object.keys(req.body).length) return json(res, 400, { error: { code: "invalid_request", message: "This endpoint does not accept a body; account fields are taken from the verified identity token." } });
        try {
          const result = await syncPrivateAccountProfile({ uid: claims.uid, claims });
          return json(res, 200, { data: result });
        } catch (_) {
          return json(res, 500, { error: { code: "internal", message: "The private account profile could not be synchronized." } });
        }
      }

      if (isProfilePictureRoute) {
        if (!setProfilePicture) return json(res, 503, { error: { code: "unavailable", message: "Profile-picture storage is unavailable." } });
        let objectPath = null;
        if (req.method === "PUT") {
          if (!req.body || typeof req.body !== "object" || Array.isArray(req.body) ||
              Object.keys(req.body).length !== 1 || typeof req.body.objectPath !== "string") {
            return json(res, 400, { error: { code: "invalid_request", message: "Provide only the uploaded objectPath." } });
          }
          objectPath = req.body.objectPath;
        } else if (req.body && typeof req.body === "object" && Object.keys(req.body).length) {
          return json(res, 400, { error: { code: "invalid_request", message: "Removing a profile picture does not accept a body." } });
        }
        try {
          const result = await setProfilePicture({ uid: claims.uid, objectPath });
          return json(res, 200, { data: result });
        } catch (error) {
          if (error instanceof IdentityError) {
            const status = error.code === "profile_not_found" ? 404
              : error.code === "unauthenticated" ? 401
              : error.code === "profile_picture_unavailable" ? 503
              : error.code === "account_deletion_in_progress" ? 423 : 400;
            return json(res, status, { error: { code: error.code, message: error.message } });
          }
          return json(res, 500, { error: { code: "internal", message: "The profile picture could not be updated." } });
        }
      }

      if (!isUsernameRoute && !isProfileRoute) {
        return json(res, 200, { data: { principalId: claims.uid, authenticated: true } });
      }

      if (isProfileRoute && req.method === "GET") {
        if (!getCurrentPublicProfile) {
          return json(res, 503, { error: { code: "unavailable", message: "Profile retrieval is unavailable." } });
        }
        try {
          const result = await getCurrentPublicProfile({ uid: claims.uid });
          return json(res, 200, { data: result });
        } catch (error) {
          if (error instanceof IdentityError) {
            return json(res, error.code === "profile_not_found" ? 404 : 400,
              { error: { code: error.code, message: error.message } });
          }
          return json(res, 500, { error: { code: "internal", message: "The request could not be completed." } });
        }
      }

      if (isProfileRoute && req.method === "PATCH") {
        const allowedProfileFields = new Set(["displayName", "bio", "visibility", "discoverable"]);
        if (!updatePublicProfile || !req.body || typeof req.body !== "object" ||
            Array.isArray(req.body) || Object.keys(req.body).length === 0 ||
            Object.keys(req.body).some((key) => !allowedProfileFields.has(key))) {
          return json(res, 400, { error: { code: "invalid_request", message: "Only displayName, bio, visibility, and discoverable may be changed." } });
        }
        try {
          const result = await updatePublicProfile({ uid: claims.uid, patch: req.body });
          return json(res, 200, { data: result });
        } catch (error) {
          if (error instanceof IdentityError) {
            const statuses = { profile_not_found: 404, invalid_profile: 400, invalid_display_name: 400,
              invalid_bio: 400, invalid_visibility: 400, invalid_discoverability: 400,
            account_deletion_in_progress: 423 };
            return json(res, statuses[error.code] || 400, {
              error: { code: error.code, message: error.message || "The profile could not be updated." }
            });
          }
          return json(res, 500, { error: { code: "internal", message: "The request could not be completed." } });
        }
      }

      if (!claimUsername || !req.body || typeof req.body !== "object" ||
          Array.isArray(req.body) || Object.keys(req.body).some((key) => key !== "username") ||
          typeof req.body.username !== "string") {
        return json(res, 400, { error: { code: "invalid_request", message: "Provide only a username field." } });
      }

      try {
        const result = await claimUsername({ uid: claims.uid, requestedUsername: req.body.username });
        return json(res, 200, { data: result });
      } catch (error) {
        if (error instanceof IdentityError) {
          const statuses = {
            invalid_username: 400,
            reserved_username: 400,
            username_taken: 409,
            username_change_cooldown: 429,
            profile_not_found: 404,
            unauthenticated: 401,
            account_deletion_in_progress: 423
          };
          const status = statuses[error.code] || 400;
          return json(res, status, {
            error: {
              code: error.code,
              message: error.message || "The username could not be saved."
            }
          });
        }
        return json(res, 500, { error: { code: "internal", message: "The request could not be completed." } });
      }
    }

    return json(res, 404, { error: { code: "not_found", message: "Route not found." } });
  };
}

module.exports = { createApiHandler };
