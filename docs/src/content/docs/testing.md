---
title: "Test an endpoint"
description: "Assert the events your endpoint sent, in Ktor and in Spring WebMVC, without a browser."
---

> *A blade is not sharp because the smith says so. It is sharp because it has cut.*
>
> Gorvek of Bonereach

One question this page answers: how do I assert that my endpoint sent the events I meant? Run it
in the same process and read the body back as events. No browser is needed.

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

Needs `ktor-server-test-host` and `streamlord-test` in `testImplementation`. A mistake a response
test cannot see, such as an interpolated signal in markup, is caught by
[the analysis](/analysis/) in CI, which reads your sources instead of your responses.

### An exception in the stream does not fail the test

When the block given to `respondDatastar` throws, Ktor's test host (3.6.0 and 3.6.1) answers 200 with the events sent
before the exception, and the exception reaches neither your route nor the test. A real server
passes it on and logs it. Make the handler above crash between its two events, and
`assertPatchElements` still passes; `assertSignal("heads", 13)` is what fails, because the signal
never came. So assert the last event you expect as well, or the whole stream with
[`assertExactly`](#every-assertion-ignores-what-it-did-not-ask-about).

### Keep a streamed test response under 1 MiB on Ktor 3.6.0

The test host in Ktor 3.6.0 hangs on a streamed response of 1 MiB or more (3.6.1 no longer does), and the test fails
after a minute with `UncompletedCoroutinesError`. Streamed means `respondBytesWriter`,
`respondTextWriter`, and so `respondDatastar`; a plain `respondText` is not affected, and neither
is a real server. It is a Ktor bug, [KTOR-9968](https://youtrack.jetbrains.com/issue/KTOR-9968).
Keep the data in a test small enough that the whole stream stays under 1 MiB; it is rare for a
test to need more than a few events to say what it means.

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

An `ExecuteScript` goes on the wire as the element patch that appends its `<script>` to `body`,
and comes back as a `PatchElements`. So `assertEventTypes` refuses `ExecuteScript::class` rather
than never matching it, and `assertNoPatchElements()` with no arguments fails on a stream that ran
a script.

## Check the signals the stream set

`assertSignal` folds every signal patch the way the Datastar client merges one. A signal set and
then changed reads as its last value, a signal removed with `null` is gone, and `onlyIfMissing`
does not overwrite what was already there, leaf by leaf. Numbers are compared by value, so `13`
and `13.0` are the same signal, as they are in the browser. A nested one is reached with dots:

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

Every assertion above works on it. HTML is one element patch with the selector, mode, namespace
and view transition its headers give it, and JSON one signal patch, which `assertSignal` folds.
JavaScript is the `<script>` the client appends to the head, with the attributes of its header, and
comes back as the element patch that appends it. An answer of any other type is read as a stream,
as the client reads it. On Spring, hand over `response::getHeader` of the `MockHttpServletResponse`
that `MockMvcTester` gives you, or `result.responseHeaders::getFirst` of the result of a
`WebTestClient` or a `RestTestClient`.

## The same, in Spring WebMVC

Needs `streamlord-test` and `spring-test` in `testImplementation`, and `assertj-core` for
`MockMvcTester`. On Spring Boot 4, `spring-boot-starter-webmvc-test` brings all but
`streamlord-test`.

### Through the controller, with MockMvcTester

There are three ways in. `MockHttpServletResponse` tests a stream alone, with no server. The
`MockMvcTester` below tests the route: the status, the headers and the answers of
`StreamlordExceptionHandler`. `RestTestClient` with `datastarRequestFactory()` suits tests that
already use it. All three are in [Testing in other setups](/testing-other-setups/).

A stream runs in an async cycle of its own, and the body is empty until the test has waited for it
and dispatched the result. `exchange()` does that once, which is enough for an ordinary
controller. A `suspend` controller runs in one async cycle and its stream in a second, and
`exchange()` returns after the first, while the stream may not have written anything yet.
`MockMvcTester.datastar(method, uri, signals)`, which ships in `streamlord-spring`, keeps
dispatching until the stream has ended. It sends the `Accept` and `Datastar-Request` headers
Datastar's client sends, and the signals in the `datastar` query parameter for GET and DELETE and
as a JSON body otherwise. Spring Boot 4 configures a `MockMvcTester` for `@WebMvcTest` and
`@AutoConfigureMockMvc`. `@WebMvcTest` loads your controller but not your `@Configuration`, so
add `@Import` of the class that declares the `Streamlord` bean, or the context fails with no bean
of that type. `MockMvcTester.of(controller)` builds one without Boot:

```kotlin sample=spring-test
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

A bad request fails where the controller reads the signals. Read before `datastarStream`, a body
over the limit or not JSON gives the `413` or `400` at once. A failure after the first event has
no status to give, so `assertThat(result).hasFailed()` passes. [What the MockMvcTester
answers](/testing-other-setups/#what-the-mockmvctester-answers) has the rest.

## Other setups

[Testing in other setups](/testing-other-setups/) has a stream that stays open, `RestTestClient`,
WebFlux, a test with no framework, and the decoder behind every assertion. A few older anchors
point there:

#### A function that returns its events

A function that returns a list of events needs no route:
[see how](/testing-other-setups/#a-function-that-returns-its-events).

#### A header set while the stream runs

A `ConcurrentModificationException` in a test of a compressing stream:
[the cause and the fix](/testing-other-setups/#a-header-set-while-the-stream-runs).

#### A stream that stays open

A live page holds a stream open, and `LiveDatastarStream` reads it as it arrives:
[the test](/testing-other-setups/#a-stream-that-stays-open).
