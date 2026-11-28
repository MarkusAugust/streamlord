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
    title: "Start here",
    pages: [
      { slug: "introduction", title: "Introduction" },
      { slug: "install", title: "Install and modules" },
      { slug: "first-stream", title: "Your first stream" },
      { slug: "protocol", title: "The protocol" },
    ],
  },
  {
    title: "Reference",
    pages: [
      { slug: "sdk-calls", title: "SDK calls" },
      { slug: "syntax", title: "Syntax at a glance" },
      { slug: "trusted", title: "When Trusted is needed" },
      { slug: "messages", title: "Editor messages" },
    ],
  },
  {
    title: "The adapters",
    pages: [
      { slug: "ktor", title: "Ktor" },
      { slug: "spring-webmvc", title: "Spring WebMVC" },
      { slug: "spring-webflux", title: "Spring WebFlux" },
      { slug: "live-views", title: "Live views" },
      { slug: "signals", title: "Read and write signals" },
    ],
  },
  {
    title: "Markup",
    pages: [
      { slug: "html-dsl", title: "The kotlinx.html DSL" },
      { slug: "strings", title: "Write markup with strings" },
      { slug: "templates", title: "Templates" },
      { slug: "choosing-a-style", title: "Choosing a style" },
      { slug: "components", title: "Components and plain JavaScript" },
      { slug: "loading-indicators", title: "Show a loading indicator" },
    ],
  },
  {
    title: "The tooling",
    pages: [
      { slug: "dollar-trap", title: "The $ trap" },
      { slug: "testing", title: "Test an endpoint" },
      { slug: "analysis", title: "Check your markup in CI" },
      { slug: "editors", title: "Set up the editors" },
    ],
  },
  {
    title: "Running it",
    pages: [
      { slug: "operations", title: "Streams in production" },
      { slug: "security", title: "Security checklist" },
      { slug: "caching", title: "Cache a plain answer" },
    ],
  },
  {
    title: "Deeper",
    pages: [
      { slug: "signals-in-depth", title: "Signals in depth" },
      { slug: "testing-other-setups", title: "Testing in other setups" },
      {
        slug: "loading-indicators-in-depth",
        title: "Loading indicators in depth",
      },
      { slug: "editors-in-depth", title: "The editors in depth" },
      { slug: "analysis-in-depth", title: "The analysis in depth" },
      { slug: "why-values-are-refused", title: "Why values are refused" },
      { slug: "operations-in-depth", title: "Streams in production, in depth" },
      { slug: "security-in-depth", title: "Security checklist, in depth" },
      { slug: "caching-in-depth", title: "Cache a plain answer, in depth" },
      { slug: "ktor-in-depth", title: "Ktor, in depth" },
      { slug: "spring-webmvc-in-depth", title: "Spring WebMVC, in depth" },
      { slug: "casing", title: "Casing" },
      { slug: "native-image", title: "Native image" },
      { slug: "datastar-pro", title: "Datastar Pro" },
      { slug: "java", title: "Java" },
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
