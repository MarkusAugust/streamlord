---
title: "Show a loading indicator"
description: "One data-indicator for a whole table widget, so a press shows at once that a request is on its way."
---

> *A man who goes quiet in the middle of a fight is either dead or thinking. Say which.*
>
> Gorvek of Bonereach

A reader who presses a button and sees nothing presses it again. `data-indicator` turns a signal
on while a request is on its way and off when it is over. This guide builds one indicator for a
table with pages, a sort and a page size. Everything was tried in Chrome 157 with Datastar 1.0.5.

## One indicator for a whole widget

The element around the controls sends every request of the widget, the controls only set signals,
and one indicator on that element covers it all:

```kotlin tab="kotlinx.html DSL" group=markup label="Markup style" sample=declarations
val loadOrders =
    get("/orders") {
        filterSignals = SignalFilter.include("^orders\\.(page|sort|size)$")
        retryMaxCount = 2
    }

fun FlowContent.ordersWidget() {
    div {
        id = "orders"
        dataSignals("{orders: {page: 1, sort: 'date', size: 10, _unreachable: false}}")
        dataIndicator("orders._loading")
        dataAttr("aria-busy", signal("orders._loading") + " ? 'true' : 'false'")
        dataOnClick("!evt.defaultPrevented && evt.target.closest('button') && " + loadOrders)
        dataOnChange("evt.target.closest('select') && " + loadOrders)
        dataOnFetch(
            "evt.detail.el === el && ['started', 'retries-failed'].includes(evt.detail.type) && (" +
                setExpr("orders._unreachable", "evt.detail.type === 'retries-failed'") + ")",
        )
        dataInit(loadOrders)
        p {
            hidden = true
            dataAttr("hidden", "!" + signal("orders._loading"))
            +"Loading…"
        }
        p {
            hidden = true
            dataAttr("hidden", "!" + signal("orders._unreachable"))
            +"The orders could not be reached. Press any button to try again."
        }
        div {
            id = "orders-table"
            +"Loading the orders…"
        }
    }
}
```

```kotlin tab="String" group=markup sample=declarations
val ordersWidgetHtml =
    $$"""
    <div id="orders"
         data-signals="{orders: {page: 1, sort: 'date', size: 10, _unreachable: false}}"
         data-indicator="orders._loading"
         data-attr:aria-busy="$orders._loading ? 'true' : 'false'"
         data-on:click="!evt.defaultPrevented && evt.target.closest('button') && @get('/orders', {filterSignals: {include: /^orders\.(page|sort|size)$/}, retryMaxCount: 2})"
         data-on:change="evt.target.closest('select') && @get('/orders', {filterSignals: {include: /^orders\.(page|sort|size)$/}, retryMaxCount: 2})"
         data-on:datastar-fetch="evt.detail.el === el && ['started', 'retries-failed'].includes(evt.detail.type) && ($orders._unreachable = evt.detail.type === 'retries-failed')"
         data-init="@get('/orders', {filterSignals: {include: /^orders\.(page|sort|size)$/}, retryMaxCount: 2})">
        <p hidden data-attr:hidden="!$orders._loading">Loading…</p>
        <p hidden data-attr:hidden="!$orders._unreachable">The orders could not be reached. Press any button to try again.</p>
        <div id="orders-table">Loading the orders…</div>
    </div>
    """.trimIndent()
```

```html tab="Template" group=markup
<div id="orders"
     data-signals="{orders: {page: 1, sort: 'date', size: 10, _unreachable: false}}"
     data-indicator="orders._loading"
     data-attr:aria-busy="$orders._loading ? 'true' : 'false'"
     data-on:click="!evt.defaultPrevented && evt.target.closest('button') && @get('/orders', {filterSignals: {include: /^orders\.(page|sort|size)$/}, retryMaxCount: 2})"
     data-on:change="evt.target.closest('select') && @get('/orders', {filterSignals: {include: /^orders\.(page|sort|size)$/}, retryMaxCount: 2})"
     data-on:datastar-fetch="evt.detail.el === el && ['started', 'retries-failed'].includes(evt.detail.type) && ($orders._unreachable = evt.detail.type === 'retries-failed')"
     data-init="@get('/orders', {filterSignals: {include: /^orders\.(page|sort|size)$/}, retryMaxCount: 2})">
    <p hidden data-attr:hidden="!$orders._loading">Loading…</p>
    <p hidden data-attr:hidden="!$orders._unreachable">The orders could not be reached. Press any button to try again.</p>
    <div id="orders-table">Loading the orders…</div>
</div>
```

The messages start out `hidden`, and `data-attr:hidden` shows them. The table's controls set
signals and send nothing themselves, and the answer is the table:

```kotlin tab="kotlinx.html DSL" group=markup label="Markup style" sample=declarations
fun TagConsumer<*>.ordersTable(
    rows: List<Order>,
    page: Int,
    lastPage: Int,
    sort: String,
    size: Int,
) {
    div {
        id = "orders-table"
        button {
            attributes["aria-pressed"] = (sort == "who").toString()
            dataOnClick(statements(set("orders.sort", "who"), set("orders.page", 1)))
            +"Sort by who"
        }
        select {
            dataBind("orders.size")
            dataOnChange(set("orders.page", 1))
            for (n in listOf(10, 25)) {
                option {
                    selected = n == size
                    +"$n"
                }
            }
        }
        table {
            tbody {
                for (row in rows) {
                    tr {
                        td { +"${row.id}" }
                        td { +row.who }
                        td { +row.what }
                    }
                }
            }
        }
        p { +"Page $page of $lastPage" }
        if (page > 1) {
            button {
                dataOnClick(set("orders.page", page - 1))
                +"Previous page"
            }
        }
        if (page < lastPage) {
            button {
                dataOnClick(set("orders.page", page + 1))
                +"Next page"
            }
        }
    }
}
```

```kotlin tab="String" group=markup sample=declarations
fun ordersTableHtml(
    rows: List<Order>,
    page: Int,
    lastPage: Int,
    sort: String,
    size: Int,
): Html {
    val body = rows.map { interpolate { """<tr><td>${+it.id}</td><td>${+it.who}</td><td>${+it.what}</td></tr>""" } }.joinToHtml()
    val sizes =
        listOf(10, 25)
            .map { interpolate { if (it == size) """<option selected>${+it}</option>""" else """<option>${+it}</option>""" } }
            .joinToHtml()
    val previous = interpolate { $$"""<button data-on:click="$orders.page = $${+(page - 1)}">Previous page</button>""" }
    val next = interpolate { $$"""<button data-on:click="$orders.page = $${+(page + 1)}">Next page</button>""" }
    val buttons = listOfNotNull(previous.takeIf { page > 1 }, next.takeIf { page < lastPage }).joinToHtml()
    return interpolate {
        $$"""
        <div id="orders-table">
            <button aria-pressed="$${+(sort == "who")}" data-on:click="$orders.sort = 'who'; $orders.page = 1">Sort by who</button>
            <select data-bind="orders.size" data-on:change="$orders.page = 1">$${+sizes}</select>
            <table><tbody>$${+body}</tbody></table>
            <p>Page $${+page} of $${+lastPage}</p>$${+buttons}
        </div>
        """.trimIndent()
    }
}
```

```html tab="Template" group=markup
<div id="orders-table">
    <button aria-pressed="{{ sort == 'who' }}" data-on:click="$orders.sort = 'who'; $orders.page = 1">Sort by who</button>
    <select data-bind="orders.size" data-on:change="$orders.page = 1">
        {% for n in [10, 25] %}<option{% if n == size %} selected{% endif %}>{{ n }}</option>{% endfor %}
    </select>
    <table><tbody>
        {% for row in rows %}<tr><td>{{ row.id }}</td><td>{{ row.who }}</td><td>{{ row.what }}</td></tr>{% endfor %}
    </tbody></table>
    <p>Page {{ page }} of {{ lastPage }}</p>
    {% if page > 1 %}<button data-page="{{ page - 1 }}" data-on:click="$orders.page = Number(el.dataset.page)">Previous page</button>{% endif %}
    {% if page < lastPage %}<button data-page="{{ page + 1 }}" data-on:click="$orders.page = Number(el.dataset.page)">Next page</button>{% endif %}
</div>
```

```kotlin tab="Ktor" group=adapter label="Adapter" sample=ktor-routing
get("/orders") {
    val signals = call.readSignals().obj("orders")
    val sort = signals?.string("sort") ?: "date"
    val size = signals?.int("size") ?: 10
    val lastPage = orderBook.lastPage(size)
    val page = (signals?.int("page") ?: 1).coerceIn(1, lastPage)
    call.respondElements(elements { ordersTable(orderBook.page(page, sort, size), page, lastPage, sort, size) })
}
```

```kotlin tab="Spring" group=adapter sample=spring
@GetMapping("/orders")
fun orders(request: HttpServletRequest): ResponseEntity<String> {
    val signals = request.readSignals().obj("orders")
    val sort = signals?.string("sort") ?: "date"
    val size = signals?.int("size") ?: 10
    val lastPage = orderBook.lastPage(size)
    val page = (signals?.int("page") ?: 1).coerceIn(1, lastPage)
    return datastarElements(elements { ordersTable(orderBook.page(page, sort, size), page, lastPage, sort, size) })
}
```

The String tab builds its rows with `interpolate`, which escapes what the database holds, as
[Strings](/strings/#values-from-outside) explains. In the Template tab the engine escapes
`{{ }}`, and a value a button sets is read from an attribute, as
[Templates](/templates/#do-not-render-a-value-into-an-expression) explains. A page that no longer
exists is brought back into range with `coerceIn`, and an element in the answer that sets
`$orders.page` tells the page so, as [Signals](/signals/#signals-in-a-plain-answer) shows.

### How it works

A press on Next page runs the button's own `data-on:click`, which sets `$orders.page`, and then
the click reaches `#orders`, which sends the request. Every request of the widget comes from
`#orders`, so its one `data-indicator` counts them all: a press while another request was on its
way cancelled the older one, and the indicator stayed `true` until the newer one was over.

That cancelling is why the page travels in a signal and not in the URL. Datastar cancels a request
with the same method to the same URL as written, so `@get('/orders?page=3')` and
`@get('/orders?page=2')` both run, and the slower answer lands last. `filterSignals` sends the
signals the server reads and no others, as [Caching](/caching/#which-signals-go-in-the-url)
explains. The first view is the `data-init`, written after the `data-indicator` on the same
element. [The widget in full](/loading-indicators-in-depth/#how-the-widget-works-in-full) has the
rest, and [Controls that need more](/loading-indicators-in-depth/#controls-that-need-more) has a
delete button, a form and two widgets on one page.

## A request that fails

A request whose answer is an error, a 404 or a 500, is over and the indicator goes out, but the
client reads the body of a `200` and of nothing else, so the table stays as it was and says
nothing. Answer a failure the widget can show as a `200`, with the table's id, a button, and
`Cache-Control: no-store`:

```kotlin tab="kotlinx.html DSL" group=markup label="Markup style" sample=declarations
fun TagConsumer<*>.ordersFailed() {
    div {
        id = "orders-table"
        p { +"The orders could not be read." }
        button { +"Try again" }
    }
}
```

```kotlin tab="String" group=markup sample=declarations
val ordersFailedHtml =
    """<div id="orders-table"><p>The orders could not be read.</p><button>Try again</button></div>"""
```

```html tab="Template" group=markup
<div id="orders-table"><p>The orders could not be read.</p><button>Try again</button></div>
```

```kotlin tab="Ktor" group=adapter label="Adapter" sample=ktor-routing
get("/orders") {
    val page = call.readSignals().obj("orders")?.int("page") ?: 1
    try {
        val rows = orderBook.page(page, "date", 10)
        call.respondElements(elements { ordersTable(rows, page, orderBook.lastPage(10), "date", 10) })
    } catch (e: java.sql.SQLException) {
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.respondElements(elements { ordersFailed() })
    }
}
```

```kotlin tab="Spring" group=adapter sample=spring
@GetMapping("/orders")
fun ordersOrFailure(
    request: HttpServletRequest,
    response: HttpServletResponse,
): ResponseEntity<String> {
    val page = request.readSignals().obj("orders")?.int("page") ?: 1
    return try {
        val rows = orderBook.page(page, "date", 10)
        datastarElements(elements { ordersTable(rows, page, orderBook.lastPage(10), "date", 10) })
    } catch (e: java.sql.SQLException) {
        response.setHeader("Cache-Control", "no-store")
        datastarElements(elements { ordersFailed() })
    }
}
```

The `catch` names the failure of the query and nothing wider, so a cancelled request still ends as
Ktor and Spring mean it to. A server that cannot be reached gives no answer to show, and
[the retry detail](/loading-indicators-in-depth/#a-server-that-cannot-be-reached) says how the
widget gives up.

## What data-indicator follows

The signal is `false` until the element's request starts, `true` while it runs, and `false` again
when it is over. For a stream, over means the stream closed. For one HTML or JSON answer, it means
the answer has been patched in:

```kotlin tab="kotlinx.html DSL" group=markup label="Markup style" sample=declarations
fun FlowContent.archiveOrders() {
    button {
        dataIndicator("orders._archiving")
        dataOnClick(post("/orders/archive"))
        +"Archive"
    }
    p {
        hidden = true
        dataAttr("hidden", "!" + signal("orders._archiving"))
        +"Archiving…"
    }
}
```

```kotlin tab="String" group=markup sample=declarations
val archiveOrdersHtml =
    $$"""
    <button data-indicator="orders._archiving" data-on:click="@post('/orders/archive')">Archive</button>
    <p hidden data-attr:hidden="!$orders._archiving">Archiving…</p>
    """.trimIndent()
```

```html tab="Template" group=markup
<button data-indicator="orders._archiving" data-on:click="@post('/orders/archive')">Archive</button>
<p hidden data-attr:hidden="!$orders._archiving">Archiving…</p>
```

It follows the requests of its own element and no other. Datastar's reference says only that the
signal is true "while a fetch request is in flight"; the 1.0.5 client skips any request whose
element is not the one the attribute stands on. That is why the widget lets one element send.

The message starts out `hidden`, with `data-attr:hidden` taking over, and not `style="display:
none"` with `data-show`: a Content Security Policy without `'unsafe-inline'` refuses a `style`
attribute. [In depth](/loading-indicators-in-depth/) has the other rules: one name for one element,
the indicator before `data-init`, a name that stays in the browser, and the requests that keep it
on.
