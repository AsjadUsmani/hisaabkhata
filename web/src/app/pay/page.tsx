import { Checkout } from "@/features/payments/Checkout";
export const metadata = {
  title: "Sandbox checkout · Hisaabdhara",
  robots: { index: false, follow: false, archive: false },
};
export default function Page() {
  return <Checkout />;
}
