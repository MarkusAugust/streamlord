---
title: "Roadmap"
description: "What is planned but not shipped, in the order it will land, and what to do in your own code until each one does."
---

> *A promise is a debt, and I pay mine in iron.*
>
> Gorvek of Bonereach

Nothing on this page has shipped yet. An item leaves the page in the release that delivers it.
Nothing here changes an API you already call, except where an item says so. The order is the order
of the work, and nothing has a date.

| Order | Planned | What you do today |
|---|---|---|
| 1 | [Starter templates](#starter-templates) | copy the `demo` module |

## Starter templates

After 1.0, not before. Planned: one template repository for both adapters, with a running page and
a search that answers over the wire. It waits because a template that falls behind teaches the
wrong API.

**Until then:** copy the `demo` module in this repository. It is a real application.

## Streamlord's own build

This is not part of the order above: it waits for another project, and it changes nothing you
write. Planned: Detekt in the build, with two rules only, one against `!!` and one against a cast
that can fail. It comes once Detekt 2.0, which runs on Kotlin 2.5, is a stable release.

## Considered, not prioritised

- **A Kotlin compiler plugin for unmarked values.** The check in the build knows the type of every value
  now, which was what the compiler would have given it, and a compiler plugin has to be built for each
  Kotlin version.
- **An MCP server for agents.** An agent chooses whether to call a tool; a test and CI do not wait
  for it to choose.
- **A limit on concurrent streams.** HTTP/2 in front of the service solves what a page needs
  without a counter that can lock a reader out.
- **Delimiters for more template engines**, such as Qute or Rocker. The safe form,
  `data-value="{$name}" data-text="el.dataset.value"`, gives no finding in any of them.
- **A mode that refuses unknown signals.** The [drift check](/editors/#signals-no-page-declares)
  catches the same thing without failing every handler. Your codec can do it if you want it.
- **Slowing a stream down in the Stream Inspector.** The browser's own throttling does that
  properly.
- **A template renderer interface.** It would move `pebble.render(...)` into configuration and
  cost a module per engine, when any engine already works because Streamlord takes a `String`.
- **A typed expression in the DSL.** It would rewrite every `dataText("$count * 2")` and do nothing
  for templates. The warning for a value written into an expression covers both styles without
  changing the SDK.

## Open question

Whether the starter template is a repository of its own, or the `demo` module with a page on how to
copy it. If you have an opinion on this or anything above, the
[issue tracker](https://github.com/MarkusAugust/streamlord/issues) is the place for it.
