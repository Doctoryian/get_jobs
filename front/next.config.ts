import type { NextConfig } from "next";
import { PHASE_DEVELOPMENT_SERVER } from "next/constants";
import serverConfig from "./server.config.js";

export default function nextConfig(phase: string): NextConfig {
  const desktop = phase !== PHASE_DEVELOPMENT_SERVER && process.env.GETJOBS_DESKTOP_EXPORT === "1";
  const config: NextConfig = {
    env: {
      APP_NAME: serverConfig.app.name,
      APP_VERSION: serverConfig.app.version,
      GETJOBS_DESKTOP_WORKSPACE: desktop ? "1" : "0",
    },
    images: { unoptimized: true },
  }
  if (phase === PHASE_DEVELOPMENT_SERVER) {
    config.rewrites = async () => [
      { source: '/api/:path*', destination: serverConfig.api.baseUrl + '/api/:path*' },
    ]
  } else {
    config.output = 'export'
    if (desktop) config.distDir = 'build/desktop-export'
  }
  return config
}
