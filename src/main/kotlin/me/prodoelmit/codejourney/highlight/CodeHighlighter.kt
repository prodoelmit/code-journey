package me.prodoelmit.codejourney.highlight

import com.intellij.lang.Language
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.fileTypes.UnknownFileType
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.ui.ColorUtil
import com.intellij.ui.JBColor
import me.prodoelmit.codejourney.model.BlockStatus
import me.prodoelmit.codejourney.model.Problem
import me.prodoelmit.codejourney.ui.DiffPalette
import me.prodoelmit.codejourney.ui.StyledCode
import me.prodoelmit.codejourney.ui.StyledLine
import me.prodoelmit.codejourney.ui.StyledRun
import java.awt.Color
import java.awt.Font
import java.util.concurrent.CancellationException

/** Colours code with the editor's lexer-based highlighting. Every call needs read access. */
class CodeHighlighter(private val project: Project) {
    /** @param problem why [lines] are not coloured */
    data class Result(val lines: List<StyledLine>, val problem: Problem?)

    /**
     * The characters `[start, end)` of [text], coloured as the part of [file] they are.
     * The whole text is lexed, so the excerpt may start anywhere.
     */
    fun excerpt(file: VirtualFile, text: CharSequence, start: Int = 0, end: Int = text.length): List<StyledLine> = try {
        val scheme = EditorColorsManager.getInstance().globalScheme
        val highlighter = EditorHighlighterFactory.getInstance().createEditorHighlighter(file, scheme, project)
        highlighter.setText(text)
        val runs = mutableListOf<StyledRun>()
        var covered = start
        val iterator = highlighter.createIterator(start)
        while (!iterator.atEnd() && iterator.start < end) {
            val from = maxOf(iterator.start, covered)
            val to = minOf(iterator.end, end)
            if (to > from) {
                if (from > covered) runs += StyledRun(text.substring(covered, from))
                val attributes = iterator.textAttributes
                runs += StyledRun(
                    text.substring(from, to),
                    attributes?.foregroundColor?.let(::css),
                    bold = (attributes?.fontType ?: 0) and Font.BOLD != 0,
                    italic = (attributes?.fontType ?: 0) and Font.ITALIC != 0,
                )
                covered = to
            }
            iterator.advance()
        }
        if (covered < end) runs += StyledRun(text.substring(covered, end))
        StyledCode.lines(runs)
    } catch (e: Throwable) {
        rethrowCancellation(e)
        LOG.warn("Cannot highlight ${file.name}", e)
        StyledCode.plain(text.substring(start, end))
    }

    /** A text that is not the content of a file in the project, coloured by the type [fileName] suggests. */
    fun detached(fileName: String, text: String): List<StyledLine> = try {
        val fileType = FileTypeManager.getInstance().getFileTypeByFileName(fileName)
        excerpt(LightVirtualFile(fileName, fileType, text), text)
    } catch (e: Throwable) {
        rethrowCancellation(e)
        LOG.warn("Cannot highlight $fileName", e)
        StyledCode.plain(text)
    }

    /** A fenced block whose language is [language]. */
    fun fence(language: String, code: String): Result {
        val tag = language.lowercase()
        if (tag in DIFF_TAGS) return Result(StyledCode.diff(code, diffPalette()), null)
        if (tag in PLAIN_TAGS) return Result(StyledCode.plain(code), null)
        return try {
            val fileType = fileType(tag)
                ?: return Result(
                    StyledCode.plain(code),
                    Problem(BlockStatus.UNKNOWN_LANGUAGE, "No highlighting for this language; shown plain"),
                )
            val extension = fileType.defaultExtension.ifEmpty { tag }
            val file = LightVirtualFile("snippet.$extension", fileType, code)
            Result(excerpt(file, code), null)
        } catch (e: Throwable) {
            rethrowCancellation(e)
            LOG.warn("Cannot highlight a $language block", e)
            Result(StyledCode.plain(code), Problem(BlockStatus.HIGHLIGHT_FAILED, "Highlighting failed; shown plain"))
        }
    }

    fun diffPalette(): DiffPalette {
        val scheme = EditorColorsManager.getInstance().globalScheme
        fun background(key: String, fallback: JBColor): String {
            val attributes = scheme.getAttributes(TextAttributesKey.find(key))
            return css(attributes?.backgroundColor ?: fallback)
        }
        return DiffPalette(
            added = background("DIFF_INSERTED", JBColor(Color(0xBEE6BE), Color(0x294436))),
            removed = background("DIFF_DELETED", JBColor(Color(0xD6D6D6), Color(0x484A4A))),
        )
    }

    private fun fileType(tag: String): FileType? {
        val byExtension = FileTypeManager.getInstance().getFileTypeByExtension(ALIASES[tag] ?: tag)
        if (isHighlightable(byExtension)) return byExtension
        return Language.getRegisteredLanguages()
            .firstOrNull { it.id.equals(tag, ignoreCase = true) || it.displayName.equals(tag, ignoreCase = true) }
            ?.associatedFileType
            ?.takeIf(::isHighlightable)
    }

    private fun isHighlightable(type: FileType) = type !is UnknownFileType && type !is PlainTextFileType

    private fun rethrowCancellation(e: Throwable) {
        if (e is ProcessCanceledException || e is CancellationException) throw e
    }

    private fun css(color: Color): String = "#" + ColorUtil.toHex(color)

    private companion object {
        val LOG = logger<CodeHighlighter>()
        val DIFF_TAGS = setOf("diff", "patch", "udiff")
        val PLAIN_TAGS = setOf("text", "txt", "plain", "plaintext", "none")

        /** Fence tags that are not the usual extension of their language. */
        val ALIASES = mapOf(
            "c++" to "cpp", "cxx" to "cpp", "python" to "py", "kotlin" to "kt", "javascript" to "js",
            "typescript" to "ts", "bash" to "sh", "shell" to "sh", "zsh" to "sh", "csharp" to "cs", "c#" to "cs",
            "rust" to "rs", "ruby" to "rb", "yaml" to "yml", "markdown" to "md", "objective-c" to "m",
            "golang" to "go",
        )
    }
}
