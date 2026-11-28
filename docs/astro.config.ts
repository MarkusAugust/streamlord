import { fileURLToPath } from "node:url"
import type { ShikiConfig } from "astro"
import { defineConfig } from "astro/config"
import { rehypeCodeBreaks } from "./src/plugins/rehype-code-breaks.mjs"
import { rehypeTables } from "./src/plugins/rehype-tables.mjs"
import { remarkRun } from "./src/plugins/remark-run.mjs"
import { remarkTabs } from "./src/plugins/remark-tabs.mjs"
import { serviceUrl } from "./src/service"
import { datastarLangs, hangingIndent, shikiThemes } from "./src/shiki"

// The Run panels ask the same service the pages do; `astro dev` is the one command run locally.
const service = serviceUrl(
  process.env.PUBLIC_SERVICE_URL,
  process.argv.includes("dev"),
)

export default defineConfig({
  site: "https://streamlord.sobernetics.no",
  markdown: {
    remarkPlugins: [
      remarkTabs,
      [
        remarkRun,
        {
          service,
          panels: fileURLToPath(
            new URL("./src/generated/run", import.meta.url),
          ),
        },
      ],
    ],
    rehypePlugins: [rehypeTables, rehypeCodeBreaks],
    shikiConfig: {
      themes: shikiThemes,
      // Lines carry the depth they were written at, so a phone can wrap them
      // without flattening the code. See hangingIndent and CodeBlock.astro.
      transformers: [hangingIndent],
      langs: datastarLangs as ShikiConfig["langs"],
      wrap: false,
    },
  },
})
