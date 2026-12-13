import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

const apiTarget = process.env.API_PROXY_TARGET || "http://localhost:8080";
const ngrokHost = process.env.NGROK_HOST;

export default defineConfig({
  plugins: [react()],
  server: {
    allowedHosts: ngrokHost ? [ngrokHost] : [],
    proxy: {
      "/api": apiTarget,
      "/events": { target: apiTarget, changeOrigin: true },
    },
  },
});
