package com.mycorrhizal.crm.data.queue

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider

internal fun inMemoryQueueDatabase(): QueueDatabase = Room.inMemoryDatabaseBuilder(
    ApplicationProvider.getApplicationContext<Context>(),
    QueueDatabase::class.java,
).build()

internal fun pendingWrite(
    localId: String = "w1",
    ownerKey: String = "p1:1",
    createdAt: Long = 1_000,
    state: String = PendingWriteState.PENDING,
) = PendingWrite(
    localId = localId,
    ownerKey = ownerKey,
    serverUrl = "https://crm.example.test",
    kind = QueueKind.NOTE,
    path = "/api/v1/contacts/42/notes",
    body = """{"content":"hello"}""",
    contacts = """[{"id":42,"name":"Ann"}]""",
    entryDate = null,
    idempotencyKey = "key-$localId",
    createdAt = createdAt,
    state = state,
)

internal fun recoveryEntry(
    id: String = "r1",
    ownerKey: String = "p1:1",
    source: String = RecoverySource.INTERACTION,
    sourceId: String = "K",
    content: String = "{}",
    lostAt: Long = 1_000,
) = RecoveryEntry(
    id = id,
    ownerKey = ownerKey,
    serverUrl = "https://crm.example.test",
    source = source,
    sourceId = sourceId,
    reason = RecoveryReason.EVICTED,
    kind = QueueKind.CALL,
    contacts = "[]",
    content = content,
    lostAt = lostAt,
    mayHaveBeenSent = true,
    seen = false,
)
