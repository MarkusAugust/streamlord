---
title: "Test an endpoint"
description: "Run a route in your test, read its answer back as events, and check them. No browser needed."
---

> *A blade is not sharp because the smith says so. It is sharp because it has cut.*
>
> Gorvek of Bonereach

A test runs your route in the same process, reads the answer back as the events it carried, and
checks them. Add `streamlord-test` to your test dependencies.

## Test a route

This tests the route from [your first stream](/first-stream/):

```kotlin tab="Ktor" group=test label="Framework" sample=test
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

```kotlin tab="Spring WebMVC" group=test sample=spring-test
@RestController
class Feed(
    private val streamlord: Streamlord,
) {
    @GetMapping("/feed")
    fun feed(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): StreamingResponseBody {
        val heads = request.readSignals(streamlord).int("heads") ?: 0
        return response.datastarStream(streamlord, request) {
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
    MockMvcTester.of(listOf(Feed(Streamlord()))) {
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

```kotlin tab="Spring WebFlux" group=test sample=spring-test
@RestController
class Feed {
    @GetMapping("/feed")
    fun feed(): ResponseEntity<Flow<ServerSentEvent<String>>> =
        flowOf<DatastarEvent>(
            PatchElements(
                "<li>A new head</li>",
                selector = "#feed",
                mode = ElementPatchMode.APPEND,
            ),
            PatchSignals("""{"heads":14}"""),
        ).asDatastarResponse()
}

@Test
fun `the feed sends a head and the count`() {
    val body =
        WebTestClient
            .bindToController(Feed())
            .build()
            .get()
            .uri("/feed")
            .header("Datastar-Request", "true")
            .exchange()
            .expectStatus().isOk
            .expectBody(String::class.java)
            .returnResult()
            .responseBody!!

    val events = datastarEvents(body)
    events.assertPatchElements(selector = "#feed", containing = "A new head")
    events.assertSignal("heads", 14)
}
```

`datastarEvents` reads the body back into the events it carried. Then check the ones you care about.

What each framework needs in your test dependencies:

- **Ktor:** `ktor-server-test-host`.
- **Spring WebMVC:** `spring-boot-starter-webmvc-test` on Spring Boot 4. `mvc.datastar(...)`
  comes from `streamlord-spring`. It sends the request as Datastar's client would, with the signals
  you give it, `{}` if you give none, and waits until the stream has ended.
- **Spring WebFlux:** `spring-test`, for `WebTestClient`.

With `@WebMvcTest`, Spring loads your controller but not your `@Configuration`. Add `@Import` of
the class that declares the `Streamlord` bean.

## What you can check

```kotlin sample=statements
val events = datastarEvents(wire)

// An element patch like this one was sent
events.assertPatchElements(selector = "#feed", containing = "A new head")
// No element patch like this one was sent
events.assertNoPatchElements(selector = "#error")
// The signal ends up as 13, or as Thurn for a nested one
events.assertSignal("heads", 13)
events.assertSignal("address.city", "Thurn")
// The signal is gone
events.assertNoSignal("draft")
// These kinds of event, in this order
events.assertEventTypes(PatchElements::class, PatchSignals::class)
```

Most checks look only at what they ask about, so another patch in the route leaves them green.
`assertEventTypes` and `assertExactly` check the whole stream. `assertSignal` works out the final
value the way the browser does, applying every signal patch in order.

When the whole stream matters, check all of it with `assertExactly`:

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

A failed check prints the whole stream, so you see what the route really sent.

## Send signals in a test

On Spring, `mvc.datastar` takes the signals as its third argument, as above. On Ktor, send them
as a JSON body, the way Datastar's client does:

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

Without `contentType(ContentType.Application.Json)`, the body is plain text, and `readSignals`
refuses it.

## An answer that is not a stream

`respondElements`, `respondSignals` and `respondScript` answer with one body, not a stream. Their
options travel in the headers, so pass the headers to `datastarEvents` too:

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

On Spring, pass `response::getHeader` from `MockMvcTester`, or `result.responseHeaders::getFirst`
from `WebTestClient`.

## A stream that stays open

A [live view](/live-views/#a-live-view) keeps its stream open and sends a patch when a command
arrives on another request. To test that, open the stream with `LiveDatastarStream`, send the
command, and wait for the patch:

```kotlin sample=test
private val http = HttpClient.newHttpClient()

private fun post(url: String) {
    val request =
        HttpRequest
            .newBuilder(URI(url))
            .POST(HttpRequest.BodyPublishers.noBody())
            .build()
    http.send(request, HttpResponse.BodyHandlers.discarding())
}

@Test
fun `a click reaches the page that is already open`() =
    runTest {
        val count = MutableStateFlow(0)
        val server =
            embeddedServer(CIO, port = 0, host = "127.0.0.1") {
                routing {
                    get("/count") {
                        call.respondDatastar {
                            count.collect { patchSignals("count" to it) }
                        }
                    }
                    post("/increment") {
                        count.value++
                        call.respond(HttpStatusCode.NoContent)
                    }
                }
            }.start()
        val origin = "http://127.0.0.1:${server.engine.resolvedConnectors().first().port}"

        try {
            LiveDatastarStream.open(URI("$origin/count")).use { page ->
                page.awaitSignal("count", 0)
                post("$origin/increment")
                page.awaitSignal("count", 1)
            }
        } finally {
            server.stop()
        }
    }
```

`LiveDatastarStream.open` connects to a URL, so it needs a real server on a real port. On Spring
Boot, use `@SpringBootTest(webEnvironment = RANDOM_PORT)` and `@LocalServerPort`. It takes the
signals second, as `mvc.datastar` does, `{}` if you give none. Each `await` waits up to five
seconds for what it asks for.

## One trap on Ktor

If the block given to `respondDatastar` throws, Ktor's test host still answers `200` with the events
sent before the exception, and the test does not see the exception. So check the last event you
expect, or the whole stream with `assertExactly`.
