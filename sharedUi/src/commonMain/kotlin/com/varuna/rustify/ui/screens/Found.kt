package com.varuna.rustify.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.varuna.rustify.util.LocalSearch

/**
 * What of [items] answers to [query], best first, or all of them when nothing is asked.
 *
 * It follows a live list as it grows: a copy is the key, since the list itself is one object whatever it holds, and an
 * index keyed on it was made of the first page only. The list is folded when it changes, not at every keystroke, and not
 * at all until something is asked: thousands of songs arriving in pages were folded again at each one.
 */
@Composable
fun <T> rememberFound(index: String, items: List<T>, query: String, id: (T) -> String?, fields: (T) -> List<String>): List<T> {
    val now = items.toList()
    val asked = query.isNotBlank()
    remember(index, now, asked) { if (asked) LocalSearch.index(index, now, id, fields) }
    return remember(index, now, query) { LocalSearch.filter(index, now, query, id) }
}
