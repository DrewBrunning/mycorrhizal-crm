package com.mycorrhizal.crm.model.network

import com.squareup.moshi.FromJson
import com.squareup.moshi.JsonQualifier
import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import com.squareup.moshi.ToJson
import okio.Buffer

/**
 * A `String` property that already holds a JSON value and is written into the body as that value,
 * not as a quoted string. For a WebAuthn assertion, which the app passes on as Credential Manager
 * gave it (issue #4377). The writer does not validate it: check it is an object before sending.
 */
@JsonQualifier
annotation class RawJson

/** The Moshi adapter for [RawJson]; registered in `MoshiProvider`. */
object RawJsonAdapter {
    @ToJson
    fun toJson(writer: JsonWriter, @RawJson value: String?) {
        if (value == null) {
            writer.nullValue()
        } else {
            writer.value(Buffer().writeUtf8(value))
        }
    }

    @FromJson
    @RawJson
    fun fromJson(reader: JsonReader): String? = reader.nextSource().use { it.readUtf8() }
}
