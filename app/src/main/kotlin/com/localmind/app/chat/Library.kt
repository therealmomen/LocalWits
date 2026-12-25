package com.localmind.app.chat

import android.net.Uri
import com.localmind.data.search.LocalSearch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** Puts documents where every chat and goal can search them. */
@Singleton
class Library @Inject constructor(private val attachments: AttachmentStore, private val search: LocalSearch) {
    /** Throws [AttachmentException]. */
    suspend fun add(uri: Uri) = withContext(Dispatchers.IO) {
        val copy = attachments.addDocument(uri)
        try {
            val text = attachments.textOf(copy)
            search.add(copy.name, text.length, DocumentSearch(text).parts.map { it.placed })
        } finally {
            attachments.file(copy).delete()
        }
    }
}
