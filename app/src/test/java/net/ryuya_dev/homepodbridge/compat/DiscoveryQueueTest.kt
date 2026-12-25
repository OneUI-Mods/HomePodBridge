package net.ryuya_dev.homepodbridge.compat

import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class DiscoveryQueueTest {
    @Test
    fun resetDuringSaveDiscardsQueuedAndInFlightResults() {
        val directory = Files.createTempDirectory("discovery-reset").toFile()
        val worker = Executors.newSingleThreadExecutor()
        val started = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val events = mutableListOf<String>()
        val queue = DiscoveryQueue(worker)
        try {
            queue.refresh { ticket ->
                GenerationStore(directory).readOrExplore("old") {
                    started.countDown()
                    resume.await(5, TimeUnit.SECONDS)
                    mapOf("old" to "stale")
                }
                events += "saved"
                queue.publish(ticket) { events += "published" }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            queue.refresh { events += "duplicate" }
            queue.reset {
                GenerationStore(directory).clear()
                events += "reset"
            }
            queue.refresh {
                GenerationStore(directory).readOrExplore("new") { mapOf("new" to "live") }
                events += "new"
            }
            resume.countDown()
            worker.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(listOf("saved", "reset", "new"), events)
            val store = GenerationStore(directory)
            assertNull(store.readExisting("old"))
            assertEquals("live", store.readExisting("new")?.bindings?.get("new"))
        } finally {
            resume.countDown()
            worker.shutdownNow()
            worker.awaitTermination(5, TimeUnit.SECONDS)
            directory.deleteRecursively()
        }
    }

    @Test
    fun temporaryFeatureFailureReleasesClaimAndDoesNotReplaceNewerResults() {
        val directory = Files.createTempDirectory("feature-retry").toFile()
        try {
            val store = GenerationStore(directory)
            val old = checkNotNull(store.beginExternal("feature").token)
            val unavailable = GenerationStore.Result("io-unavailable")
            assertTrue(store.finishExternal("feature", old, unavailable))
            assertNull(store.readExisting("feature"))
            val next = checkNotNull(store.beginExternal("feature").token)
            assertFalse(store.finishExternal("feature", old, unavailable))
            assertTrue(store.finishExternal("feature", next, GenerationStore.Result("ready")))
            assertEquals("ready", store.readExisting("feature")?.state)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun temporaryFailuresAreBoundedAndResetDoesNotKeepABrokenCache() {
        val directory = Files.createTempDirectory("discovery-retry").toFile()
        try {
            val queue = DiscoveryQueue { it.run() }
            val store = GenerationStore(directory)
            var attempts = 0
            repeat(10) {
                if (queue.canAttempt("module")) {
                    val result =
                        store.readOrExplore("module") {
                            attempts++
                            throw UnsatisfiedLinkError()
                        }
                    assertTrue(result.temporary)
                    assertNull(store.readExisting("module"))
                    queue.failed("module")
                }
            }
            assertEquals(GenerationStore.MAX_RETRY_ATTEMPTS, attempts)
            assertTrue(queue.canAttempt("updated"))
            queue.reset { store.clear() }
            assertTrue(queue.canAttempt("module"))
            assertTrue(store.readOrExplore("module") { throw java.io.IOException() }.temporary)
            assertNull(store.readExisting("module"))
            assertEquals("ready", store.readOrExplore("module") { emptyMap() }.state)
        } finally {
            directory.deleteRecursively()
        }
    }
}
