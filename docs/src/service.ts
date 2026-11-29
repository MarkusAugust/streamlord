/**
 * Where streamlord-live answers: PUBLIC_SERVICE_URL when it is set, else this machine in
 * development, else the deployed service.
 *
 * One source for both readers. The pages read `import.meta.env`, which Vite fills from the
 * environment and the `.env` files; the Astro config, which writes the Run panels, runs before
 * that and asks Vite's own `loadEnv` for the same variables, as Astro's documentation says to.
 * Both hand them to this function.
 *
 * The address goes into a Datastar expression inside an HTML attribute, so it may hold nothing
 * but the characters of a plain http(s) URL; anything else stops the build here.
 */
export function serviceUrl(
  publicUrl: string | undefined,
  dev: boolean,
): string {
  const url =
    publicUrl ||
    (dev
      ? "http://localhost:8080"
      : "https://streamlord-live-production.up.railway.app")
  if (!/^https?:\/\/[A-Za-z0-9.-]+(:\d+)?(\/[A-Za-z0-9._~/-]*)?$/.test(url)) {
    throw new Error(
      `PUBLIC_SERVICE_URL must be a plain http(s) URL with no quotes or query; it is ${JSON.stringify(url)}`,
    )
  }
  return url.replace(/\/$/, "")
}
