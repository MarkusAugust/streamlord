---
title: "Install Streamlord"
description: "Two steps: add the adapter for your framework to your build, and add the Datastar script to your page."
---

## 1. Add the adapter

Pick the block for your framework.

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

Ktor itself is not included. Your build already has `ktor-server-core` and an engine, such as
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

- **`streamlord-ktor` or `streamlord-spring`** is the adapter. You always need exactly one.
- **`streamlord-html`** lets you write HTML in Kotlin with the kotlinx.html DSL. If you write HTML
  as strings or with a template engine, leave it out.

## 2. Add Datastar to your page

Streamlord runs on your server. Datastar runs in the browser, so your page loads it:

```html
<script type="module" src="https://cdn.jsdelivr.net/gh/starfederation/datastar@v1.0.5/bundles/datastar.js"></script>
```

This release of Streamlord speaks Datastar 1.0.5. You can also serve the file yourself.

That is all you need. Next: [send your first stream](/first-stream/).

## Later, if you need it

**Reading values into a data class.** Datastar sends the values on the page, which it calls
signals, to your server. Reading them one at a time needs no extra module. To read them into a
data class of your own, add the module that matches the JSON library you already use:

| You already use | Add |
|---|---|
| kotlinx.serialization | `streamlord-json-kotlinx` |
| Jackson 3, as Spring Boot 4 does | `streamlord-json-jackson` |
| Jackson 2 | `streamlord-json-jackson2` |

**Datastar Pro.** `streamlord-html-pro` adds DSL helpers for the Pro attributes, such as
`dataPersist`. It does not include Pro itself. The helpers do nothing until you load the Pro
script you bought a licence for.

**Ktor 3.0 on Netty.** The Netty that Ktor 3.0 brings has known vulnerabilities. Move to Ktor 3.6,
or raise Netty to 4.1.141.Final in your build.

**Versions.** Kotlin 2.2 or newer, JDK 17 or newer, Ktor 3.0 or newer, Spring Boot 4. Spring Boot 3
is not supported.
