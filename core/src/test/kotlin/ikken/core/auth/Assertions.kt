package ikken.core.auth

import io.paoloconte.itsok.Result
import io.paoloconte.itsok.fold
import kotlinx.coroutines.runBlocking
import kotlin.test.assertEquals
import kotlin.test.fail

fun <T> Result<T, CoreError>.orFail(): T = fold({ it }, { fail("expected Ok but was $it") })

fun Result<*, CoreError>.assertError(expected: CoreError) =
    assertEquals(expected, fold({ fail("expected $expected but was Ok($it)") }, { it }))

/** Runs a suspending test body; returns Unit whatever the body's last expression is, so JUnit discovers the test. */
fun test(body: suspend () -> Unit) = runBlocking { body() }
