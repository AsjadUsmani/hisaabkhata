import { CustomerStatement } from "@/features/reports/CustomerStatement";
export const metadata = {
  title: "Private statement · Hisaabdhara",
  robots: { index: false, follow: false, archive: false },
};
export default function Page() {
  return <CustomerStatement />;
}
