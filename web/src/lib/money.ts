const indian = new Intl.NumberFormat("en-IN", { maximumFractionDigits: 0 });
export function rupees(raw: string | bigint) {
  const n = BigInt(raw),
    amount = n < 0n ? -n : n;
  const fraction = amount % 100n;
  return (
    (n < 0n ? "−" : "") +
    "₹" +
    indian.format(amount / 100n) +
    (fraction === 0n ? "" : "." + String(fraction).padStart(2, "0"))
  );
}
export function paise(text: string) {
  if (!/^\d{1,17}(\.\d{0,2})?$/.test(text)) return;
  const [whole, decimal = ""] = text.split(".");
  const n = BigInt(whole) * 100n + BigInt(decimal.padEnd(2, "0"));
  if (n > 9223372036854775807n) return;
  return String(n);
}
export function magnitude(value: string) {
  return value.replace(/^-/, "");
}
export function indiaDay(date = new Date()) {
  return new Intl.DateTimeFormat("sv-SE", {
    timeZone: "Asia/Kolkata",
    dateStyle: "short",
  }).format(date);
}
