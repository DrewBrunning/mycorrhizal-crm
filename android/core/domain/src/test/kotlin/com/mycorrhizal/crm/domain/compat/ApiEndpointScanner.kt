package com.mycorrhizal.crm.domain.compat

/**
 * Extracts the server endpoints `ApiClient.kt` calls from its SOURCE, as `VERB /path/{}` keys
 * (the `/api/v1` prefix dropped, every `$id` / `${expr}` segment written `{}`, the query string
 * cut). It reads source rather than reflecting because the path constants are `private const`
 * and most routes are built inline (`"$FIELD_DEFINITIONS_PATH/$id/restore"`), so only the text
 * shows the real route set.
 *
 * Deliberately simple, so it stays predictable (see [ServerFeatureEndpointFloorTest]):
 * - A path is a string literal that references a `*_PATH` constant, or a bare `*_PATH` argument.
 * - The verb comes from the `executeXxx(` helper calls in the SAME function; a function with no
 *   such call gets `?`, and a function with several verbs and several paths yields the cross
 *   product. Over-reporting a key is safe (it is classified once, then sits in the list);
 *   under-reporting would be the failure, and a new constant is always seen.
 * - Query parameters are not part of the key. A new `?param` on a path the app already called
 *   is NOT detected here; gate those by hand (see `ServerFeature`'s KDoc).
 */
internal object ApiEndpointScanner {

    private val CONST = Regex("""const val (\w+) = "((?:[^"\\\n]|\\.)*)"""")
    private val STRING_LITERAL = Regex(""""((?:[^"\\\n]|\\.)*)"""")
    private val PATH_REF = Regex("""\$\{?(\w+_PATH|API_V1)\}?""")
    private val BARE_PATH = Regex("""\b([A-Z][A-Z0-9_]*_PATH)\b""")
    private val FUN_START = Regex(
        """(?m)^ {4}(?:(?:private|internal|public|override|inline) )*(?:suspend )?fun\b"""
    )
    private val VERB_CALL = Regex("""\bexecute(\w*)\(""")

    /** `Request.Builder().delete()` style calls, for the few routes that bypass the helpers. */
    private val BUILDER_VERB = Regex("""\.(post|put|patch|delete|get)\((?:\)|[^)])""")

    private val VERBS = mapOf(
        "Get" to "GET",
        "GetBytes" to "GET",
        "GetBytesWithHeaders" to "GET",
        "Post" to "POST",
        "PostEmpty" to "POST",
        "RawPost" to "POST",
        "Put" to "PUT",
        "Patch" to "PATCH",
        "PatchEmpty" to "PATCH",
        "Delete" to "DELETE",
        "MultipartUpload" to "UPLOAD"
    )

    /** Every `VERB /path` key in [source] (the text of `ApiClient.kt`). */
    fun scan(source: String): Set<String> {
        val consts = resolveConstants(source)
        val body = stripComments(source.substringBefore("    companion object {"))
        val starts = FUN_START.findAll(body).map { it.range.first }.toList()
        val keys = sortedSetOf<String>()
        starts.forEachIndexed { index, start ->
            val chunk = body.substring(start, starts.getOrNull(index + 1) ?: body.length)
            val paths = pathsIn(chunk, consts)
            if (paths.isEmpty()) return@forEachIndexed
            val verbs = (
                VERB_CALL.findAll(chunk).mapNotNull { VERBS[it.groupValues[1]] } +
                    BUILDER_VERB.findAll(chunk).map { it.groupValues[1].uppercase() }
                )
                .toSortedSet()
                .ifEmpty { sortedSetOf("?") }
            for (verb in verbs) for (path in paths) keys += "$verb $path"
        }
        return keys
    }

    private fun resolveConstants(source: String): Map<String, String> {
        val raw = CONST.findAll(source).associate { it.groupValues[1] to it.groupValues[2] }
        val resolved = raw.toMutableMap()
        repeat(MAX_CONST_DEPTH) {
            for ((name, value) in resolved.toMap()) {
                resolved[name] = value.replace(Regex("""\$\{?(\w+)\}?""")) { ref ->
                    resolved[ref.groupValues[1]] ?: ref.value
                }
            }
        }
        return resolved
    }

    private fun stripComments(text: String): String = text
        .replace(Regex("""(?s)/\*.*?\*/"""), "")
        .replace(Regex("""(?m)^\s*//.*$"""), "")

    private fun pathsIn(chunk: String, consts: Map<String, String>): Set<String> {
        val paths = sortedSetOf<String>()
        for (literal in STRING_LITERAL.findAll(chunk)) {
            val text = literal.groupValues[1]
            if (PATH_REF.containsMatchIn(text)) normalize(text, consts)?.let { paths += it }
        }
        val withoutLiterals = chunk.replace(STRING_LITERAL, "\"\"")
        for (bare in BARE_PATH.findAll(withoutLiterals)) {
            consts[bare.groupValues[1]]?.let {
                normalize(
                    it,
                    consts
                )?.let { path -> paths += path }
            }
        }
        return paths
    }

    private fun normalize(template: String, consts: Map<String, String>): String? {
        var text = template.replace("\$PLACEHOLDER_ORIGIN", "")
        text = PATH_REF.replace(text) { consts[it.groupValues[1]] ?: it.value }
        text = text.replace(Regex("""\$\{[^}]*\}"""), "{}").replace(Regex("""\$\w+"""), "{}")
        text = text.substringBefore('?').removePrefix("/api/v1")
        return text.takeIf { it.startsWith("/") }
    }

    private const val MAX_CONST_DEPTH = 4
}
