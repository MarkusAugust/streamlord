---
title: "Build a native image"
description: "Streamlord in a GraalVM native image: the build file, the serializers, the resources and the container."
---

> *I carry what I need and leave the rest at the gate.*

Streamlord's core uses no reflection, so it goes into a GraalVM native image as it is. Four things
need your attention, in this order.

## 1. The build file

```kotlin buildargs=demo sample=none
// build.gradle.kts
plugins {
    id("org.graalvm.buildtools.native") version "0.11.5"
    application
}

graalvmNative {
    binaries {
        named("main") {
            imageName.set("my-service")
            mainClass.set("com.example.MainKt")

            fallback.set(false)
            sharedLibrary.set(false)

            buildArgs.addAll(
                "--initialize-at-build-time=io.ktor,kotlin",
                "--initialize-at-build-time=org.slf4j.LoggerFactory",
                "--initialize-at-build-time=org.slf4j.helpers.Reporter",
                "--initialize-at-build-time=kotlinx.io",
                "--initialize-at-build-time=kotlinx.serialization.json.Json",
                "--initialize-at-build-time=kotlinx.serialization.json.JsonImpl",
                "--initialize-at-build-time=kotlinx.serialization.json.ClassDiscriminatorMode",
                "--initialize-at-build-time=kotlinx.serialization.modules.SerializersModuleKt",
                "-H:+UnlockExperimentalVMOptions",
                "-H:+InstallExitHandlers",
                "-H:+ReportUnsupportedElementsAtRuntime",
                "-H:+ReportExceptionStackTraces",
                "--initialize-at-run-time=io.ktor.utils.io.jvm.javaio.ReadingKt",
            )
        }
    }
}
```

`fallback.set(false)` makes a build that cannot be native fail, instead of quietly giving you a
JVM image. The build arguments are those of Ktor's sample,
[ktor-samples/graalvm](https://github.com/ktorio/ktor-samples/tree/main/graalvm), with its logback
line left out until you add logback, the `kotlinx.io` package in place of two of its classes, and
two lines that Ktor 3.6.1 needs. Take the list whole. The service behind this site is built with exactly
these arguments.

## 2. Name your serializers

A native image cannot look up a serializer by reading a class at run time. So name one for every
class you read signals into:

```kotlin sample=ktor-application
install(StreamlordPlugin) {
    codec = KotlinxSignalsCodec(
        serializers = mapOf(typeOf<SearchSignals>() to SearchSignals.serializer()),
    )
}
```

Add `requireNamedSerializers = true`, and a class you forgot fails in your tests, with its name,
instead of on the first real request in production:

```kotlin sample=none
KotlinxSignalsCodec(
    serializers = mapOf(typeOf<SearchSignals>() to SearchSignals.serializer()),
    requireNamedSerializers = true,
)
```

A list of your class is named as a whole:

```kotlin sample=none
typeOf<List<SearchSignals>>() to ListSerializer(SearchSignals.serializer())
```

With Jackson, register every class you read signals into for reflection, for example with
`@RegisterReflectionForBinding(SearchSignals::class)`. Spring's AOT processing does not see a class
you read with `readSignals`.

## 3. Resources you read by name

A file you load with `getResourceAsStream` is left out of the image, because only a string names
it. List it in `src/main/resources/META-INF/native-image/resource-config.json`:

```json
{
  "resources": {
    "includes": [
      { "pattern": "\\Qindex.json\\E" }
    ]
  }
}
```

## 4. The container

Link zlib into the binary, so it needs nothing from the base image but glibc:

```kotlin sample=none
// GraalVM for JDK 21
buildArgs.add("-H:+StaticExecutableWithDynamicLibC")

// GraalVM for JDK 23 and newer, where the same option was renamed
buildArgs.add("--static-nolibc")
```

Check the flag name for your GraalVM version. Then the image runs on a distroless base:

```dockerfile
FROM gcr.io/distroless/base-debian13:nonroot
WORKDIR /app
COPY build/native/nativeCompile/my-service /app/my-service
USER nonroot
ENTRYPOINT ["/app/my-service"]
```

## Check it before you ship it

A broken native image builds and deploys green, and fails on its first request. So start it and
call it, in your pipeline, before the push:

```bash
docker build -t my-service .
docker run -d --name check -p 8080:8080 my-service
curl -fsS localhost:8080/health
curl -fsS -H 'Accept: text/event-stream' \
  'localhost:8080/search?datastar=%7B%22query%22%3A%22x%22%7D'
docker rm -f check
```

Call a route that reads signals, as the last line does. A health check alone answers before any
signal has been read, which is the part that breaks.
