import org.intellij.lang.annotations.Language

fun p106named(@Language("HTML") cell: String, note: String = "") = cell + note

fun p106third(a: String, @Language("HTML") b: String = "", c: String = "") = a + b + c

fun p106va(vararg rest: String, @Language("HTML") tail: String = "") = rest.joinToString() + tail

fun p106marked(@Language("HTML") vararg parts: String) = parts.joinToString()

fun p106before(@Language("HTML") head: String, vararg rest: String) = head + rest.joinToString()

fun p106t(m: Map<String, Int>, text: String, @Language("HTML") html: String = "") = m.size.toString() + text + html

fun <A, B> p106pick(a: A, b: B): String = a.toString() + b.toString()

fun p106word(@Language("HTML") a: String = "vararg", b: String = "") = a + b

fun p106comment(a: String /* not a vararg */, @Language("HTML") b: String = "") = a + b

fun p106annotated(@Suppress("vararg") a: String, @Language("HTML") b: String = "") = a + b

fun p106varargName(vararg: String, @Language("HTML") h: String = "") = vararg + h

fun p106typed(m: Map<String, Int>, vararg xs: String, @Language("HTML") h: String = "") = m.size.toString() + xs.size + h

fun p106typedMarked(m: Map<String, Int>, @Language("HTML") vararg xs: String) = m.size.toString() + xs.size

fun p106more() =
    listOf(
        p106word("r36 a", "r37 b <b>x</b>"),
        p106comment("r38 a", "r39 b <b>x</b>"),
        p106annotated("r40 a", "r41 b <b>x</b>"),
        p106varargName("r42 a", "r43 h <b>x</b>"),
        p106typed(emptyMap(), "r44 a", "r45 b <b>x</b>"),
        p106typedMarked(emptyMap(), "r46 a <b>x</b>", "r47 b <b>x</b>"),
    )

fun p106calls(n: Int) =
    listOf(
        p106named(cell = "r01 c <b>x</b>", "r02 n <b>x</b>"),
        p106named("r03 c <b>x</b>", note = "r04 n <b>x</b>"),
        p106third("r05 a <b>x</b>", b = "r06 b <b>x</b>", "r07 c <b>x</b>"),
        p106third(a = "r08 a <b>x</b>", "r09 b <b>x</b>"),
        p106va("r10 a <b>x</b>", "r11 b <b>x</b>"),
        p106va("r12 a <b>x</b>", tail = "r13 t <b>x</b>"),
        p106va(*arrayOf("r14 a <b>x</b>"), "r15 b <b>x</b>"),
        p106marked("r16 a <b>x</b>", "r17 b <b>x</b>"),
        p106before("r18 h <b>x</b>", "r19 r <b>x</b>", "r20 r <b>x</b>"),
        p106t(mapOf<String, Int>(), "r21 t <b>x</b>"),
        p106t(mapOf<String, Int>(), "r22 t <b>x</b>", "r23 h <b>x</b>"),
        p106t(mapOf<String, Int>("k" to n), "r24 t <b>x</b>", html = "r25 h <b>x</b>"),
        p106t(emptyMap(), p106pick<String, Int>("r26 a", 1), "r27 h <b>x</b>"),
        p106t(emptyMap(), if (n<2) "r28 a <b>x</b>" else "r29 b <b>x</b>", "r30 h <b>x</b>"),
        p106third(if (n<2) "r31 a" else "r32 b", "r33 b <b>x</b>"),
        p106third((n<2).toString(), (n>1).toString(), "r34 c <b>x</b>"),
        p106third(listOf(n).map { it<2 }.toString(), "r35 b <b>x</b>"),
    )
