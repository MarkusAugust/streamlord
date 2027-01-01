---
title: "Install Streamlord"
description: "Add the adapter for your framework to your build and the Datastar script to your page, and, when you like, the check in your editor and your build."
---

## 1. Add the adapter

### Ktor

```kotlin tab="Gradle" group=install label="Build tool" sample=none
dependencies {
    implementation(platform("no.sobernetics.streamlord:streamlord-bom:1.0.0-rc2"))
    implementation("no.sobernetics.streamlord:streamlord-ktor")
    implementation("no.sobernetics.streamlord:streamlord-kotlinx-html")
}
```

```xml tab="Maven" group=install
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>no.sobernetics.streamlord</groupId>
      <artifactId>streamlord-bom</artifactId>
      <version>1.0.0-rc2</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>
<dependencies>
  <dependency>
    <groupId>no.sobernetics.streamlord</groupId>
    <artifactId>streamlord-ktor</artifactId>
  </dependency>
  <dependency>
    <groupId>no.sobernetics.streamlord</groupId>
    <artifactId>streamlord-kotlinx-html</artifactId>
  </dependency>
</dependencies>
```

Ktor itself is not included: your build has `ktor-server-core` and an engine, such as
`ktor-server-cio`.

### Spring Boot 4

```kotlin tab="Gradle" group=install label="Build tool" sample=none
dependencies {
    implementation(platform("no.sobernetics.streamlord:streamlord-bom:1.0.0-rc2"))
    implementation("no.sobernetics.streamlord:streamlord-spring")
    implementation("no.sobernetics.streamlord:streamlord-kotlinx-html")
}
```

```xml tab="Maven" group=install
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>no.sobernetics.streamlord</groupId>
      <artifactId>streamlord-bom</artifactId>
      <version>1.0.0-rc2</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>
<dependencies>
  <dependency>
    <groupId>no.sobernetics.streamlord</groupId>
    <artifactId>streamlord-spring</artifactId>
  </dependency>
  <dependency>
    <groupId>no.sobernetics.streamlord</groupId>
    <artifactId>streamlord-kotlinx-html</artifactId>
  </dependency>
</dependencies>
```

This works for WebMVC and for WebFlux. On WebFlux Spring itself needs two more libraries to answer
with a `Flow` and to call a `suspend` handler, both in versions Boot manages:

```kotlin sample=none
implementation("org.jetbrains.kotlinx:kotlinx-coroutines-reactor")
implementation("org.jetbrains.kotlin:kotlin-reflect")
```

Without them a stream is empty and the handler answers `500`, with a `NullPointerException` in the
log.

### What each line is

- **`streamlord-bom`** holds every Streamlord module at one release, so each runs on the core it
  was built with. The modules after it take no version: one written on a module wins over the BOM
  on Maven and under Spring Boot's dependency-management plugin. On Maven, put the lines into your
  POM's own `<dependencyManagement>` and `<dependencies>`. The plugin of step 3 keeps its version,
  on Gradle and Maven alike, since a BOM does not reach plugins.
- **`streamlord-ktor` or `streamlord-spring`** is the adapter; you need exactly one.
- **`streamlord-kotlinx-html`** lets you write HTML in Kotlin with the kotlinx.html DSL. Leave it out for
  strings or templates.

### What to import

The examples on these pages leave their imports out. These are the packages they use:

| Import | What is in it |
|---|---|
| `no.sobernetics.streamlord.ktor.*` | Ktor's calls: `respondDatastar`, `readSignals`, `StreamlordPlugin` |
| `no.sobernetics.streamlord.spring.*` | Spring's calls: `datastarStream`, `readSignals`, `StreamlordExceptionHandler` |
| `no.sobernetics.streamlord.html.*` | the kotlinx.html DSL: `dataOnClick`, `signal`, `post`, `patchElements { }`, and the options of an action, `FetchOptions` |
| `kotlinx.html.*` | the tags themselves and their attributes: `div`, `li`, `id` |
| `no.sobernetics.streamlord.core.application.*` | `Streamlord`, the instance and its settings, such as `StreamAuthorization` |
| `no.sobernetics.streamlord.core.domain.*` | the values the calls take, such as `ElementPatchMode`, and the events themselves, `DatastarEvent`, `PatchElements` and `PatchSignals` |
| `no.sobernetics.streamlord.core.port.driving.*` | `DatastarStream`, the stream a handler writes to, and `patchSignals` of a class |
| `no.sobernetics.streamlord.core.json.*` | JSON values and how they are written: `JsonValue`, `JsonObject`, `JsonWriter` |
| `no.sobernetics.streamlord.core.*` | `StreamlordException` and the exceptions a handler answers, such as `SignalsTooLargeException` |
| `no.sobernetics.streamlord.json.kotlinx.*`, `no.sobernetics.streamlord.json.jackson.*` | the codecs, `KotlinxSignalsCodec` and `JacksonSignalsCodec` |
| `no.sobernetics.streamlord.test.*` | the assertions of `streamlord-test` |
| `no.sobernetics.streamlord.spring.test.*` | `mvc.datastar` and the other test helpers for Spring |
| `no.sobernetics.streamlord.analysis.*` | the check as a test: `Analyzer`, `checkProject`, `IssueCode`, `Severity` |

## 2. Add Datastar to your page

Datastar runs in the browser, so your page loads it:

```html
<script type="module" src="https://cdn.jsdelivr.net/gh/starfederation/datastar@v1.0.5/bundles/datastar.js"></script>
```

This release speaks Datastar 1.0.5; you can also serve the file yourself.

## 3. Catch Datastar mistakes before the browser does

These are optional, and you can add them at any time.

**In your editor.** Install the Streamlord plugin for VS Code or IntelliJ IDEA. It marks a broken
Datastar expression or an unescaped value as you type. See [Install the plugin](/editors/#install-the-plugin).

**In your build.** Add the check, so CI fails on the same mistakes:

```kotlin tab="Gradle" group=install label="Build tool" sample=none
plugins {
    id("no.sobernetics.streamlord") version "1.0.0-rc2"
}
```

```xml tab="Maven" group=install
<build>
  <plugins>
    <plugin>
      <groupId>no.sobernetics.streamlord</groupId>
      <artifactId>streamlord-check</artifactId>
      <version>1.0.0-rc2</version>
      <executions>
        <execution>
          <goals><goal>check</goal></goals>
        </execution>
      </executions>
    </plugin>
  </plugins>
</build>
```

`./gradlew check` or `mvn verify` then checks your pages, templates and Kotlin code. It needs Gradle
8.8 or Maven 3.9, and Java 17. See [Check the same in CI](/editors/#check-the-same-in-ci).

Next: [send your first stream](/first-stream/).

## Later, if you need it

**Reading values into a data class.** Datastar sends the page's values, its signals, to your server.
Reading one at a time needs no module; for a data class of your own, add the module for the JSON
library you already use:

| You already use | Add |
|---|---|
| kotlinx.serialization | `streamlord-json-kotlinx` |
| Jackson 3, as Spring Boot 4 does | `streamlord-json-jackson` |
| Jackson 2 | `streamlord-json-jackson2` |

Jackson reads a Kotlin class only with its Kotlin module on the classpath:
`tools.jackson.module:jackson-module-kotlin` for Jackson 3, and
`com.fasterxml.jackson.module:jackson-module-kotlin` for Jackson 2.

**Datastar Pro.** `streamlord-kotlinx-html-datastar-pro` adds DSL helpers for the Pro attributes, such as
`dataPersist`. It does not include Pro: the helpers do nothing until you load the Pro script you
bought a licence for.

**Ktor 3.0 on Netty, Tomcat or Jetty.** The engine versions Ktor 3.0 brings have known
vulnerabilities. Move to Ktor 3.6. On Netty or Tomcat you may instead raise Netty to 4.1.141.Final
or Tomcat to the newest 10.1; Jetty 11 has no fixed release.

**Versions.** Kotlin 2.3 or newer, JDK 17 or newer, Ktor 3.0 or newer, Spring Boot 4.1 or newer.
Spring Boot 4.0 manages Kotlin 2.2; raise it to 2.3.21 with `kotlin.version` under Boot's parent
POM. Without the parent, import `kotlin-bom` 2.3.21 before Boot's BOM and set `kotlin-maven-plugin`
to 2.3.21; on Gradle, set the Kotlin plugin's version. Spring Boot 3 is not supported. Under
`io.spring.dependency-management`, Boot's Jackson wins; raise it with `jackson-bom.version`
(`jackson-2-bom.version` for Jackson 2), not a Jackson `platform(...)`.
