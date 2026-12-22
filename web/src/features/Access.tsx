"use client";
import { Passkey } from "./Passkey";
import { useState } from "react";
import { useForm } from "react-hook-form";
import { z } from "zod";
import {
  ArrowRight,
  KeyRound,
  Mail,
  Smartphone,
  Eye,
  EyeOff,
} from "lucide-react";
import { api, check, command, explain, type Models } from "@/lib/api";
import { Alert, Brand, Button, Field, Theme, useTask } from "@/components/ui";

type Mode =
  "login" | "signup" | "forgot" | "reset" | "verify" | "otp" | "unlock";
type Fields = {
  email: string;
  mobile: string;
  password: string;
  secret: string;
};
export function Access({
  sandbox,
  locked,
  onSuccess,
}: {
  sandbox: boolean;
  locked: boolean;
  onSuccess: () => void;
}) {
  const [mode, setMode] = useState<Mode>(locked ? "unlock" : "login");
  const [mobile, useMobile] = useState(false);
  const [visible, show] = useState(false);
  const [challenge, setChallenge] = useState<Models["Challenge"]>();
  const [message, display] = useState("");
  const { register, handleSubmit, reset } = useForm<Fields>({
    shouldUnregister: true,
  });
  const task = useTask();
  function go(next: Mode) {
    reset();
    show(false);
    task.clear();
    display("");
    setMode(next);
  }
  const sign = mode === "login" || mode === "signup";
  const isCode = mode === "otp" || locked;
  const title = {
    login: "Welcome back",
    signup: "Create your account",
    forgot: "Reset your password",
    reset: "Set a new password",
    verify: "Verify your email",
    otp: "Enter your OTP",
    unlock: "Your khata is locked",
  }[mode];
  const action =
    mode === "login"
      ? "Sign in"
      : mode === "signup"
        ? "Create account"
        : mode === "forgot"
          ? "Request reset"
          : mode === "reset"
            ? "Save password"
            : locked
              ? "Unlock"
              : "Verify and continue";
  const send = handleSubmit((values) =>
    task.run(async () => {
      const params = command();
      if (sign && mobile) {
        const number = values.mobile.replace(/[^0-9]/g, "");
        const result = await check(
          api.POST("/auth/otp/challenges", {
            params,
            body: {
              mobile: "+91" + number,
              purpose: mode === "signup" ? "SIGN_UP" : "SIGN_IN",
            },
          }),
        );
        setChallenge(result);
        go("otp");
        return;
      }
      const email = values.email?.trim().toLowerCase();
      const creds = { email, password: values.password };
      if (sign && !z.email().safeParse(email).success) {
        display("Enter a valid email address.");
        return;
      }
      switch (mode) {
        case "login":
          await check(api.POST("/auth/login", { params, body: creds }));
          break;
        case "signup":
          setChallenge(
            await check(api.POST("/auth/register", { params, body: creds })),
          );
          go("verify");
          return;
        case "forgot":
          setChallenge(
            await check(
              api.POST("/auth/password/forgot", { params, body: { email } }),
            ),
          );
          go("reset");
          return;
        case "reset":
          await check(
            api.POST("/auth/password/reset", {
              params,
              body: {
                token: values.secret.trim(),
                newPassword: values.password,
              },
            }),
          );
          go("login");
          display("Password changed. Sign in again.");
          return;
        case "otp":
          await check(
            api.POST("/auth/otp/verify", {
              params,
              body: { challengeId: challenge!.id, code: values.secret },
            }),
          );
          break;
        case "verify":
          await check(
            api.POST("/auth/verify-email", {
              params,
              body: { token: values.secret.trim() },
            }),
          );
          break;
        case "unlock":
          await check(
            api.POST("/auth/unlock", { params, body: { pin: values.secret } }),
          );
          break;
      }
      onSuccess();
    }),
  );
  return (
    <main className="access">
      <section className="cover">
        <Brand />
        <div className="coverContent">
          <div aria-hidden="true" className="stillLife">
            <div className="coverBook">
              <div className="bookSpine" />
              <i className="ribbon" />
              <div className="emboss">
                <span>₹</span>
              </div>
              <div className="bookLines" />
            </div>
            <div className="pen" />
          </div>
          <h1>
            Your business.
            <br />
            Your <em>khata.</em>
          </h1>
          <p>One place for your business accounts.</p>
        </div>
      </section>
      <section className="accessBody">
        <div className="accessTop">
          <span className="mobileBrand">
            <Brand />
          </span>
          <Theme />
        </div>
        <form className="stack signin" onSubmit={send}>
          <div>
            <h2>{title}</h2>
            <p>
              {sign
                ? mode === "login"
                  ? "Sign in to open your khata."
                  : "Set up your personal sign-in first."
                : locked
                  ? "Enter your six-digit device PIN."
                  : mode === "forgot"
                    ? "Enter the email associated with your account."
                    : mode === "otp"
                      ? "Use the six-digit code within five minutes."
                      : "Use the verification token within five minutes."}
            </p>
          </div>
          {sign && (
            <div className="switch">
              {[
                ["Email", Mail],
                ["Mobile", Smartphone],
              ].map(([label, Icon], i) => (
                <Button
                  key={i}
                  variant="ghost"
                  aria-pressed={mobile === !!i}
                  onClick={() => {
                    useMobile(!!i);
                    go(mode);
                  }}
                >
                  <Icon size={18} />
                  {String(label)}
                </Button>
              ))}
            </div>
          )}
          {challenge && !sign && challenge.mode === "SANDBOX" && (
            <div className="notice">
              Local sandbox · No message was sent. If eligible, find the code in{" "}
              <code>.sandbox/{challenge.id}.txt</code>
            </div>
          )}
          {(sign || mode === "forgot") && (!mobile || !sign) && (
            <Field
              label="Email address"
              type="email"
              autoComplete="email"
              placeholder="you@example.com"
              required
              {...register("email")}
            />
          )}
          {sign && mobile && (
            <Field
              label="Mobile number (+91)"
              type="tel"
              inputMode="numeric"
              pattern="[6-9][0-9]{9}"
              maxLength={10}
              placeholder="10-digit mobile number"
              required
              {...register("mobile")}
            />
          )}
          {!sign && mode !== "forgot" && (
            <Field
              label={
                locked
                  ? "PIN"
                  : isCode
                    ? "One-time password"
                    : "Verification token"
              }
              autoComplete="one-time-code"
              type={locked ? "password" : "text"}
              inputMode={isCode ? "numeric" : "text"}
              pattern={isCode ? "[0-9]{6}" : undefined}
              required
              {...register("secret")}
            />
          )}
          {((sign && !mobile) || mode === "reset") && (
            <div className="password">
              <Field
                label={mode === "reset" ? "New password" : "Password"}
                type={visible ? "text" : "password"}
                required
                autoComplete={
                  mode === "login" ? "current-password" : "new-password"
                }
                placeholder={
                  mode === "login"
                    ? "Enter your password"
                    : "At least 12 characters"
                }
                minLength={12}
                maxLength={128}
                {...register("password")}
              />
              <Button
                variant="ghost"
                aria-label={visible ? "Hide password" : "Show password"}
                onClick={() => show(!visible)}
              >
                {visible ? <EyeOff size={18} /> : <Eye size={18} />}
              </Button>
            </div>
          )}
          {mode === "login" && !mobile && (
            <button
              type="button"
              className="link forgot"
              onClick={() => go("forgot")}
            >
              Forgot password?
            </button>
          )}
          {task.problem != null && <Alert>{explain(task.problem)}</Alert>}
          {message && <p role="status">{message}</p>}
          <Button type="submit" busy={task.busy}>
            {sign && mobile ? "Request OTP" : action}
            <ArrowRight size={18} />
          </Button>
          {(locked || mode === "login") && (
            <Passkey
              purpose={locked ? "UNLOCK" : "AUTHENTICATE"}
              done={onSuccess}
            />
          )}
          {!locked ? (
            <div className="alternate">
              {mode === "login" ? "New to Hisaabdhara? " : ""}
              <button
                type="button"
                className="link"
                onClick={() => go(mode === "login" ? "signup" : "login")}
              >
                {mode === "login" ? "Create account" : "Back to sign in"}
              </button>
            </div>
          ) : (
            <Button
              variant="ghost"
              onClick={() =>
                task.run(async () => {
                  await check(api.POST("/auth/logout", { params: command() }));
                  onSuccess();
                })
              }
            >
              Sign out
            </Button>
          )}
        </form>
        <div className="statusline">
          <KeyRound size={15} />
          {sandbox ? "Local sandbox · No live messages" : "Private sign-in"}
        </div>
      </section>
    </main>
  );
}
