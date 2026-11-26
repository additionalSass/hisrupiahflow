import { useEffect, useRef, useState } from "react";
import { api } from "./api";
import { rupiah, validAmount } from "./money.mjs";

export function Notice({ text }: { text: string }) {
  return text ? (
    <p role="alert" className="notice">
      {text}
    </p>
  ) : null;
}
export function OtpForm({
  purpose,
  intent,
  done,
}: {
  purpose: "LOGIN" | "ACTION";
  intent?: string;
  done: () => void;
}) {
  const [id, setId] = useState(""),
    [code, setCode] = useState(""),
    [msg, setMsg] = useState(""),
    [busy, lock] = useState(false);
  async function send() {
    lock(true);
    setMsg("");
    try {
      const c = await api<{ id: string }>("/mfa/challenges", "POST", {
        purpose,
        intent,
      });
      setId(c.id);
      setCode("");
    } catch (e) {
      setMsg(String((e as Error).message));
    } finally {
      lock(false);
    }
  }
  async function verify() {
    lock(true);
    setMsg("");
    try {
      await api("/mfa/challenges/" + id + "/verify", "POST", { code });
      done();
    } catch (e) {
      setMsg((e as Error).message);
    } finally {
      lock(false);
    }
  }
  return (
    <section className="inset">
      <h3>
        {purpose === "LOGIN" ? "Verify your email" : "Approve this payment"}
      </h3>
      <p>Open the message sent to your demo email in Mailpit.</p>
      {id && (
        <label>
          Verification code
          <input
            value={code}
            onChange={(e) => setCode(e.target.value)}
            inputMode="numeric"
            autoComplete="one-time-code"
            maxLength={8}
          />
        </label>
      )}
      <div className="actions">
        {id && (
          <button onClick={verify} disabled={busy || !/^\d{8}$/.test(code)}>
            Verify code
          </button>
        )}
        <button
          className={id ? "secondary" : ""}
          disabled={busy}
          onClick={send}
        >
          {id ? "Resend code" : "Send code"}
        </button>
      </div>
      <Notice text={msg} />
    </section>
  );
}
export function Amount({
  value,
  onChange,
  cap,
}: {
  value: string;
  onChange: (v: string) => void;
  cap: bigint;
}) {
  return (
    <label>
      Amount (IDR)
      <div className="amount">
        <span>Rp</span>
        <input
          inputMode="numeric"
          autoComplete="off"
          aria-label="Amount (IDR)"
          value={value}
          aria-invalid={!!value && !validAmount(value, cap)}
          onChange={(e) => onChange(e.target.value)}
        />
        <button
          type="button"
          className="ghost"
          onClick={() => onChange(cap.toString())}
        >
          Max
        </button>
      </div>
      <small>
        {value && !validAmount(value, cap)
          ? "Enter whole rupiah up to "
          : "Available for this action: "}
        {rupiah(cap)}
      </small>
    </label>
  );
}
export function Scanner({ onRead }: { onRead: (text: string) => void }) {
  const [msg, setMsg] = useState("");
  const video = useRef<HTMLVideoElement>(null);
  const controls = useRef<{ stop: () => void } | null>(null),
    live = useRef(true);
  useEffect(() => {
    live.current = true;
    return () => {
      live.current = false;
      controls.current?.stop();
    };
  }, []);
  async function camera() {
    controls.current?.stop();
    setMsg("");
    try {
      const { BrowserQRCodeReader } = await import("@zxing/browser");
      const reader = new BrowserQRCodeReader();
      const c = await reader.decodeFromVideoDevice(
        undefined,
        video.current!,
        (r, _e, ctl) => {
          if (r && live.current) {
            ctl.stop();
            onRead(r.getText());
          }
        },
      );
      controls.current = c;
      if (!live.current) c.stop();
    } catch {
      setMsg(
        "Camera unavailable. Choose a saved QR image or enter a wallet number.",
      );
    }
  }
  async function uploaded(file?: File) {
    if (!file) return;
    if (file.size > 5_000_000) {
      setMsg("Choose an image under 5 MB.");
      return;
    }
    const url = URL.createObjectURL(file);
    setMsg("");
    try {
      const img = new Image();
      img.src = url;
      await img.decode();
      if (img.width * img.height > 16_000_000) throw Error();
      const { BrowserQRCodeReader } = await import("@zxing/browser");
      const canvas = document.createElement("canvas");
      canvas.width = img.naturalWidth;
      canvas.height = img.naturalHeight;
      const ctx = canvas.getContext("2d");
      if (!ctx) throw new Error("Could not create QR image canvas");
      ctx.drawImage(img, 0, 0);
      const result = new BrowserQRCodeReader().decodeFromCanvas(canvas);
      onRead(result.getText());
    } catch (error) {
      console.error("Saved QR upload failed:", error)
      setMsg("Could not read a supported QR from this image.");
    } finally {
      URL.revokeObjectURL(url);
    }
  }
  return (
    <div className="scan">
      <label>
        QR image
        <input
          type="file"
          accept="image/*"
          onChange={(e) => void uploaded(e.target.files?.[0])}
        />
      </label>
      <button className="secondary" onClick={camera}>
        Use live camera
      </button>
      <video ref={video} muted playsInline />
      <Notice text={msg} />
    </div>
  );
}
