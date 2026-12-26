import { useEffect, useRef, useState } from "react";
import { Download as DownloadIcon } from "lucide-react";
import { api, check, command, explain, ApiError, type Models } from "@/lib/api";
import { Alert, Button, useTask } from "@/components/ui";
import { options } from "../khata/shared";

type Format = Models["ReportExport"]["format"];
type Request =
  | { linkId: string }
  | { businessId: string; input: Omit<Models["ReportExport"], "format"> };
const formats: Record<Format, string> = {
  PDF: "PDF",
  XLSX: "Excel",
  CSV: "CSV",
};

async function generate(
  request: Request,
  format: Format,
  key: ReturnType<typeof crypto.randomUUID>,
  signal: AbortSignal,
) {
  const token = command(key);
  const shared = "linkId" in request;
  const header = { "X-Statement": shared ? request.linkId : "" };
  const job = shared
    ? await check(
        api.POST("/public/statement/pdf", {
          signal,
          params: { header: { ...token.header, ...header } },
        }),
      )
    : await check(
        api.POST("/businesses/{businessId}/exports", {
          signal,
          params: { path: { businessId: request.businessId }, ...token },
          body: { ...request.input, format },
        }),
      );
  const jobId = job.id;
  for (let i = 0; i < 60; i++) {
    signal.throwIfAborted();
    const result = shared
      ? await check(
          api.GET("/public/statement/pdf/{jobId}", {
            signal,
            params: { path: { jobId }, header },
          }),
        )
      : {
          job: await check(
            api.GET("/businesses/{businessId}/exports/{jobId}", {
              signal,
              params: { path: { businessId: request.businessId, jobId } },
            }),
          ),
        };
    if (result.job.status === "READY") {
      const url = shared
        ? "downloadPath" in result
          ? result.downloadPath
          : undefined
        : (
            await check(
              api.POST("/businesses/{businessId}/exports/{jobId}/downloads", {
                signal,
                params: {
                  path: { businessId: request.businessId, jobId },
                  ...command(),
                },
              }),
            )
          ).url;
      const expected = shared
        ? "/api/v1/public/statement/pdf/" + jobId + "/content"
        : "/api/v1/businesses/" +
          request.businessId +
          "/exports/" +
          jobId +
          "/content";
      if (url !== expected) throw new ApiError(403, "FILE_UNAVAILABLE");
      const response = await fetch(expected, {
        signal,
        cache: "no-store",
        redirect: "error",
        headers: shared ? header : {},
      });
      if (!response.ok) throw new ApiError(response.status, "FILE_UNAVAILABLE");
      const blob = await response.blob();
      signal.throwIfAborted();
      const link = document.createElement("a");
      link.href = URL.createObjectURL(blob);
      link.download =
        "hisaabdhara-" +
        (shared ? "statement" : request.input.report.toLowerCase()) +
        "." +
        format.toLowerCase();
      document.body.append(link);
      link.click();
      link.remove();
      setTimeout(() => URL.revokeObjectURL(link.href), 30000);
      return;
    }
    if (!["RUNNING", "PENDING"].includes(result.job.status))
      throw new ApiError(409, "FILE_UNAVAILABLE");
    await new Promise((resolve) => setTimeout(resolve, 1000));
  }
  throw new ApiError(408, "EXPORT_WAITING");
}

export function Download(request: Request) {
  const [format, setFormat] = useState<Format>("PDF"),
    [done, setDone] = useState(false);
  const task = useTask();
  const retry = useRef<{
    body: string;
    key: ReturnType<typeof crypto.randomUUID>;
  } | null>(null);
  const active = useRef<AbortController | null>(null);
  useEffect(() => () => active.current?.abort(), []);
  function download() {
    if (active.current) return;
    const controller = new AbortController();
    active.current = controller;
    setDone(false);
    void task.run(async () => {
      const body = JSON.stringify({ request, format });
      if (retry.current?.body !== body)
        retry.current = { body, key: crypto.randomUUID() };
      try {
        await generate(request, format, retry.current.key, controller.signal);
        retry.current = null;
        setDone(true);
      } catch (error) {
        if (error instanceof ApiError && error.code === "FILE_UNAVAILABLE")
          retry.current = null;
        throw error;
      } finally {
        active.current = null;
      }
    });
  }
  return (
    <div className="fileActions">
      <div className="row">
        {"businessId" in request && (
          <select
            className="select"
            disabled={task.busy}
            aria-label="File format"
            value={format}
            onChange={(e) => {
              setFormat(e.target.value as Format);
              setDone(false);
              task.clear();
            }}
          >
            {options(formats)}
          </select>
        )}
        <Button variant="outline" busy={task.busy} onClick={download}>
          <DownloadIcon size={18} />
          {task.busy
            ? "Preparing file…"
            : task.problem
              ? "Retry download"
              : "Download " + formats[format]}
        </Button>
      </div>
      {done && <p role="status">Download started.</p>}
      {!!task.problem && <Alert>{explain(task.problem)}</Alert>}
    </div>
  );
}
