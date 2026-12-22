"use client";
import {
  useState,
  useEffect,
  type ButtonHTMLAttributes,
  type InputHTMLAttributes,
  type ReactNode,
} from "react";
import {
  BookOpen,
  ChevronDown,
  Monitor,
  Moon,
  Sun,
  LoaderCircle,
} from "lucide-react";
import { cva } from "class-variance-authority";
import { twMerge } from "tailwind-merge";

const styles = cva("btn", {
  variants: {
    variant: {
      primary: "primary",
      outline: "outlineBtn",
      ghost: "ghost",
      danger: "danger",
    },
  },
  defaultVariants: { variant: "primary" },
});
export function Button({
  busy = false,
  variant,
  children,
  className,
  disabled,
  ...props
}: ButtonHTMLAttributes<HTMLButtonElement> & {
  busy?: boolean;
  variant?: "primary" | "outline" | "ghost" | "danger";
}) {
  return (
    <button
      type="button"
      className={twMerge(styles({ variant }), className)}
      aria-busy={busy}
      disabled={busy || disabled}
      {...props}
    >
      {busy && <LoaderCircle aria-hidden size={17} className="animate-spin" />}
      {children}
    </button>
  );
}
export function Field({
  label,
  hint,
  ...props
}: InputHTMLAttributes<HTMLInputElement> & { label: string; hint?: string }) {
  return (
    <label className="field">
      {label}
      <input {...props} />
      {hint && <small>{hint}</small>}
    </label>
  );
}
export function Brand() {
  return (
    <span className="brand">
      <span className="mark">
        <BookOpen size={23} strokeWidth={2} />
      </span>
      Hisaabdhara
    </span>
  );
}
export function Theme() {
  const [theme, set] = useState("system");
  useEffect(() => set(localStorage.getItem("hd-theme") ?? "system"), []);
  useEffect(() => {
    document.documentElement.dataset.theme = theme;
  }, [theme]);
  const Icon = theme === "system" ? Monitor : theme === "light" ? Sun : Moon;
  return (
    <label className="theme">
      <Icon size={17} />
      <span>{theme[0].toUpperCase() + theme.slice(1)}</span>
      <ChevronDown size={15} />
      <select
        value={theme}
        aria-label="Theme"
        onChange={(e) => {
          localStorage.setItem("hd-theme", e.target.value);
          set(e.target.value);
        }}
      >
        {["system", "light", "dark"].map((item) => (
          <option key={item} value={item}>
            {item[0].toUpperCase() + item.slice(1)}
          </option>
        ))}
      </select>
    </label>
  );
}
export function Alert({ children }: { children: ReactNode }) {
  return (
    <div role="alert" className="notice error">
      {children}
    </div>
  );
}
export function Loading() {
  return (
    <div role="status" aria-label="Loading" className="stack skeleton">
      <i />
      <i />
      <i />
    </div>
  );
}
export function useTask() {
  const [problem, fail] = useState<unknown>();
  const [busy, set] = useState(false);
  async function run(work: () => Promise<void>) {
    if (busy) return;
    fail(undefined);
    set(true);
    try {
      await work();
    } catch (e) {
      fail(e);
    } finally {
      set(false);
    }
  }
  return { run, busy, problem, clear: () => fail(undefined) };
}
