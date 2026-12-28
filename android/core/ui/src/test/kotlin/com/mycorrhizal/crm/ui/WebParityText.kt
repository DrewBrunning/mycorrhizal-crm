package com.mycorrhizal.crm.ui

/**
 * [text] as the `*StringsTest` web comparisons see it. On the web a "title" is the heading of a
 * card on a settings page (sentence case); in the app it names a whole screen, which is Title
 * Case in English (`SentenceCaseStringsTest`). So titles must have the same words, not the same
 * capitals; every other text must match exactly.
 */
internal fun webParityText(webKey: String, text: String?): String? =
    if (webKey == "title") text?.lowercase() else text
