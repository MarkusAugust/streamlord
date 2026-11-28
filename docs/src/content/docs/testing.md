---
title: "Test what an endpoint sent"
description: "Assert the events your endpoint sent, in Ktor and in Spring WebMVC, without a browser."
---

> *A blade is not sharp because the smith says so. It is sharp because it has cut.*
>
> Gorvek of Bonereach

How do I assert that my endpoint sent the events I meant? Run it in the same process and read the
body back as events. No browser is needed.

## Assert what the endpoint sent, in Ktor

`testApplication` runs your routes in the same process, and the response body is the wire.
`datastarEvents` reads it back into the events it carried:

```kotlin sample=test
@Test
fun `the feed appends one item and sets the count`() =
    testApplication {
        routing {
            get("/feed") {
                call.respondDatastar {
                    patchElements(
                        "<li>A new head</li>",
                        selector = "#feed",
                        mode = ElementPatchMode.APPEND,
                    )
                    patchSignals("heads" to 13)
                }
            }
        }

        val events = datastarEvents(client.get("/feed").bodyAsText())

        events.assertPatchElements(
            selector = "#feed",
            mode = ElementPatchMode.APPEND,
            containing = "A new head",
        )
        events.assertSignal("heads", 13)
    }
```

Needs `ktor-server-test-host` and `streamlord-test` in `testImplementation`. A mistake Datastar
cannot see in a response is caught by [the analysis](/analysis/), which reads your sources.

## Declare a posted body as JSON

`setBody` with a string declares the body `text/plain`, and `readSignals` refuses that with
`SignalsMediaTypeException`. Declare it `application/json`, as Datastar's client does:

```kotlin sample=test
@Test
fun `a search reads the query it was sent`() =
    testApplication {
        routing {
            post("/search") {
                call.respondText("found " + call.readSignals().string("query"))
            }
        }

        val response =
            client.post("/search") {
                contentType(ContentType.Application.Json)
                setBody("""{"query":"gate"}""")
            }

        assertEquals("found gate", response.bodyAsText())
    }
```

## Every assertion ignores what it did not ask about

Add a signal patch to the handler above and the assertion about markup stays green, because it
was never about the whole stream. Comparing the entire body as one string goes red when a patch is
reordered, and a test that cries wolf is a test people stop writing. When the whole stream is the
point, say so:

```kotlin sample=statements
val events = datastarEvents(wire)

events.assertExactly(
    PatchElements(
        "<li>A new head</li>",
        selector = "#feed",
        mode = ElementPatchMode.APPEND,
    ),
    PatchSignals("""{"heads":13}"""),
)
```

When the order is the point and the content is not, `assertEventTypes` asks for the kinds of
event alone, and `assertNoPatchElements` fails when a patch matches the arguments you give it:

```kotlin sample=statements
val events = datastarEvents(wire)

events.assertEventTypes(PatchElements::class, PatchSignals::class)
events.assertNoPatchElements(selector = "#error")
```

## Signals read as what the stream left them

`assertSignal` folds every signal patch the way the Datastar client merges one. A signal set and
then changed reads as its last value, and one removed with `null` is gone. Numbers are compared by
value, and a nested signal is reached with dots:

```kotlin sample=statements
val events = datastarEvents(wire)

events.assertSignal("heads", 13)
events.assertSignal("address.city", "Thurn")
events.assertNoSignal("draft")
```

Nothing in `streamlord-test` depends on a test framework. A failure is an `AssertionError`, and
it prints the stream, since the first question is always what the handler actually sent.
[The decoder](/testing-other-setups/#the-decoder-and-the-list-it-returns) has what it refuses.

## An answer that is no stream

`respondElements`, `respondSignals` and `respondScript` on Ktor, and `datastarElements`,
`datastarSignals` and `datastarScript` on Spring, answer with one body and put the options of the
patch in `datastar-*` headers. Hand `datastarEvents` the headers as well, and it reads the answer
by its content type, as Datastar's client does:

```kotlin sample=test
@Test
fun `the search answers with what it found`() =
    testApplication {
        routing {
            get("/search") {
                call.respondElements("<li>Ashes</li>", selector = "#results", mode = ElementPatchMode.INNER)
            }
        }

        val response = client.get("/search")
        val events = datastarEvents(response.bodyAsText(), response.headers::get)

        events.assertPatchElements(selector = "#results", mode = ElementPatchMode.INNER, containing = "Ashes")
    }
```

Every assertion above works on it. On Spring, hand over `response::getHeader` of the
`MockHttpServletResponse`, or `result.responseHeaders::getFirst` of a WebTestClient result.

## The same, in Spring WebMVC

Needs `streamlord-test` and `spring-test` in `testImplementation`, and `assertj-core` for
`MockMvcTester`. On Spring Boot 4, `spring-boot-starter-webmvc-test` brings all but
`streamlord-test`.

### Through the controller, with MockMvcTester

`MockMvcTester.datastar(method, uri, signals)`, which ships in `streamlord-spring`, tests the
route: status, headers and the answers of `StreamlordExceptionHandler`. It sends the headers
Datastar's client sends, the signals in the `datastar` query parameter for GET and DELETE and as a
JSON body otherwise, and waits until no async cycle is left, which a stream needs and `exchange()`
does not give. Spring Boot 4 configures a `MockMvcTester` for `@WebMvcTest`, and
`MockMvcTester.of(controller)` builds one without Boot:

```kotlin sample=spring-test
@RestController
class Feed {
    @GetMapping("/feed")
    fun feed(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): StreamingResponseBody {
        val heads = request.readSignals().int("heads") ?: 0
        return response.datastarStream(request = request) {
            patchElements(
                "<li>A new head</li>",
                selector = "#feed",
                mode = ElementPatchMode.APPEND,
            )
            patchSignals("heads" to heads + 1)
        }
    }
}

private val mvc =
    MockMvcTester.of(listOf(Feed())) {
        it.setControllerAdvice(StreamlordExceptionHandler()).build()
    }

@Test
fun `the feed appends one head`() {
    val result = mvc.datastar(HttpMethod.GET, "/feed", """{"heads":13}""")

    assertThat(result).hasStatusOk().hasHeader("X-Accel-Buffering", "no")
    val events = datastarEvents(result.response.contentAsString)
    events.assertPatchElements(selector = "#feed", containing = "A new head")
    events.assertSignal("heads", 14)
}
```

A bad request fails where the controller reads the signals. Read before `datastarStream`, a body
over the limit or not JSON gives the `413` or `400` at once. A failure after the first event has
no status to give, so `assertThat(result).hasFailed()` passes. [What the MockMvcTester
answers](/testing-other-setups/#what-the-mockmvctester-answers) has the rest, and the page also
covers the `MockHttpServletResponse` test that needs no server.

## Other setups

A stream that stays open, `RestTestClient`, WebFlux, a test with no framework and the notes for
Ktor 3.6.0 are on [Testing in other setups](/testing-other-setups/). Three of its sections are
linked from elsewhere, so they stand here as a pointer each.

### A function that returns its events

A function that returns a list of events needs no route. See
[Without a framework at all](/testing-other-setups/#a-function-that-returns-its-events).

### A header set while the stream runs

A `ConcurrentModificationException` in a test of a compressing stream is the test's own doing.
See [the cause and the fix](/testing-other-setups/#a-header-set-while-the-stream-runs).

### A stream that stays open

A live page holds a stream open, and `LiveDatastarStream` reads it as it arrives. See
[the test](/testing-other-setups/#a-stream-that-stays-open).
