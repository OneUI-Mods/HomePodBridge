package net.ryuya_dev.homepodbridge.compat

import java.io.File
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class GenerationStoreTest {
    private fun temporary(test: (File) -> Unit) {
        val dir = Files.createTempDirectory("oneui-discovery-test").toFile()
        try {
            test(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun positiveAndNegativeBindingsReuseOneAttempt() = temporary { dir ->
        val store = GenerationStore(dir)
        val expected = mapOf("class" to "actual.Type", "missing" to null)
        assertEquals(expected, store.readOrExplore("v1") { expected }.bindings)
        assertEquals(expected, store.readOrExplore("v1") { error("repeated exploration") }.bindings)
        assertEquals(expected, store.readExisting("v1")!!.bindings)
    }

    @Test
    fun updatesPermitExactlyOneNewAttempt() = temporary { dir ->
        val count = AtomicInteger()
        for (version in
            listOf(
                "apk1-module1",
                "apk1-module1",
                "apk2-module1",
                "apk2-module2",
                "apk2-module2",
            )) {
            GenerationStore(dir).readOrExplore(version) {
                count.incrementAndGet()
                emptyMap()
            }
        }
        assertEquals(3, count.get())
    }

    @Test
    fun failedIsTerminalWhileNativeUnavailableRecovers() = temporary { dir ->
        val store = GenerationStore(dir)
        assertEquals(
            "failed",
            store.readOrExplore("failure") { throw IllegalStateException() }.state,
        )
        assertEquals("failed", store.readOrExplore("failure") { error("must not retry") }.state)
        // 一時的な LinkageError は永久固定せず、次回探索で回復可能とする。
        assertEquals(
            "native-unavailable",
            store.readOrExplore("native") { throw UnsatisfiedLinkError() }.state,
        )
        assertNull(store.readExisting("native"))
        assertEquals(
            "ready",
            store.readOrExplore("native") { mapOf("C:a" to "a") }.state,
        )
    }

    @Test
    fun interruptionRetriesUpToLimitThenStops() = temporary { dir ->
        val store = GenerationStore(dir)
        repeat(GenerationStore.MAX_RETRY_ATTEMPTS) {
            try {
                store.readOrExplore("v1") { throw AssertionError("simulated abrupt termination") }
            } catch (_: AssertionError) {}
        }
        assertEquals("interrupted", store.readOrExplore("v1") { error("must not retry") }.state)
        assertEquals("interrupted", store.readExisting("v1")?.state)

        // 3 回未満の中断なら再試行で正常回復できる。
        val recovered = GenerationStore(dir)
        try {
            recovered.readOrExplore("v2") { throw AssertionError("first interruption") }
        } catch (_: AssertionError) {}
        assertNull(recovered.readExisting("v2"))
        assertEquals("ready", recovered.readOrExplore("v2") { mapOf("k" to "v") }.state)
    }

    @Test
    fun pruneExceptAndClearRemoveStaleGenerations() = temporary { dir ->
        val store = GenerationStore(dir)
        store.readOrExplore("old-1") { mapOf("a" to "1") }
        store.readOrExplore("old-2") { mapOf("a" to "2") }
        store.readOrExplore("current") { mapOf("a" to "3") }
        store.pruneExcept(setOf(GenerationStore.digest("current")))
        assertNull(store.readExisting("old-1"))
        assertNull(store.readExisting("old-2"))
        assertEquals("ready", store.readExisting("current")?.state)

        store.clear()
        assertNull(store.readExisting("current"))
    }

    @Test
    fun corruptionDoesNotCauseRepeatedExploration() = temporary { dir ->
        val store = GenerationStore(dir)
        store.readOrExplore("v1") { emptyMap() }
        File(dir, GenerationStore.digest("v1") + ".bin").writeBytes(byteArrayOf(0, 1))
        assertEquals("corrupt", store.readOrExplore("v1") { error("must not retry") }.state)
    }

    @Test
    fun concurrentInstancesShareOneExploration() = temporary { dir ->
        val count = AtomicInteger()
        val pool = Executors.newFixedThreadPool(8)
        try {
            val jobs =
                (1..32).map {
                    Callable {
                        GenerationStore(dir).readOrExplore("same") {
                            count.incrementAndGet()
                            Thread.sleep(10)
                            mapOf("result" to "one")
                        }
                    }
                }
            pool.invokeAll(jobs).forEach { assertEquals("one", it.get().bindings["result"]) }
            assertEquals(1, count.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun unicodeRoundTripPreservesNullAndEmpty() {
        val expected = mapOf("日本語" to "絵文字✅", "empty" to "", "negative" to null)
        val result = GenerationStore.Result("ready", expected)
        assertEquals(result, GenerationStore.decode(GenerationStore.encode(result)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun oversizedValuesAreRejected() {
        GenerationStore.encode(GenerationStore.Result("ready", mapOf("key" to "x".repeat(4097))))
    }
}
