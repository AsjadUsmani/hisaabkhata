export default {
  output: "standalone",
  poweredByHeader: false,
  async rewrites() {
    const target = process.env.HD_API ?? "http://127.0.0.1:8080";
    return [
      { source: "/api/v1/:path*", destination: target + "/api/v1/:path*" },
    ];
  },
  async headers() {
    return [
      {
        source: "/:page(s|pay)",
        headers: [
          { key: "X-Robots-Tag", value: "noindex, nofollow, noarchive" },
          { key: "Cache-Control", value: "private, no-store" },
        ],
      },
      {
        source: "/:path*",
        headers: [
          { key: "X-Frame-Options", value: "DENY" },
          { key: "Referrer-Policy", value: "no-referrer" },
          { key: "X-Content-Type-Options", value: "nosniff" },
        ],
      },
    ];
  },
};
