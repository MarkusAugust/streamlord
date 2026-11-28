/**
 * Where streamlord-live answers: PUBLIC_SERVICE_URL when it is set, else this machine in
 * development, else the deployed service. Kept free of `import.meta.env`, so the Astro config,
 * which writes the Run panels before Vite's environment exists, can ask it too.
 */
export function serviceUrl(
  publicUrl: string | undefined,
  dev: boolean,
): string {
  return (
    publicUrl ??
    (dev
      ? "http://localhost:8080"
      : "https://streamlord-live-production.up.railway.app")
  )
}
