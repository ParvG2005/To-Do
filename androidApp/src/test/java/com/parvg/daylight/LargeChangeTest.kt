package com.parvg.daylight

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import daylight.core.*
import daylight.store.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Android reads a row through a window of 2 MB unless it is told otherwise. */
@RunWith(RobolectricTestRunner::class) @Config(sdk = [37], application = Application::class)
class LargeChangeTest {
    @Test fun aChangeOfThousandsOfTasksCanBeUndoneAndSoCanTheNextOne() {
        val store = openTestStore(ApplicationProvider.getApplicationContext<Context>(), Environment())
        fun send(command: Command): JsonObject = codec.parseToJsonElement(store.execute(codec.encodeToString<Command>(command))).jsonObject
            .also { assertTrue(it.toString().take(300), it["ok"]!!.jsonPrimitive.boolean) }
        fun undo(change: JsonObject) = codec.parseToJsonElement(store.undoChange(change["change"]!!.jsonPrimitive.long)).jsonObject
        val list = send(CreateList("Archive"))["id"]!!.jsonPrimitive.content
        // As much text as two thousand tasks have.
        repeat(8) { send(CreateTask("Paper $it", notes = "word ".repeat(60_000), listId = list)) }
        val deleted = send(DeleteList(list))
        val small = send(CreateTask("Buy milk"))
        assertEquals("true", undo(small)["ok"].toString())
        assertEquals("true", undo(deleted)["ok"].toString())
        assertEquals(8, store.androidSnapshot().tasks.count { it.deletedAt == null && it.listId == list })
    }
}
