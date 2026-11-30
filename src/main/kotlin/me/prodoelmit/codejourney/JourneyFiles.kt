package me.prodoelmit.codejourney

import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.prodoelmit.codejourney.resolve.AnchorMatch
import java.nio.file.InvalidPathException
import java.nio.file.Path

/** Finds the files a journey names and searches their documents. */
internal class JourneyFiles(private val project: Project) {
    sealed interface Searched<out T> {
        /** @param text the searched text, which [marker] and offsets in [value] refer to */
        class Done<T>(val value: T, val marker: RangeMarker?, val text: CharSequence) : Searched<T>

        class Failed(val reason: String) : Searched<Nothing>
    }

    private class Snapshot(val document: Document, val text: CharSequence, val stamp: Long)

    /** Directory relative paths start from: [root] (itself relative to the project), else the project's. */
    fun base(root: String?): Path? = try {
        val project = project.basePath?.let { Path.of(it) }
        if (root == null) project else project?.resolve(root) ?: Path.of(root)
    } catch (_: InvalidPathException) {
        null
    }

    /** Absolute normalized form of [path], whether or not there is such a file. */
    fun path(path: String, root: String?): Path? = try {
        val requested = Path.of(path)
        val absolute = if (requested.isAbsolute) requested else base(root)?.resolve(requested)
        absolute?.takeIf { it.isAbsolute }?.normalize()
    } catch (_: InvalidPathException) {
        null
    }

    suspend fun locate(path: String, root: String?): VirtualFile? = withContext(Dispatchers.IO) {
        val nioPath = path(path, root) ?: return@withContext null
        val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(nioPath)
            ?: return@withContext null
        // The file may just have been edited outside the IDE.
        VfsUtil.markDirtyAndRefresh(false, false, false, file)
        readAction { file.takeIf { it.isValid && !it.isDirectory } }
    }

    /**
     * Runs [search] on the document of [file] outside of the read lock, marks the range it found
     * and retries if the document changes meanwhile.
     */
    suspend fun <T> inDocument(
        file: VirtualFile,
        match: (T) -> AnchorMatch?,
        search: CoroutineScope.(CharSequence) -> T,
    ): Searched<T> {
        if (readAction { file.length } > MAX_FILE_BYTES) return Searched.Failed("File is larger than 5 MB")
        repeat(ATTEMPTS) {
            val snapshot = readAction {
                FileDocumentManager.getInstance().getDocument(file)
                    ?.let { Snapshot(it, it.immutableCharSequence, it.modificationStamp) }
            } ?: return Searched.Failed("Not a text file")
            val value = withContext(Dispatchers.Default) { search(snapshot.text) }
            val found = match(value) ?: return Searched.Done(value, null, snapshot.text)
            val marker = readAction {
                if (snapshot.document.modificationStamp != snapshot.stamp) null
                else snapshot.document.createRangeMarker(found.startOffset, found.endOffset)
            }
            if (marker != null) return Searched.Done(value, marker, snapshot.text)
        }
        return Searched.Failed("File kept changing while the anchor was being located")
    }

    private companion object {
        const val MAX_FILE_BYTES = 5L * 1024 * 1024
        const val ATTEMPTS = 3
    }
}
