package io.github.markusaugust.streamlord.gradle

import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Gradle runs a plugin on the Kotlin standard library it embeds, whatever the plugin's POM asks for,
 * and the plugin is compiled against a newer one. So each class and member of it the plugin names
 * must be in the library of the oldest Gradle the plugin promises, or that Gradle fails when it runs.
 */
class OldestGradleKotlinTest {
    @Test
    fun `the plugin names only what the oldest Gradle's Kotlin has`() {
        val jar = File(System.getProperty("gradle.oldest.kotlin"))
        // Resolved as asked, and not raised to a newer library by a rule of the build.
        assertEquals("kotlin-stdlib-${System.getProperty("gradle.oldest.kotlin.version")}.jar", jar.name)
        val library = Library(jar)
        val named =
            ZipFile(File(System.getProperty("plugin"))).use { jar ->
                jar
                    .entries()
                    .toList()
                    .filter { it.name.endsWith(".class") }
                    .flatMap { entry -> jar.getInputStream(entry).use { ClassFile.read(it).named } }
                    .toSortedSet()
            }
        assertTrue(named.any { it.startsWith("kotlin/jvm/internal/Intrinsics.") }, "reading the plugin's classes found no Kotlin names")
        assertEquals(
            emptySet(),
            named.filterNot(library::has).toSet(),
            "not in kotlin-stdlib of Gradle ${System.getProperty("gradle.oldest")}",
        )
    }

    /** A class, `kotlin/Pair`, or a member of one, `kotlin/Pair.getFirst()Ljava/lang/Object;`. */
    private class Library(
        jar: File,
    ) {
        private val classes: Map<String, ClassFile> =
            ZipFile(jar).use { zip ->
                zip
                    .entries()
                    .toList()
                    .filter { it.name.endsWith(".class") }
                    .associate { it.name.removeSuffix(".class") to zip.getInputStream(it).use(ClassFile::read) }
            }

        // The JDK this test runs on; the plugin is compiled with -Xjdk-release=17, which keeps its JDK calls to 17's.
        private val jdk = HashMap<String, ClassFile?>()

        fun has(name: String): Boolean {
            val owner = name.substringBefore('.')
            val member = name.substringAfter('.', "")
            return if (member.isEmpty()) owner in classes else declares(owner, member)
        }

        // A member may be inherited, from the library or from the JDK.
        private fun declares(
            owner: String,
            member: String,
        ): Boolean {
            if (owner.startsWith("kotlin/") && owner !in classes) return false
            val type = classes[owner] ?: jdk(owner) ?: return false
            return member in type.members || (listOfNotNull(type.parent) + type.interfaces).any { declares(it, member) }
        }

        // The platform loader sees the JDK and not this test's own, newer, Kotlin.
        private fun jdk(owner: String): ClassFile? =
            if (owner in jdk) {
                jdk[owner]
            } else {
                ClassLoader
                    .getPlatformClassLoader()
                    .getResourceAsStream("$owner.class")
                    ?.use(ClassFile::read)
                    .also { jdk[owner] = it }
            }
    }

    /** What a class file declares, but for its private members, and the `kotlin/` classes and members it names. */
    private class ClassFile(
        val parent: String?,
        val interfaces: List<String>,
        val members: Set<String>,
        val named: Set<String>,
    ) {
        companion object {
            private val TYPE = Regex("""L(kotlin/[\w/$]+)[;<]""")

            private const val PRIVATE = 0x0002

            fun read(input: InputStream): ClassFile {
                val data = DataInputStream(input.buffered())
                data.readInt()
                data.readUnsignedShort()
                data.readUnsignedShort()
                val count = data.readUnsignedShort()
                val texts = arrayOfNulls<String>(count)
                val classes = IntArray(count)
                val refs = arrayOfNulls<IntArray>(count)
                val nameAndTypes = arrayOfNulls<IntArray>(count)
                // The texts that are types; an annotation's strings, Kotlin's metadata among them, name more than classes.
                val types = mutableListOf<Int>()
                var i = 1
                while (i < count) {
                    when (val tag = data.readUnsignedByte()) {
                        1 -> texts[i] = data.readUTF()
                        7 -> classes[i] = data.readUnsignedShort()
                        9, 10, 11 -> refs[i] = intArrayOf(data.readUnsignedShort(), data.readUnsignedShort())
                        12 -> nameAndTypes[i] = intArrayOf(data.readUnsignedShort(), data.readUnsignedShort()).also { types += it[1] }
                        16 -> types += data.readUnsignedShort()
                        3, 4 -> data.readInt()
                        5, 6 -> data.readLong().also { i++ }
                        8, 19, 20 -> data.readUnsignedShort()
                        15 -> data.skipBytes(3)
                        17, 18 -> data.readInt()
                        else -> error("constant pool tag $tag")
                    }
                    i++
                }

                fun className(index: Int) = texts[classes[index]]!!
                val named = sortedSetOf<String>()
                for (k in 1 until count) {
                    if (classes[k] != 0) named += className(k).trimStart('[').removePrefix("L").removeSuffix(";")
                    refs[k]?.let { (owner, nameAndType) ->
                        val (name, descriptor) = nameAndTypes[nameAndType]!!
                        named += "${className(owner)}.${texts[name]}${texts[descriptor]}"
                    }
                }

                // An attribute's own types: the generic signature, which Gradle reads of a task's properties.
                fun attributes() =
                    repeat(data.readUnsignedShort()) {
                        val name = texts[data.readUnsignedShort()]
                        val length = data.readInt()
                        if (name == "Signature") types += data.readUnsignedShort() else data.skipBytes(length)
                    }
                data.readUnsignedShort()
                data.readUnsignedShort()
                val parent = data.readUnsignedShort().takeIf { it != 0 }?.let(::className)
                val interfaces = List(data.readUnsignedShort()) { className(data.readUnsignedShort()) }
                val members = mutableSetOf<String>()
                repeat(2) {
                    repeat(data.readUnsignedShort()) {
                        val access = data.readUnsignedShort()
                        val name = texts[data.readUnsignedShort()]
                        val descriptor = data.readUnsignedShort()
                        types += descriptor
                        if (access and PRIVATE == 0) members += name + texts[descriptor]
                        attributes()
                    }
                }
                attributes()
                for (k in types) texts[k]?.let { text -> TYPE.findAll(text).forEach { named += it.groupValues[1] } }
                return ClassFile(parent, interfaces, members, named.filterTo(sortedSetOf()) { it.startsWith("kotlin/") })
            }
        }
    }
}
