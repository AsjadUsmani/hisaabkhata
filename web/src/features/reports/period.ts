import type { Models } from "@/lib/api";
export const ranges: Record<Models["Preset"], string> = {
  TODAY: "Today",
  YESTERDAY: "Yesterday",
  LAST_7_DAYS: "Last 7 days",
  LAST_30_DAYS: "Last 30 days",
  THIS_MONTH: "This month",
  LAST_MONTH: "Last month",
  LAST_3_MONTHS: "Last 3 months",
  LAST_6_MONTHS: "Last 6 months",
  LAST_10_MONTHS: "Last 10 months",
  LAST_12_MONTHS: "Last 12 months",
  FINANCIAL_YEAR: "This financial year",
  CUSTOM: "Custom range",
};
export const readable = (day: string) =>
  new Intl.DateTimeFormat("en-IN", {
    day: "numeric",
    month: "short",
    year: "numeric",
    timeZone: "Asia/Kolkata",
  }).format(new Date(day + "T00:00:00+05:30"));
export const period = ({ from, to }: { from: string; to: string }) =>
  from === to
    ? readable(to)
    : (from === "0001-01-01" ? "Beginning" : readable(from)) +
      " to " +
      readable(to);
