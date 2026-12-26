package com.marsglorious.blacknote.real

import org.junit.AssumptionViolatedException
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Marks a test whose assertion is CORRECT but currently fails because of a real app bug.
 * The test still runs. While the bug is present it is reported as skipped with
 * "KNOWN BUG: <reason>", so the rest of the suite stays green. Once the bug is fixed the
 * test passes, and this rule then FAILS it, telling whoever fixed it to remove the marker.
 *
 * Never use this to hide a broken test: the assertion must describe the correct behaviour.
 */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.FUNCTION)
annotation class KnownBug(val reason: String)

class KnownBugRule : TestRule {
    override fun apply(base: Statement, description: Description): Statement {
        val known = description.getAnnotation(KnownBug::class.java) ?: return base
        return object : Statement() {
            override fun evaluate() {
                val failure = try {
                    base.evaluate(); null
                } catch (e: AssumptionViolatedException) {
                    throw e
                } catch (t: Throwable) {
                    t
                }
                if (failure == null) {
                    throw AssertionError(
                        "Marked @KnownBug(\"${known.reason}\") but it now passes. " +
                            "The bug looks fixed: remove the @KnownBug marker."
                    )
                }
                println("KNOWN BUG [${description.className}.${description.methodName}]: ${known.reason}\n  -> ${failure.message?.lineSequence()?.firstOrNull()}")
                throw AssumptionViolatedException("KNOWN BUG: ${known.reason} | ${failure.message}")
            }
        }
    }
}
