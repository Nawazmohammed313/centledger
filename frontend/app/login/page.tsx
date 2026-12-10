"use client";

import { useState } from "react";
import { useRouter } from "next/navigation";
import { completeMfa, decodeJwt, enrollMfa, login, setToken, verifyMfa } from "@/lib/auth";
import { SEEDED_TENANTS } from "@/lib/types";

/**
 * Sign-in. Two ways in:
 *
 * 1. **Demo login (local only)** — username + password against the
 *    API's demo issuer (`POST /auth/demo/login`). The tenant and
 *    roles come from the user record, never from this form. When the
 *    user has TOTP enrolled, login answers `mfaRequired` and the
 *    second step completes it. Demo users (passwords are the
 *    documented local-demo defaults — see SECURITY.md):
 *    demo-owner (OWNER, acme), demo-admin (ADMIN, acme),
 *    demo-member (MEMBER, globex), demo-reader (READ_ONLY, acme).
 * 2. **Paste a JWT** — for a token issued by a real IdP (or the test
 *    profile). The UI decodes it client-side, checks it has a
 *    `tenant_id` claim and is not expired, and stores it in
 *    sessionStorage. Never paste a production token into a shared
 *    machine. A pasted token has no refresh token, so it cannot be
 *    refreshed — sign in again when it expires.
 */
export default function LoginPage() {
  const router = useRouter();
  const [username, setUsername] = useState("demo-owner");
  const [password, setPassword] = useState("");
  const [code, setCode] = useState("");
  const [challengeToken, setChallengeToken] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [claims, setClaims] = useState<ReturnType<typeof decodeJwt>>(null);

  // Paste-a-JWT fallback.
  const [pasted, setPasted] = useState("");
  const [pasteError, setPasteError] = useState<string | null>(null);

  // MFA setup (for the signed-in user).
  const [mfaEnrolled, setMfaEnrolled] = useState<boolean | null>(null);
  const [mfaSecret, setMfaSecret] = useState<{ secret: string; otpauthUri: string } | null>(null);
  const [mfaMessage, setMfaMessage] = useState<string | null>(null);

  async function signIn(e: React.FormEvent) {
    e.preventDefault();
    setError(null);
    const result = await login(username.trim(), password);
    if (!result.ok) {
      setError(result.error ?? "Sign-in failed.");
      return;
    }
    if (result.mfaRequired && result.challengeToken) {
      setChallengeToken(result.challengeToken);
      return;
    }
    router.push("/");
  }

  async function submitMfa(e: React.FormEvent) {
    e.preventDefault();
    if (!challengeToken) return;
    setError(null);
    const result = await completeMfa(challengeToken, code.trim());
    if (!result.ok) {
      setError(result.error ?? "Verification failed.");
      return;
    }
    router.push("/");
  }

  function signInWithPastedToken(e: React.FormEvent) {
    e.preventDefault();
    setPasteError(null);
    const decoded = decodeJwt(pasted.trim());
    if (!decoded) {
      setPasteError("That does not look like a JWT (expected header.payload.signature).");
      return;
    }
    if (!decoded.tenant_id) {
      setPasteError(
        "This token has no tenant_id claim, so the API cannot scope any request. Get a token for a tenant.",
      );
      return;
    }
    if (decoded.exp && decoded.exp * 1000 <= Date.now()) {
      setPasteError("This token is expired.");
      return;
    }
    setClaims(decoded);
    setToken(pasted.trim());
    router.push("/");
  }

  async function startEnrol() {
    setMfaMessage(null);
    const enrolled = await enrollMfa();
    if (!enrolled) {
      setMfaMessage("Could not start MFA enrolment — sign in first.");
      return;
    }
    setMfaSecret(enrolled);
  }

  async function confirmEnrol(e: React.FormEvent) {
    e.preventDefault();
    setMfaMessage(null);
    const ok = await verifyMfa(code.trim());
    setMfaMessage(
      ok
        ? "MFA enrolled. Sign-in will now ask for a code."
        : "That code did not match — try again.",
    );
    if (ok) setMfaEnrolled(true);
  }

  const tenant = SEEDED_TENANTS.find((t) => t.id === claims?.tenant_id);

  const demoUsers = [
    { user: "demo-owner", roles: "OWNER", tenant: "acme-demo", password: "Demo-Owner-2026!" },
    { user: "demo-admin", roles: "ADMIN", tenant: "acme-demo", password: "Demo-Admin-2026!" },
    { user: "demo-member", roles: "MEMBER", tenant: "globex-demo", password: "Demo-Member-2026!" },
    { user: "demo-reader", roles: "READ_ONLY", tenant: "acme-demo", password: "Demo-Reader-2026!" },
  ];

  return (
    <div className="mx-auto max-w-xl">
      <h1 className="text-2xl font-bold">Sign in</h1>
      <p className="mt-1 text-sm text-slate-400">
        Demo issuer (local only), or paste a JWT from your identity provider below. The tenant and
        roles come from the token&apos;s claims — you cannot sign in as a tenant or role you were
        not given.
      </p>

      {challengeToken ? (
        <form onSubmit={submitMfa} className="mt-4 rounded-lg border border-slate-700/60 bg-slate-800 p-4">
          <h2 className="font-semibold">Two-factor verification</h2>
          <p className="mt-1 text-sm text-slate-300">
            This account has TOTP enabled. Enter the 6-digit code from your authenticator app.
          </p>
          <label className="mt-3 block text-sm text-slate-300">
            Verification code
            <input
              value={code}
              onChange={(e) => setCode(e.target.value)}
              required
              inputMode="numeric"
              autoComplete="one-time-code"
              placeholder="123456"
              className="mt-1 w-full rounded-md border border-slate-600 px-3 py-1.5 font-mono text-sm"
            />
          </label>
          <button
            type="submit"
            className="mt-3 rounded-md bg-indigo-600 px-3 py-1.5 text-sm font-medium text-white hover:bg-indigo-700"
          >
            Verify and sign in
          </button>
          {error ? (
            <p role="alert" className="mt-3 text-sm text-red-300">
              {error}
            </p>
          ) : null}
        </form>
      ) : (
        <form onSubmit={signIn} className="mt-4 rounded-lg border border-slate-700/60 bg-slate-800 p-4">
          <label className="block text-sm text-slate-300">
            Username
            <input
              value={username}
              onChange={(e) => setUsername(e.target.value)}
              required
              autoComplete="username"
              className="mt-1 w-full rounded-md border border-slate-600 px-3 py-1.5 text-sm"
            />
          </label>
          <label className="mt-3 block text-sm text-slate-300">
            Password
            <input
              type="password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              required
              autoComplete="current-password"
              placeholder="Demo password for this user"
              className="mt-1 w-full rounded-md border border-slate-600 px-3 py-1.5 text-sm"
            />
          </label>
          <button
            type="submit"
            className="mt-3 rounded-md bg-indigo-600 px-3 py-1.5 text-sm font-medium text-white hover:bg-indigo-700"
          >
            Sign in
          </button>
          {error ? (
            <p role="alert" className="mt-3 text-sm text-red-300">
              {error}
            </p>
          ) : null}
        </form>
      )}

      <div className="mt-4 rounded-lg border border-slate-700/60 bg-slate-800 p-4 text-sm text-slate-300">
        <h2 className="font-semibold">Demo users</h2>
        <ul className="mt-2 list-disc pl-5">
          {demoUsers.map((u) => (
            <li key={u.user}>
              <code>{u.user}</code> — {u.roles} — {u.tenant} — password <code>{u.password}</code>
            </li>
          ))}
        </ul>
        <p className="mt-2 text-xs text-slate-500">
          Local demo only. Change the passwords via the DEMO_PASSWORD_* environment variables;
          disable demo login entirely outside local use (see SECURITY.md). demo-member is on
          globex-demo so cross-tenant behaviour is visible: its token cannot see acme-demo data.
        </p>
      </div>

      <form
        onSubmit={signInWithPastedToken}
        className="mt-4 rounded-lg border border-slate-700/60 bg-slate-800 p-4"
      >
        <h2 className="font-semibold">Or sign in with a JWT</h2>
        <p className="mt-1 text-sm text-slate-300">
          Paste a bearer token from your identity provider. The API validates the signature against{" "}
          <code>JWT_JWK_SET_URI</code> (or the demo issuer&apos;s JWKS).
        </p>
        <label className="mt-3 block text-sm text-slate-300">
          JWT (Bearer token)
          <textarea
            value={pasted}
            onChange={(e) => setPasted(e.target.value)}
            required
            rows={5}
            autoComplete="off"
            spellCheck={false}
            placeholder="eyJhbGciOi…"
            className="mt-1 w-full rounded-md border border-slate-600 px-3 py-1.5 font-mono text-xs"
          />
        </label>
        <button
          type="submit"
          className="mt-3 rounded-md bg-indigo-600 px-3 py-1.5 text-sm font-medium text-white hover:bg-indigo-700"
        >
          Sign in with this token
        </button>
        {pasteError ? (
          <p role="alert" className="mt-3 text-sm text-red-300">
            {pasteError}
          </p>
        ) : null}
        {claims ? (
          <div
            role="status"
            className="mt-3 rounded-lg border border-emerald-800/60 bg-emerald-950/50 p-3 text-sm text-emerald-200"
          >
            <p className="font-semibold">Signed in.</p>
            <p>Tenant: {tenant ? `${tenant.name} (${tenant.slug})` : claims.tenant_id}</p>
            <p>
              Roles:{" "}
              {Array.isArray(claims.roles)
                ? claims.roles.join(", ")
                : typeof claims.scope === "string"
                  ? claims.scope
                  : "none in token"}
            </p>
            {claims.exp ? <p>Expires: {new Date(claims.exp * 1000).toISOString()}</p> : null}
          </div>
        ) : null}
      </form>

      <div className="mt-4 rounded-lg border border-slate-700/60 bg-slate-800 p-4 text-sm text-slate-300">
        <h2 className="font-semibold">Demo tenants (seed data)</h2>
        <ul className="mt-2 list-disc pl-5">
          {SEEDED_TENANTS.map((t) => (
            <li key={t.id}>
              {t.name} — <code className="text-xs">{t.id}</code>
            </li>
          ))}
        </ul>
      </div>

      <div className="mt-4 rounded-lg border border-slate-700/60 bg-slate-800 p-4 text-sm text-slate-300">
        <h2 className="font-semibold">MFA setup (TOTP)</h2>
        <p className="mt-1">
          {mfaEnrolled === null
            ? "Sign in first, then enrol here."
            : mfaEnrolled
              ? "MFA is enrolled for this account — sign-in asks for a code."
              : "MFA is not enrolled for this account."}
        </p>
        <button
          onClick={startEnrol}
          className="mt-3 rounded-md border border-slate-600 bg-slate-800 px-3 py-1.5 text-sm hover:bg-slate-700/60"
        >
          Enrol TOTP (show secret)
        </button>
        {mfaSecret ? (
          <div className="mt-3 rounded-lg border border-amber-800/60 bg-amber-950/50 p-3">
            <p className="font-mono text-xs break-all">Secret: {mfaSecret.secret}</p>
            <p className="mt-1 font-mono text-xs break-all">{mfaSecret.otpauthUri}</p>
            <p className="mt-1 text-xs">
              Scan the otpauth URI with an authenticator app (or type the secret in), then verify a
              code below. The secret is shown once.
            </p>
            <form onSubmit={confirmEnrol} className="mt-2 flex gap-2">
              <input
                value={code}
                onChange={(e) => setCode(e.target.value)}
                required
                inputMode="numeric"
                placeholder="123456"
                className="rounded-md border border-slate-600 px-2 py-1.5 font-mono text-sm"
              />
              <button
                type="submit"
                className="rounded-md bg-indigo-600 px-3 py-1.5 text-sm font-medium text-white hover:bg-indigo-700"
              >
                Verify and enrol
              </button>
            </form>
          </div>
        ) : null}
        {mfaMessage ? (
          <p role="status" className="mt-3 text-sm">
            {mfaMessage}
          </p>
        ) : null}
      </div>
    </div>
  );
}
