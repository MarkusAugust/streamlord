import type { APIRoute } from "astro"
import messages from "../content/docs/messages.md?raw"
import codes from "../generated/codes.json"
import { rulesTxt } from "../rules"

export const GET: APIRoute = ({ site }) =>
  new Response(rulesTxt(site ?? new URL("http://localhost"), codes, messages), {
    headers: { "Content-Type": "text/plain; charset=utf-8" },
  })
