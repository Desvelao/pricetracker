package app.example.pricetracker.textimport

import app.example.pricetracker.domain.textimport.ImportDraft
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Holds a pasted or shared list between the paste screen and the review screen. In memory only. */
@Singleton
class TextImportSession @Inject constructor() {
    val text = MutableStateFlow("")
    val draft = MutableStateFlow<ImportDraft?>(null)

    /** The title the sending app gave the note, offered as the new list's name. */
    var suggestedListName: String = ""
        private set

    /** Counts shares received; [consumeShare] makes sure each one opens the screen once (not again after a rotation). */
    val shares = MutableStateFlow(0)
    private var handled = 0

    fun receiveShare(text: String, title: String?) {
        this.text.value = text.take(MAX_SHARED_CHARS)
        draft.value = null
        suggestedListName = title?.trim().orEmpty().take(60)
        shares.update { it + 1 }
    }

    fun consumeShare(): Boolean = if (shares.value > handled) { handled = shares.value; true } else false

    fun clear() {
        text.value = ""
        draft.value = null
        suggestedListName = ""
    }

    private companion object { const val MAX_SHARED_CHARS = 50_000 }
}
