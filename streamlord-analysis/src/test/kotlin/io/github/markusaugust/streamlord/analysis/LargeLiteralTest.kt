package io.github.markusaugust.streamlord.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * One literal with thousands of placeholders is judged in time that grows with the literal, not with its
 * square: a fix that rewrites the whole literal is made only when it is applied, and once for all
 * the placeholders that offer it.
 */
class LargeLiteralTest
