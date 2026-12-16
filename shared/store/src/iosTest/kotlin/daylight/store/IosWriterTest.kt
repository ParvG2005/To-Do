package daylight.store

import daylight.core.Command
import daylight.core.CreateTask
import daylight.core.Undo
import daylight.core.codec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import platform.posix.unlink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class IosWriterTest {
    private fun DaylightStore.send(command: Command) {
        val reply = execute(codec.encodeToString(command))
        assertTrue(codec.parseToJsonElement(reply).jsonObject.getValue("ok").jsonPrimitive.boolean, reply)
    }

    private fun withIndependentStores(test: (List<DaylightStore>) -> Unit) {
        val path = NSTemporaryDirectory() + "/${NSUUID().UUIDString}.sqlite"
        val drivers = List(2) { fileDriver(path) }
        try {
            test(drivers.map(::storeFor))
        } finally {
            drivers.forEach { it.close() }
            unlink(path)
        }
    }

    @Test fun appAndExtensionCommitOncePerSave() = withIndependentStores { stores ->
        runBlocking {
            val expected = mutableSetOf<String>()
            withTimeout(30_000) {
                repeat(24) { round ->
                    val start = CompletableDeferred<Unit>()
                    val ready = stores.map { CompletableDeferred<Unit>() }
                    val writes = stores.mapIndexed { index, store ->
                        val title = "Save $round from $index"
                        expected.add(title)
                        async(Dispatchers.Default) {
                            ready[index].complete(Unit)
                            start.await()
                            store.send(CreateTask(title))
                        }
                    }
                    ready.awaitAll()
                    start.complete(Unit)
                    writes.awaitAll()
                }
            }
            for (store in stores) {
                val actual = store.snapshotValue().tasks.map { it.title }
                assertEquals(expected.size, actual.size)
                assertEquals(expected, actual.toSet())
            }
            stores.first().send(Undo)
            assertEquals(expected.size - 1, stores.last().snapshotValue().tasks.size)
        }
    }

    @Test fun failedSaveReleasesWriterAndReadersSeeCommittedState() = withIndependentStores { (app, surface) ->
        app.send(CreateTask("Existing task"))
        val failure = assertFailsWith<IllegalStateException> {
            app.writeTransaction {
                app.db.recordsQueries.clearLibrary()
                assertEquals("Existing task", surface.snapshotValue().tasks.single().title)
                error("Simulated interrupted write")
            }
        }
        assertEquals("Simulated interrupted write", failure.message)
        surface.send(CreateTask("From extension"))
        assertEquals(setOf("Existing task", "From extension"), app.snapshotValue().tasks.map { it.title }.toSet())
    }
}
