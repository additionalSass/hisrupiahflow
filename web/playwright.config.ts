import { defineConfig } from "@playwright/test";
export default defineConfig({
  testDir: "../tests/e2e",
  workers: 1,
  fullyParallel: false,
  timeout: 230000,
  use: {
    baseURL: process.env.PUBLIC_ORIGIN || "https://localhost:8443",
    ignoreHTTPSErrors: true,
    launchOptions: {
      executablePath: process.env.CHROMIUM_PATH || undefined,
      args: ["--no-sandbox", "--disable-dev-shm-usage"],
    },
  },
  reporter: "list",
});
