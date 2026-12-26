import "@fontsource-variable/noto-sans";
import "@fontsource-variable/noto-sans-devanagari";
import "./tokens.css";
import "./globals.css";
import "./khata.css";
import "./reports.css";
import "./payments.css";
import "./reminders.css";
import type { ReactNode } from "react";

export const metadata = {
  title: "Hisaabdhara · Digital khata",
  description: "Your business account book.",
};
export default function Layout({ children }: { children: ReactNode }) {
  return (
    <html lang="en" suppressHydrationWarning>
      <body>{children}</body>
    </html>
  );
}
