import { defineConfig } from "vitest/config";
import react from "@vitejs/plugin-react";

// The service serves the build at /ui/ (ADR-0011). In development, Vite serves the UI and
// forwards API calls to a service on port 8080, so the browser still sees one origin.
const service = process.env.VECTORDB_URL ?? "http://localhost:8080";

export default defineConfig({
  base: "/ui/",
  plugins: [react()],
  server: {
    proxy: {
      "/v1": service,
      "/actuator": service,
    },
  },
  test: {
    environment: "node",
    include: ["src/**/*.test.ts"],
  },
});
