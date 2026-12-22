"use client";
import { useEffect, useState } from "react";
import { Fingerprint } from "lucide-react";
import { api, check, command, explain, type Models } from "@/lib/api";
import { Button, Alert } from "@/components/ui";
export function Passkey({
  purpose,
  done,
}: {
  purpose: Models["WebAuthnStart"]["purpose"];
  done?: () => void;
}) {
  const [supported, setSupported] = useState(false),
    [busy, setBusy] = useState(false),
    [message, setMessage] = useState("");
  const registering = purpose === "REGISTER";
  useEffect(
    () =>
      setSupported(
        !!window.PublicKeyCredential?.parseCreationOptionsFromJSON &&
          !!window.PublicKeyCredential?.parseRequestOptionsFromJSON &&
          typeof PublicKeyCredential.prototype.toJSON === "function",
      ),
    [],
  );
  if (!supported) return null;
  async function verify() {
    setBusy(true);
    setMessage("");
    try {
      const { challengeId, options } = await check(
        api.POST("/auth/passkeys/options", {
          params: command(),
          body: { purpose },
        }),
      );
      const credential = registering
        ? await navigator.credentials.create({
            publicKey: PublicKeyCredential.parseCreationOptionsFromJSON(
              options as unknown as PublicKeyCredentialCreationOptionsJSON,
            ),
          })
        : await navigator.credentials.get({
            publicKey: PublicKeyCredential.parseRequestOptionsFromJSON(
              options as unknown as PublicKeyCredentialRequestOptionsJSON,
            ),
          });
      if (!(credential instanceof PublicKeyCredential))
        throw new DOMException("Cancelled");
      await check(
        api.POST("/auth/passkeys/verify", {
          params: command(),
          body: {
            challengeId,
            credential: credential.toJSON() as unknown as Record<
              string,
              unknown
            >,
          },
        }),
      );
      if (registering) setMessage("Passkey registered.");
      done?.();
    } catch (e) {
      setMessage(
        e instanceof DOMException
          ? "Passkey was cancelled or unavailable on this device."
          : explain(e),
      );
    } finally {
      setBusy(false);
    }
  }
  return (
    <div className="stack">
      <Button variant="outline" busy={busy} onClick={verify}>
        <Fingerprint size={18} />
        {registering
          ? "Add a passkey"
          : purpose === "UNLOCK"
            ? "Unlock with a passkey"
            : "Sign in with a passkey"}
      </Button>
      {message &&
        (message === "Passkey registered." ? (
          <p role="status">{message}</p>
        ) : (
          <Alert>{message}</Alert>
        ))}
    </div>
  );
}
