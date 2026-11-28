---
title: "Cache a one-off answer, in depth"
description: "The measured details behind the caching guide: what makes a good tag, sorting and fast presses, Ktor tags, and what the framework filters do."
---

Read this if you are choosing a version for your ETag, sorting or paging a cached table, or wondering
why a framework filter is not enough. The measurements were made in Chrome with Datastar 1.0.5,
except where a section names a server.

## What the tag has to cover

The version has to be cheaper than the rows. A counter you raise on every write is the simplest.
The time of the newest change on the page is not enough: a deleted row leaves no time behind, and
moves the rows after it onto other pages. The tag also has to cover everything else the answer
depends on. If two users see different tables at the same URL, put the user in it; and put the
version of your code in it, so that a deploy that changes the markup changes the tag.

An ETag spares the server the work, not the request. Fifty rows of three short cells, each one
`<tr><td>1001</td><td>Gorvek</td><td>three swords</td></tr>`, come to 2,952 bytes of HTML with the
table around them, and the `304` that stands in for them has headers and no body. How much the work
weighs depends on your database and your markup, not on Streamlord.

## The 304 and what it carries

Datastar reads the body of a `200` and of nothing else, and it never sees the `304`: the browser
hands it the table it kept, as a `200`. The `304` has to carry the same `ETag` and `Cache-Control`
as the `200`: RFC 9110 requires it, in section 15.4.5. A cache sent a `304` without them keeps the
ones it stored, so a browser copes, but the answer breaks the RFC, and a cache in between is owed
the rules.

## Sorting and fast presses

In Chrome with Datastar 1.0.5, a field bound to a signal on the same page gave a new URL and a full
answer after every change without the filter, and the kept table every time with it.

A table the reader can sort is the common case for sending one signal:

```html
<div data-signals="{sort: 'order'}">
    <select data-bind:sort
            data-on:change="@get('/orders?page=2', {filterSignals: {include: /^sort$/}})">
        <option value="order">Order</option>
        <option value="who">Who</option>
    </select>
</div>
```

The handler reads it with the rest of the signals, `call.readSignals().string("sort")` in Ktor,
as [Read and write signals](/signals/) shows. Each page in each sort is then a URL of its own, kept
on its own. In Chrome with Datastar 1.0.5, sorting another way gave a new URL, and sorting back
gave the very same URL as the first time, so the table kept for it was used again. The first look
at each sort is a `200`. The ETag needs no sort in it, since the browser keeps each URL apart; it
changes when the data does. Filter the sort out, as `exclude: /.*/` does, and the server never
hears it: every sort is the same URL and the same answer, and sorting does nothing.

One more thing decides where the page goes. Datastar cancels a request still running when another
goes to the same URL as written in `@get`, before the signals are added to it. With the page in
that URL, page 2 and then page 3 are two URLs, both run, and if page 2 answers last the table shows
page 2 while the reader asked for page 3. In Chrome with Datastar 1.0.5, two presses on two such
URLs both ran to the end, and two on one URL with different signals ended the first at once. So
when presses can come fast, send the page as a signal too, `{filterSignals: {include:
/^(page|sort)$/}}`, and read it from the signals: every press goes to one URL and cancels the one
before, and the cache works as before, since it keys on the URL with the signals in it. The
[live page](/live/#caching) does it this way.

## Ktor entity tags

In the Ktor sample on [the guide](/caching/#set-the-headers-on-each-adapter), `Orders` stands for
your repository: `version(page)` is the cheap question, `page(page)` the expensive one, and
`orderTable` builds the markup. Both headers are set before the check, so the `304` carries them too. `EntityTagVersion` comes with Ktor itself, in `ktor-http`, from Ktor 3.0,
and its `check` compares tags the way the RFC asks: it takes a weak tag, `W/"…"`, which promises
the same content but not the same bytes, and a list of several. It answers `If-None-Match: *` with
the table, where the RFC asks for a `304`, but no browser sends that. A header it cannot read,
such as `"a b"` or a tag with `;q=0.5` after it, makes it throw, and left alone that is a `500`;
`runCatching` reads it as no match and answers the table. Keep spaces and quotes out of your own
version too: Ktor refuses such a tag, and every request would then be answered in full.

## Spring WebMVC, the 304 and the entity

`checkNotModified` answers before any `ResponseEntity` exists, so a `Cache-Control` set on the
entity never reaches the `304`. On a real Tomcat with Spring 7.0.10, the entity's header was in the
`200` and missing from the `304`.

## max-age, measured

For thirty seconds nothing leaves the browser. In Chrome with Datastar 1.0.5, going back to a page
inside that time sent no request, and a table changed on the server in between was not seen
until the time ran out. That includes the user's own change: someone who edits an order on page 2,
goes to page 3 and back, sees the order as it was.

## What the plugins do not do

The frameworks have filters and plugins that look as if they did this for you. Each one was
tried by hand with `respondElements` or `datastarElements`, on Spring 7.0.10 and Ktor 3.6.1, and
what is said of `CachingHeaders` is also held by the tests that run this page's examples.

- **Spring's `ShallowEtagHeaderFilter`** makes the ETag from a hash of the finished body and
  answers `304` when it matches. The table is built every time, so it saves sending, not building.
  It sets no `Cache-Control`. A stream goes past it unheld, see
  [Spring WebMVC, in depth](/spring-webmvc-in-depth/#headers-and-writes-before-the-stream).
- **Ktor's `ConditionalHeaders`** answers `304` for a version you give it in `version { }`, or for
  an `ETag` already set on the response. Either way it acts after the table is built, so it saves
  sending, not building, and it sets no `Cache-Control`.
- **Ktor's `CachingHeaders`** sets `Cache-Control` by a rule of your own. A rule on the content
  type does not reach the `304`, which has none, so the `304` goes out without the
  `Cache-Control` the `200` had. A rule for every response, installed for the whole application,
  reaches the streams too: with `max-age=60` for everything, a stream went out with
  `Cache-Control: no-cache, max-age=60`. A rule for every response installed in the table's
  `route { }` alone does fit, on the `200` and the `304`; so does the header in the route, as
  above.
