import { Alert, Brand, Button, Field, Loading } from "@/components/ui";
import { notFound } from "next/navigation";
export default function Components() {
  if (process.env.NODE_ENV !== "development") notFound();
  return (
    <main className="grid md:grid-cols-2">
      {["light", "dark"].map((theme) => (
        <section
          key={theme}
          data-theme={theme}
          style={{
            background: "var(--paper)",
            color: "var(--ink)",
            padding: 24,
          }}
          className="stack"
        >
          <Brand />
          <h2>{theme} theme</h2>
          <Button>Primary</Button>
          <Button variant="outline">Secondary</Button>
          <Button disabled>Disabled</Button>
          <Button busy>Saving</Button>
          <Field label="Business name" />
          <Field label="Invalid value" aria-invalid="true" />
          <Alert>Check the amount.</Alert>
          <span className="money due">Due</span>
          <span className="money got">Received</span>
          <Loading />
        </section>
      ))}
    </main>
  );
}
