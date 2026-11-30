---
title: "Install Streamlord"
description: "Two steps: add the adapter for your framework to your build, and add the Datastar script to your page."
---

## 1. Add the adapter

### Ktor

```kotlin tab="Gradle" group=install label="Build tool" sample=none
dependencies {
    implementation("io.github.markusaugust.streamlord:streamlord-ktor:0.23.0")
    implementation("io.github.markusaugust.streamlord:streamlord-html:0.23.0")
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
```

Ktor itself is not included: your build has `ktor-server-core` and an engine, such as
`ktor-server-cio`.

### Spring Boot 4

```kotlin tab="Gradle" group=install label="Build tool" sample=none
dependencies {
    implementation("io.github.markusaugust.streamlord:streamlord-spring:0.23.0")
    implementation("io.github.markusaugust.streamlord:streamlord-html:0.23.0")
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
```

This works for WebMVC and for WebFlux.

### What each line is

- **`streamlord-ktor` or `streamlord-spring`** is the adapter; you need exactly one.
- **`streamlord-html`** lets you write HTML in Kotlin with the kotlinx.html DSL. Leave it out for
  strings or templates.

## 2. Add Datastar to your page

Datastar runs in the browser, so your page loads it:

```html
<script type="module" src="https://cdn.jsdelivr.net/gh/starfederation/datastar@v1.0.5/bundles/datastar.js"></script>
```

This release speaks Datastar 1.0.5; you can also serve the file yourself.

Next: [send your first stream](/first-stream/).

## Later, if you need it

**Reading values into a data class.** Datastar sends the page's values, its signals, to your
server. To read them into a data class of your own, rather than one at a time,
add the module for the JSON library you already use:

| You already use | Add |
|---|---|
| kotlinx.serialization | `streamlord-json-kotlinx` |
| Jackson 3, as Spring Boot 4 does | `streamlord-json-jackson` |
| Jackson 2 | `streamlord-json-jackson2` |

**Datastar Pro.** `streamlord-html-pro` adds DSL helpers for the Pro attributes, such as
`dataPersist`. It does not include Pro: the helpers do nothing until you load the Pro
script you bought a licence for.

**Ktor 3.0 on Netty, Tomcat or Jetty.** The engine versions Ktor 3.0 brings have known vulnerabilities.
Move to Ktor 3.6. On Netty or Tomcat you may instead raise Netty to 4.1.141.Final or Tomcat to the
newest 10.1; Jetty 11 has no fixed release.

**Versions.** Kotlin 2.2 or newer, JDK 17 or newer, Ktor 3.0 or newer, Spring Boot 4. Spring Boot 3
is not supported. Under `io.spring.dependency-management`, Boot's Jackson wins; raise it with
Boot's `jackson-bom.version` (`jackson-2-bom.version` for Jackson 2), not a Jackson `platform(...)`.
