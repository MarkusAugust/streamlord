/**
 * The order of the documentation, in one place.
 *
 * The sidebar, the previous/next pager and the search index all read this, so
 * adding a page means adding one line here and one file under
 * `src/content/docs/`. A page that is not listed is not published.
 */
export type Section = {
  title: string
  pages: { slug: string; title: string }[]
  /**
   * A group the reader looks things up in rather than reads on through: the
   * pager neither walks into it nor out of it, though it is published and
   * listed like any other.
   */
  outsideReadingOrder?: boolean
}

export const NAVIGATION: Section[] = [
  {
    title: "Start",
    pages: [
      { slug: "introduction", title: "Introduction" },
      { slug: "install", title: "Install Streamlord" },
      { slug: "first-stream", title: "Send your first stream" },
    ],
  },
  {
    title: "Learn",
    pages: [
      { slug: "learn-signals", title: "1. A page that remembers a value" },
    ],
  },
  {
    title: "Reference",
    outsideReadingOrder: true,
    pages: [
      { slug: "sdk-calls", title: "SDK calls" },
      { slug: "syntax", title: "Syntax at a glance" },
      { slug: "trusted", title: "When Trusted is needed" },
      { slug: "messages", title: "Editor messages" },
      { slug: "protocol", title: "Patch modes and the wire" },
      { slug: "words", title: "Words used here" },
    ],
  },
  {
    title: "Guides",
    pages: [
      { slug: "signals", title: "Read and write signals" },
      { slug: "strings", title: "Write markup with strings" },
      { slug: "html-dsl", title: "Write markup with the DSL" },
      { slug: "templates", title: "Render markup from templates" },
      { slug: "choosing-a-style", title: "Pick a markup style" },
      {
        slug: "components",
        title: "Custom elements and your JS",
      },
      { slug: "loading-indicators", title: "Show a loading indicator" },
      { slug: "live-views", title: "Build a live view" },
      { slug: "dollar-trap", title: "Avoid the $ trap" },
      { slug: "testing", title: "Test an endpoint" },
      { slug: "analysis", title: "Check your markup in CI" },
      { slug: "editors", title: "Set up the editors" },
    ],
  },
  {
    title: "Frameworks",
    pages: [
      { slug: "ktor", title: "Ktor" },
      { slug: "spring-webmvc", title: "Spring WebMVC" },
      { slug: "spring-webflux", title: "Spring WebFlux" },
      { slug: "java", title: "Java" },
    ],
  },
  {
    title: "Running it",
    pages: [
      { slug: "operations", title: "Streams in production" },
      { slug: "security", title: "Security checklist" },
      { slug: "caching", title: "Cache a one-off answer" },
      { slug: "native-image", title: "Build a native image" },
    ],
  },
  {
    title: "Deeper",
    pages: [
      { slug: "install-in-depth", title: "Install and modules, in depth" },
      { slug: "signals-in-depth", title: "Signals in depth" },
      {
        slug: "why-values-are-refused",
        title: "Why interpolate refuses a value",
      },
      {
        slug: "loading-indicators-in-depth",
        title: "Loading indicators in depth",
      },
      { slug: "testing-other-setups", title: "Testing in other setups" },
      { slug: "analysis-in-depth", title: "The analysis in depth" },
      { slug: "editors-in-depth", title: "The editors in depth" },
      { slug: "operations-in-depth", title: "Streams in production, in depth" },
      { slug: "security-in-depth", title: "Security checklist, in depth" },
      { slug: "caching-in-depth", title: "Cache a one-off answer, in depth" },
      { slug: "ktor-in-depth", title: "Ktor, in depth" },
      { slug: "spring-webmvc-in-depth", title: "Spring WebMVC, in depth" },
      { slug: "casing", title: "Casing" },
      { slug: "datastar-pro", title: "Datastar Pro" },
      { slug: "architecture", title: "Architecture" },
    ],
  },
  {
    title: "Project",
    outsideReadingOrder: true,
    pages: [
      { slug: "roadmap", title: "Roadmap" },
      { slug: "changelog", title: "Changelog" },
      { slug: "licence", title: "Licence and cost" },
    ],
  },
]

/** The first page of the reading order. The landing page points at it. */
export const FIRST_PAGE = "introduction"

/** Where a page lives. Everything that writes a link asks this, so it is decided once. */
export function href(slug: string): string {
  return `/${slug}/`
}

/** Every published page, in menu order. A page not in it is not built. */
export const READING_ORDER = NAVIGATION.flatMap((section) => section.pages)

/** The pages the pager walks: the menu order without the groups outside it. */
const PAGER_ORDER = NAVIGATION.filter(
  (section) => !section.outsideReadingOrder,
).flatMap((section) => section.pages)

export function neighbours(slug: string) {
  const index = PAGER_ORDER.findIndex((page) => page.slug === slug)
  return {
    previous: index > 0 ? PAGER_ORDER[index - 1] : undefined,
    next:
      index >= 0 && index < PAGER_ORDER.length - 1
        ? PAGER_ORDER[index + 1]
        : undefined,
  }
}
