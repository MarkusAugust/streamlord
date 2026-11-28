---
title: "Install Streamlord"
description: "You need one artifact, two if you want the DSL, three at most. Here is which."
---

**Most projects take two.** One adapter for your framework, plus `streamlord-html` if you want to
write markup in Kotlin. A third only when you want your [signals](/words/#signal) as data classes.

Start by copying the block for your framework, and read the rest of this page only if you want to
know why.

## Ktor

The adapter does not bring Ktor: your build already has `ktor-server-core` and an engine such as
`ktor-server-cio`, which [your first stream](/first-stream/) runs on.

```kotlin tab="Gradle" group=install label="Build tool" sample=none
dependencies {
    implementation("io.github.markusaugust.streamlord:streamlord-ktor:0.23.0")
    implementation("io.github.markusaugust.streamlord:streamlord-html:0.23.0")
    // Optional, for your signals as data classes:
    // implementation("io.github.markusaugust.streamlord:streamlord-json-kotlinx:0.23.0")
}
```

```xml tab="Maven" group=install
<dependency>
  <groupId>io.github.markusaugust.streamlord</groupId>
  <artifactId>streamlord-ktor</artifactId>
  <version>0.23.0</version>
</dependency>
<dependency>
  <groupId>io.github.markusaugust.streamlord</groupId>
  <artifactId>streamlord-html</artifactId>
  <version>0.23.0</version>
</dependency>
<!-- Optional, for your signals as data classes:
<dependency>
  <groupId>io.github.markusaugust.streamlord</groupId>
  <artifactId>streamlord-json-kotlinx</artifactId>
  <version>0.23.0</version>
</dependency>
-->
```

## Spring WebMVC or WebFlux (Spring Boot 4)

```kotlin tab="Gradle" group=install label="Build tool" sample=none
dependencies {
    implementation("io.github.markusaugust.streamlord:streamlord-spring:0.23.0")
    implementation("io.github.markusaugust.streamlord:streamlord-html:0.23.0")
    // Optional, for your signals as data classes:
    // implementation("io.github.markusaugust.streamlord:streamlord-json-jackson:0.23.0")
}
```

```xml tab="Maven" group=install
<dependency>
  <groupId>io.github.markusaugust.streamlord</groupId>
  <artifactId>streamlord-spring</artifactId>
  <version>0.23.0</version>
</dependency>
<dependency>
  <groupId>io.github.markusaugust.streamlord</groupId>
  <artifactId>streamlord-html</artifactId>
  <version>0.23.0</version>
</dependency>
<!-- Optional, for your signals as data classes:
<dependency>
  <groupId>io.github.markusaugust.streamlord</groupId>
  <artifactId>streamlord-json-jackson</artifactId>
  <version>0.23.0</version>
</dependency>
-->
```

That is the whole answer. `streamlord-core` arrives with the adapter, so you never name it.

## The three questions

**Which framework?** `streamlord-ktor` or `streamlord-spring`. Take exactly one. It is the only
one you must take, and it brings `streamlord-core` with it.

**How do you write HTML?** Take `streamlord-html` for the kotlinx.html DSL. Skip it if you write
markup as strings or render it from templates. Both work with the adapter alone, and both are
[first-class](/choosing-a-style/).

**Do you want signals as data classes?** Take one [codec](/words/#codec) module. Skip it and the built-in reader
gives you `signals.string("query")` with no dependency at all.

If you answered *framework, no, no*, you take one artifact and you are done.

## Choosing the codec

Only if you answered yes to the third question. Match what your application already has, because
the point of these modules is to reuse the JSON library you have rather than add a second one.

| Codec module | Take it when |
|---|---|
| `streamlord-json-kotlinx` | you already use kotlinx.serialization |
| `streamlord-json-jackson` | Spring Boot 4, which ships Jackson 3 (`tools.jackson`) |
| `streamlord-json-jackson2` | your application already uses Jackson 2 (`com.fasterxml`) |

## What you still have to bring

The Datastar client bundle. Streamlord is the server half; it does not ship, fetch or vendor the
JavaScript, and it has no opinion about whether you take it from a CDN or serve it from your own
static files. **1.0.5** is what this release speaks.

## Versions

JDK 21 builds Streamlord; the artifacts target JDK 17, the oldest realm both Ktor 3 and Spring
Framework 7 still tolerate. Kotlin 2.4 builds it, to the level of Kotlin 2.2, so a project on
Kotlin 2.2 or newer compiles against it; Boot 4.0 manages 2.2, and the documentation's examples are
compiled with 2.2 on every build. The Ktor adapter runs on Ktor 3.0 and newer. Its tests run on
the newest and on 3.0, all but the one for `HttpRequestLifecycle`, which came in 3.4. The Spring
adapter is compiled and tested against Framework 7.1 (Boot 4) on every build. Boot 3 is not
supported.

The warnings for older Ktor engines, the Jackson and Netty versions your scanner will report, what
each module brings and why there is no single artifact are on
[Install and modules, in depth](/install-in-depth/).
