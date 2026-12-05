const crypto = require("node:crypto");

const USERNAME_PATTERN = /^[a-z0-9][a-z0-9_]{1,18}[a-z0-9]$/;
const EMAIL_MAX = 254;
const SCRYPT_OPTIONS = { N: 16384, r: 8, p: 1, maxmem: 64 * 1024 * 1024 };
const RATE_WINDOW_MS = 15 * 60 * 1000;
const RATE_LIMIT = 8;

class VerifiedEmailAuthError extends Error {
  constructor(code, message) {
    super(message);
    this.name = "VerifiedEmailAuthError";
    this.code = code;
  }
}

function normalizeUsername(value) {
  if (typeof value !== "string") throw new VerifiedEmailAuthError("invalid_username", "Enter a valid username and password.");
  const username = value.trim().replace(/^@/, "").toLowerCase();
  if (!USERNAME_PATTERN.test(username)) throw new VerifiedEmailAuthError("invalid_username", "Enter a valid username and password.");
  return username;
}

function normalizeEmail(value) {
  if (typeof value !== "string") throw new VerifiedEmailAuthError("invalid_email", "Enter a valid email address.");
  const email = value.trim().toLowerCase();
  if (email.length > EMAIL_MAX || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
    throw new VerifiedEmailAuthError("invalid_email", "Enter a valid email address.");
  }
  return email;
}

function digest(value) {
  return crypto.createHash("sha256").update(value).digest("hex");
}

function derivePassword(password, salt) {
  return new Promise((resolve, reject) => {
    crypto.scrypt(password, salt, 64, SCRYPT_OPTIONS, (error, key) => {
      if (error) reject(error);
      else resolve(key.toString("hex"));
    });
  });
}

function validPassword(password) {
  return typeof password === "string" && password.length >= 10 &&
    password.length <= 128 && !/[\u0000-\u001f\u007f]/.test(password);
}

function createVerifiedEmailAuthService({ db, auth, emailDigestKey, clock = () => Date.now() }) {
  if (!db || !auth) throw new Error("Firestore and Firebase Auth are required.");
  const getEmailDigestKey = () => typeof emailDigestKey === "function" ? emailDigestKey() : emailDigestKey;
  const digestEmail = value => {
    const key = getEmailDigestKey();
    if (typeof key !== "string" || key.length < 32) {
      throw new Error("MOBSTER_CONTACT_EMAIL_HMAC_KEY must be configured with at least 32 characters.");
    }
    return crypto.createHmac("sha256", key).update(value).digest("hex");
  };

  async function bindVerifiedContactEmail({ uid, email, emailVerified }) {
    if (emailVerified !== true) throw new VerifiedEmailAuthError("email_not_verified", "Verify your email address before adding it to your account.");
    const normalizedEmail = normalizeEmail(email);
    const emailKey = digestEmail(normalizedEmail);
    const contactRef = db.collection("users").doc(uid).collection("private").doc("contact");
    const reservationRef = db.collection("contactEmailReservations").doc(emailKey);
    await db.runTransaction(async tx => {
      const [contactSnap, reservationSnap] = await Promise.all([tx.get(contactRef), tx.get(reservationRef)]);
      if (reservationSnap.exists && reservationSnap.data().uid !== uid) {
        throw new VerifiedEmailAuthError("email_in_use", "This email address is already associated with another Mobster account.");
      }
      const previousKey = contactSnap.exists ? contactSnap.data().emailKey : null;
      if (previousKey && previousKey !== emailKey) {
        const previousRef = db.collection("contactEmailReservations").doc(previousKey);
        const previous = await tx.get(previousRef);
        if (previous.exists && previous.data().uid === uid) tx.delete(previousRef);
      }
      tx.set(reservationRef, { uid, createdAt: contactSnap.exists && contactSnap.data().createdAt ? contactSnap.data().createdAt : new Date(clock()) });
      tx.set(contactRef, {
        email: normalizedEmail,
        emailKey,
        verifiedAt: new Date(clock()),
        schemaVersion: 1,
        updatedAt: new Date(clock())
      });
    });
    return { email: normalizedEmail, verified: true };
  }

  async function getContactEmail({ uid }) {
    const snap = await db.collection("users").doc(uid).collection("private").doc("contact").get();
    if (!snap.exists) return { email: null, verified: false, verifiedAt: null };
    const data = snap.data();
    return {
      email: typeof data.email === "string" ? data.email : null,
      verified: Boolean(data.verifiedAt && data.emailKey),
      verifiedAt: data.verifiedAt && typeof data.verifiedAt.toDate === "function"
        ? data.verifiedAt.toDate().toISOString() : null
    };
  }

  async function enrollUsernamePassword({ uid, username: rawUsername, password, verifiedEmail }) {
    const username = normalizeUsername(rawUsername);
    const normalizedVerifiedEmail = normalizeEmail(verifiedEmail);
    if (!validPassword(password)) throw new VerifiedEmailAuthError("weak_password", "Use a password between 10 and 128 characters.");
    const reservationRef = db.collection("usernameReservations").doc(username);
    const credentialRef = db.collection("usernameLoginCredentials").doc(uid);
    const usernameCredentialRef = db.collection("usernameLoginIndex").doc(username);
    const contactRef = db.collection("users").doc(uid).collection("private").doc("contact");
    const [reservation, contact] = await Promise.all([reservationRef.get(), contactRef.get()]);
    if (!reservation.exists || reservation.data().uid !== uid) {
      throw new VerifiedEmailAuthError("username_mismatch", "Your username could not be verified. Refresh your profile and try again.");
    }
    if (!contact.exists || !contact.data().emailKey || !contact.data().verifiedAt ||
        normalizedVerifiedEmail !== contact.data().email) {
      throw new VerifiedEmailAuthError("verified_email_required", "Refresh your verified contact email before setting up username and password sign-in.");
    }
    const salt = crypto.randomBytes(16).toString("hex");
    const passwordHash = await derivePassword(password, salt);
    await db.runTransaction(async tx => {
      const [currentReservation, currentContact, currentIndex, currentCredential] = await Promise.all([
        tx.get(reservationRef), tx.get(contactRef), tx.get(usernameCredentialRef), tx.get(credentialRef)
      ]);
      if (!currentReservation.exists || currentReservation.data().uid !== uid ||
          !currentContact.exists || !currentContact.data().verifiedAt ||
          currentContact.data().email !== normalizedVerifiedEmail) {
        throw new VerifiedEmailAuthError("account_changed", "Your account details changed. Refresh and try again.");
      }
      if (currentIndex.exists && currentIndex.data().uid !== uid) {
        throw new VerifiedEmailAuthError("username_unavailable", "That username is not available for password sign-in.");
      }
      const previousUsername = currentCredential.exists ? currentCredential.data().username : null;
      const previousIndexRef = previousUsername && previousUsername !== username
        ? db.collection("usernameLoginIndex").doc(previousUsername) : null;
      const previousIndex = previousIndexRef ? await tx.get(previousIndexRef) : null;
      if (previousIndex && previousIndex.exists && previousIndex.data().uid === uid) {
        tx.delete(previousIndexRef);
      }
      tx.set(credentialRef, {
        username,
        salt,
        passwordHash,
        algorithm: "scrypt",
        parameters: { N: SCRYPT_OPTIONS.N, r: SCRYPT_OPTIONS.r, p: SCRYPT_OPTIONS.p, keyLength: 64 },
        version: 1,
        updatedAt: new Date(clock())
      });
      tx.set(usernameCredentialRef, { uid, updatedAt: new Date(clock()) });
    });
    return { username, enrolled: true };
  }

  async function consumeLoginAttempt(username, clientAddress, uid) {
    const address = String(clientAddress || "unknown").slice(0, 128);
    const buckets = [
      { key: digest(username + "|" + address), uid: uid || null },
      { key: digest("username|" + username), uid: uid || null },
      { key: digest("ip|" + address), uid: null }
    ];
    const refs = buckets.map(bucket => db.collection("usernameLoginRateLimits").doc(bucket.key));
    const now = clock();
    return db.runTransaction(async tx => {
      const snapshots = await Promise.all(refs.map(ref => tx.get(ref)));
      const states = snapshots.map(snap => {
        const data = snap.exists ? snap.data() : {};
        const active = Number(data.windowStartedAt || 0) > now - RATE_WINDOW_MS;
        return { count: active ? Number(data.count || 0) : 0, startedAt: active ? data.windowStartedAt : now };
      });
      if (states.some(state => state.count >= RATE_LIMIT)) return false;
      refs.forEach((ref, index) => tx.set(ref, {
        count: states[index].count + 1,
        windowStartedAt: states[index].startedAt,
        uid: buckets[index].uid,
        expiresAt: new Date(now + RATE_WINDOW_MS)
      }));
      return true;
    });
  }

  async function exchangeUsernamePassword({ username: rawUsername, password, clientAddress = "unknown" }) {
    let username;
    try { username = normalizeUsername(rawUsername); } catch (_) {
      throw new VerifiedEmailAuthError("invalid_credentials", "Username or password is incorrect.");
    }
    if (typeof password !== "string" || password.length > 128 || !password.length) {
      throw new VerifiedEmailAuthError("invalid_credentials", "Username or password is incorrect.");
    }
    const indexSnap = await db.collection("usernameLoginIndex").doc(username).get();
    const uid = indexSnap.exists && typeof indexSnap.data().uid === "string" ? indexSnap.data().uid : null;
    const allowed = await consumeLoginAttempt(username, clientAddress, uid);
    if (!allowed) throw new VerifiedEmailAuthError("rate_limited", "Too many sign-in attempts. Wait a while and try again.");
    if (!uid) throw new VerifiedEmailAuthError("invalid_credentials", "Username or password is incorrect.");
    const [reservationSnap, credentialSnap] = await Promise.all([
      db.collection("usernameReservations").doc(username).get(),
      db.collection("usernameLoginCredentials").doc(uid).get()
    ]);
    if (!reservationSnap.exists || reservationSnap.data().uid !== uid ||
        !credentialSnap.exists || credentialSnap.data().username !== username) {
      throw new VerifiedEmailAuthError("invalid_credentials", "Username or password is incorrect.");
    }
    const record = credentialSnap.data();
    const candidate = await derivePassword(password, record.salt);
    const expected = Buffer.from(String(record.passwordHash || ""), "hex");
    const actual = Buffer.from(candidate, "hex");
    if (expected.length !== actual.length || !crypto.timingSafeEqual(expected, actual)) {
      throw new VerifiedEmailAuthError("invalid_credentials", "Username or password is incorrect.");
    }
    const deletion = await db.collection("accountDeletionJobs").doc(uid).get();
    if (deletion.exists && (
      deletion.data().status !== "retryable" || deletion.data().recoveryFailed === true
    )) throw new VerifiedEmailAuthError("invalid_credentials", "Username or password is incorrect.");
    const user = await auth.getUser(uid);
    if (user.disabled || user.emailVerified !== true || typeof user.email !== "string") {
      throw new VerifiedEmailAuthError("invalid_credentials", "Username or password is incorrect.");
    }
    // Return the Firebase email only after the username and scrypt password have
    // both been verified. Android then uses Firebase's native email/password
    // sign-in, which preserves its normal MFA challenge and resolver behavior.
    const contact = await db.collection("users").doc(uid).collection("private").doc("contact").get();
    if (!contact.exists || !contact.data().verifiedAt ||
        contact.data().email !== normalizeEmail(user.email)) {
      throw new VerifiedEmailAuthError("invalid_credentials", "Username or password is incorrect.");
    }
    return { email: contact.data().email };
  }


  async function getUsernamePasswordStatus({ uid }) {
    const snap = await db.collection("usernameLoginCredentials").doc(uid).get();
    if (!snap.exists) return { enrolled: false, username: null };
    return {
      enrolled: true,
      username: typeof snap.data().username === "string" ? snap.data().username : null
    };
  }

  async function updateUsernamePassword({ uid, password }) {
    if (!validPassword(password)) throw new VerifiedEmailAuthError("weak_password", "Use a password between 10 and 128 characters.");
    const credentialRef = db.collection("usernameLoginCredentials").doc(uid);
    const current = await credentialRef.get();
    if (!current.exists) return { updated: false, enrolled: false };
    const salt = crypto.randomBytes(16).toString("hex");
    const passwordHash = await derivePassword(password, salt);
    await credentialRef.set({
      salt, passwordHash, algorithm: "scrypt",
      parameters: { N: SCRYPT_OPTIONS.N, r: SCRYPT_OPTIONS.r, p: SCRYPT_OPTIONS.p, keyLength: 64 },
      version: 1, updatedAt: new Date(clock())
    }, { merge: true });
    return { updated: true, enrolled: true };
  }

  async function removeAccountAuthData({ uid }) {
    const contactRef = db.collection("users").doc(uid).collection("private").doc("contact");
    const credentialRef = db.collection("usernameLoginCredentials").doc(uid);
    const credentialSnap = await credentialRef.get();
    const contactSnap = await contactRef.get();
    const batch = db.batch();
    if (credentialSnap.exists && credentialSnap.data().username) {
      batch.delete(db.collection("usernameLoginIndex").doc(credentialSnap.data().username));
    }
    if (contactSnap.exists && contactSnap.data().emailKey) {
      const reservationRef = db.collection("contactEmailReservations").doc(contactSnap.data().emailKey);
      const reservation = await reservationRef.get();
      if (reservation.exists && reservation.data().uid === uid) batch.delete(reservationRef);
    }
    batch.delete(credentialRef);
    batch.delete(contactRef);
    await batch.commit();
    return { removed: true };
  }

  return { bindVerifiedContactEmail, getContactEmail, enrollUsernamePassword, getUsernamePasswordStatus, exchangeUsernamePassword, updateUsernamePassword, removeAccountAuthData };
}

module.exports = { VerifiedEmailAuthError, createVerifiedEmailAuthService, normalizeUsername, normalizeEmail };
