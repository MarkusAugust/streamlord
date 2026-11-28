---
title: "Ktor, in depth"
description: "How each Ktor engine ends a failed stream, what Streamlord does to cut the connection, and the edge cases of a client that leaves."
---

Read this if you deploy on Tomcat, Jetty or Netty, or a stream's failure or a vanished client must end the way you expect. [Ktor](/ktor/) shows the shapes; this page keeps the engine details behind two of them.

## How a failed stream ends

A block that throws ends the stream: the frames it sent go out, and the connection is then cut,
which Datastar's client retries. Ktor offers a writer no way to wait for the engine to send what it
was given, and without one CIO dropped the last frames, or the whole response, and Netty often
ended a failed response as if it had finished. So a failure waits a moment for the engine, at most
a second for a reader who stopped reading, before it is thrown on. Over 200 failures on CIO and
on Netty, on a local socket, every frame arrived and every stream was cut; under heavy load that
is not a promise. Catch what you can inside the block and send the page what it should show.

CIO and Netty cut the connection themselves. Tomcat and Jetty end a failed response with its last
chunk, as if it had finished, and Datastar's client does not retry a stream that finished, so
Streamlord cuts the connection under them: Tomcat 10.1 and 11, Jetty 12 from Ktor 3.3 and Jetty 11
before it, over HTTP/1.1 and HTTP/2, where only the stream is reset. It reaches into the engine by
reflection to do it, since no API Ktor has does, and on Tomcat it waits until Ktor has completed the
request. Ktor's javax engine, `ktor-server-tomcat` on Tomcat 9, is cut the same way over HTTP/1.1. On
a Tomcat connector set to keep its facades (`discardFacades = false`) Streamlord cuts nothing. On
another engine, or if an engine's insides move,
nothing is cut either, and the stream ends as the engine ends it; catching the failure inside the
block is then the only way to tell the page.

On Ktor's servlet engine, jakarta or javax, which Tomcat runs and a WAR deploys, Streamlord also
holds the failure back until the engine's response writer is done: a failed stream ends its body as
if it had finished, which Ktor waits for its writer to take, and `respondDatastar` throws the
failure once the writer is done, whatever was thrown, a `CancellationException` included. The
frames get the same second as on any other engine; a writer still held by a reader who stopped
reading is then stopped. Should a later Ktor hide its writer, Streamlord waits for what the response
started instead, for as long as it runs, and stops none of it, as that may be the application's own.

With `discardFacades = false` Streamlord cuts nothing, so a failed stream ends there as if it had
finished, with its last chunk, and Datastar's client does not retry it. Leave the setting at its
default, or catch the failure inside the block and tell the page.

On Netty, keep the heartbeat on, or write within ten seconds of the open: Netty sends no headers
before the first byte of the body, and closes a response that has written nothing for ten seconds,
with no headers at all, while the handler waits on. `heartbeat = null` there is for a stream that
writes at once.

## When the client leaves, in detail

Ktor does not cancel a handler because its client has gone. A stream that keeps writing ends
when a write fails with an `IOException`, which usually takes a few writes after the client left:
the first ones still land in the operating system's buffer. The heartbeat, on by default, makes a
stream that waits write too, so it ends a few heartbeats after the client left. With the heartbeat
off, a stream that waits for an event that has not happened yet waits on with nobody listening.

Ktor's `HttpRequestLifecycle` plugin, which [the Ktor page](/ktor/#when-the-client-leaves) installs, works on the CIO and Netty engines. It does nothing under `testApplication`, and on
CIO it does nothing for an HTTP/1.0 request or one that sends `Connection: close`, because CIO
stops watching such a connection once the request is read. Install it on the routes that stream
rather than on the whole application: a short request is better left to finish what it started.
