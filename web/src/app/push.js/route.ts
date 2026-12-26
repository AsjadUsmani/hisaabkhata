export const dynamic = "force-static";
export function GET() {
  const script = `self.addEventListener("push",event=>{
 event.waitUntil(self.registration.showNotification("Hisaabdhara",{body:"Open your account to check a new alert.",tag:"hisaabdhara-alert"}));
 });
 self.addEventListener("notificationclick",event=>{
 event.notification.close();
 event.waitUntil(self.clients.openWindow("/"));
 });`;
  return new Response(script, {
    headers: {
      "Content-Type": "application/javascript; charset=utf-8",
      "Cache-Control": "no-cache",
      "Service-Worker-Allowed": "/",
    },
  });
}
