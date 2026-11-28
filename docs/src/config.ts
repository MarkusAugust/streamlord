import { serviceUrl } from "./service"

/**
 * The address of streamlord-docs-service: the Ktor app that answers search
 * and drives the live demos. It lives here and nowhere else; service.ts says how it is chosen.
 */
export const SERVICE = serviceUrl(
  import.meta.env.PUBLIC_SERVICE_URL,
  import.meta.env.DEV,
)
