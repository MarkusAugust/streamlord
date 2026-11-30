package io.github.markusaugust.streamlord.ktor

import io.ktor.util.reflect.TypeInfo

/*
 * Ktor's reified helpers, AttributeKey<T>(name), call.respond(message) and call.receive<T>() among
 * them, inline whichever TypeInfo constructor the Ktor they are compiled against has, and the one
 * 3.6.0 added is not in any earlier Ktor 3. Ktor is the consumer's, so the adapter builds its
 * TypeInfo from the constructor every Ktor 3 has, and testOldestKtor holds it to that.
 *
 * Without a KType: Ktor brings kotlin-reflect, and with it typeOf<T>() reads T's Kotlin metadata,
 * which a native image can leave out. StreamlordKey is built as the plugin is installed, so the
 * application then fails at startup with "Unresolved class".
 */
internal inline fun <reified T : Any> portableTypeInfo(): TypeInfo = TypeInfo(T::class, null)
