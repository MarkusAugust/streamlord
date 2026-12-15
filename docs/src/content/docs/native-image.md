---
title: "Build a native image"
description: "Streamlord in a GraalVM native image: the build file, the serializers, the resources and the container."
---

> *I carry what I need and leave the rest at the gate.*

Streamlord's core uses no reflection, so it goes into a GraalVM native image unchanged. Four things
need attention. The build file below is for GraalVM 25; on GraalVM for JDK 21, use the plugin's
0.11.5.

## 1. The build file

```kotlin buildargs=demo sample=none
// build.gradle.kts
plugins {
    id("org.graalvm.buildtools.native") version "1.1.20"
    application
}

graalvmNative {
    binaries {
        named("main") {
            imageName.set("my-service")
            mainClass.set("com.example.MainKt")

            fallback.set(false) // fail, not a quiet JVM image
            sharedLibrary.set(false) // an executable, even under java-library

            buildArgs.addAll(
                "--initialize-at-build-time=io.ktor,kotlin",
                "--initialize-at-build-time=org.slf4j",
                "--initialize-at-build-time=kotlinx.io",
                "-H:+UnlockExperimentalVMOptions",
                "-H:+InstallExitHandlers",
                "-H:+ReportUnsupportedElementsAtRuntime",
                "-H:+ReportExceptionStackTraces",
                "--initialize-at-run-time=io.ktor.utils.io.jvm.javaio.ReadingKt",
                "--initialize-at-run-time=io.ktor.server.cio.PipelineKt",
            )
        }
    }
}
```

The build arguments are Ktor's sample,
[ktor-samples/graalvm](https://github.com/ktorio/ktor-samples/tree/main/graalvm), less its
`kotlinx.serialization` lines and, until you use logback, its logback line (with a `logback.xml`,
also name `org.xml.sax`). They add `kotlinx.io`, the unlock for `-H:`, run-time lines for Ktor 3.6.1
and CIO on GraalVM 25. GraalVM for JDK 22 and newer keep only named classes' objects, hence
`org.slf4j` whole. If `kotlinx.coroutines` classes are "unintentionally initialized at build time",
run with `--trace-class-initialization=kotlinx.coroutines.Dispatchers` and start the `io.ktor` class
it names at run time, as `io.ktor.http.content.BlockingBridgeKt` for `respondOutputStream`.

## 2. Name your serializers

A native image cannot find a serializer by reading a class at run time, so name one per class you
read signals into:

```kotlin sample=ktor-application
install(StreamlordPlugin) {
    codec = KotlinxSignalsCodec(
        serializers = mapOf(typeOf<SearchSignals>() to SearchSignals.serializer()),
    )
}
```

Add `requireNamedSerializers = true`, and a class you forgot fails by name in your tests, not in
production:

```kotlin sample=none
KotlinxSignalsCodec(
    serializers = mapOf(typeOf<SearchSignals>() to SearchSignals.serializer()),
    requireNamedSerializers = true,
)
```

A list is named whole:

```kotlin sample=none
typeOf<List<SearchSignals>>() to ListSerializer(SearchSignals.serializer())
```

With Jackson, register each signals class for reflection, for example with
`@RegisterReflectionForBinding(SearchSignals::class)`. Spring's AOT processing does not see a class
you read with `readSignals`.

## 3. Resources you read by name

A file you load with `getResourceAsStream` is left out, because only a string names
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

Link zlib into the binary, so it needs nothing from the base image but glibc. Without it, it exits
on `base-debian12` with `libz.so.1: cannot open shared object file`:

```kotlin sample=none
// GraalVM for JDK 21
buildArgs.add("-H:+StaticExecutableWithDynamicLibC")

// GraalVM for JDK 23 and newer, where the same option was renamed
buildArgs.add("--static-nolibc")
```

Check the flag for your GraalVM; then the image runs on distroless:

```dockerfile
FROM gcr.io/distroless/base-debian13:nonroot
WORKDIR /app
COPY build/native/nativeCompile/my-service /app/my-service
USER nonroot
ENTRYPOINT ["/app/my-service"]
```

## Check it before you ship it

A broken native image builds and deploys green and fails on its first request, so start and call it
in your pipeline before you push:

```bash
docker build -t my-service .
docker run -d --name check -p 8080:8080 my-service
curl -fsS localhost:8080/health
curl -fsS -H 'Accept: text/event-stream' \
  'localhost:8080/search?datastar=%7B%22query%22%3A%22x%22%7D'
docker rm -f check
```

Call a route that reads signals, as the last line does: a health check alone never reads a signal,
the part that breaks.
