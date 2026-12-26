package app.mymusic.util

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch

/** A screen's data flow that can't take the app down: on an error the screen keeps what it showed last. */
fun <T> Flow<T>.safeFlow(): Flow<T> = catch { e -> android.util.Log.e("MyMusic", "Daten konnten nicht geladen werden", e) }
