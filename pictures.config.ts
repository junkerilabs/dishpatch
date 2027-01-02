import { defineConfig } from "@playwright/test";
import base from "./playwright.config";
export default defineConfig({
  ...base,
  testDir: "./e2e/themes",
  testMatch: "pictures.spec.ts",
  timeout: 120_000,
  reporter: [["list"]],
  projects: [{ name: "all" }],
  webServer: process.env.SITE ? base.webServer : undefined,
});
