package net.ryuya_dev.homepodbridge.compat

import java.io.File
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.*
import org.junit.Test

class ExternalClaimTest {
    private fun temporary(test: (File) -> Unit) {
        val directory = Files.createTempDirectory("module-owned-discovery").toFile()
        try {
            test(directory)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun onlyClaimantCanFinishAndCompletedResultCannotBeOverwritten() = temporary { directory ->
        val store = GenerationStore(directory)
        val token = store.beginExternal("v1").token!!
        val result =
            GenerationStore.Result("ready", mapOf("found" to "live.Type", "missing" to null))
        assertFalse(store.finishExternal("v1", "wrong", result))
        assertTrue(store.finishExternal("v1", token, result))
        assertFalse(store.finishExternal("v1", token, GenerationStore.Result("failed")))
        assertNull(store.beginExternal("v1").token)
        assertEquals(result, store.beginExternal("v1").result)
        assertEquals(result, store.readOrExplore("v1") { error("must not explore") })
    }

    @Test
    fun activeLeaseBlocksConcurrentClaimAndExpiredLeaseRetriesUpToLimit() = temporary { directory ->
        val clock = AtomicLong(10_000L)
        val store = GenerationStore(directory, claimTimeoutMs = 60_000L, clock = clock::get)
        // リース期間内は別インスタンスから二重発行されない。
        assertNotNull(store.beginExternal("v1").token)
        val duringLease = GenerationStore(directory, claimTimeoutMs = 60_000L, clock = clock::get).beginExternal("v1")
        assertNull(duringLease.token)
        assertEquals("interrupted", duringLease.result.state)

        // リース期限切れ後は上限 3 回まで再試行できる。
        clock.addAndGet(61_000L)
        assertNotNull(store.beginExternal("v1").token)
        clock.addAndGet(61_000L)
        assertNotNull(store.beginExternal("v1").token)
        // 3 回中断すると以降は抑止される。
        clock.addAndGet(61_000L)
        assertNull(store.beginExternal("v1").token)
        // 世代更新で新規クレーム発行可能。
        assertNotNull(store.beginExternal("v2").token)
    }

    @Test
    fun concurrentHostsHaveOneClaimEvenWhenCreatingTheDirectoryTogether() = temporary { parent ->
        val pool = Executors.newFixedThreadPool(8)
        try {
            repeat(50) { iteration ->
                val directory = File(parent, "first-start-$iteration")
                val results =
                    pool
                        .invokeAll(
                            (1..16).map {
                                Callable {
                                    GenerationStore(directory).beginExternal("same-version")
                                }
                            }
                        )
                        .map { it.get() }
                assertEquals(1, results.count { it.token != null })
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun nativeFailureReleasesClaimWhileCorruptionNeverIssuesAnotherClaim() = temporary { directory ->
        val store = GenerationStore(directory)
        val token = store.beginExternal("native").token!!
        assertTrue(
            store.finishExternal("native", token, GenerationStore.Result("native-unavailable"))
        )
        // native-unavailable は永久固定せず再クレーム可能。
        val retried = store.beginExternal("native").token
        assertNotNull(retried)
        assertTrue(store.releaseExternal("native", retried!!))
        assertNotNull(store.beginExternal("native").token)

        val broken = store.beginExternal("broken").token!!
        File(directory, GenerationStore.digest("broken") + ".bin").writeText("invalid")
        assertEquals("corrupt", store.beginExternal("broken").result.state)
        assertFalse(store.finishExternal("broken", broken, GenerationStore.Result("ready")))
    }
}
