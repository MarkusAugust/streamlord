import { defineCollection, z } from "astro:content"
import { glob } from "astro/loaders"

const docs = defineCollection({
  loader: glob({ pattern: "**/*.md", base: "./src/content/docs" }),
  schema: z.object({
    title: z.string(),
    description: z.string(),
    // Why the page may exceed the length check; see scripts/check-length.ts.
    lengthException: z.string().optional(),
  }),
})

export const collections = { docs }
