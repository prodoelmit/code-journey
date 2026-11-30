package me.prodoelmit.codejourney.diff

import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.execution.process.ProcessOutput
import me.prodoelmit.codejourney.model.BlockStatus
import me.prodoelmit.codejourney.model.Problem
import java.nio.file.Files
import java.nio.file.Path

/** Reads a file as it was at a git revision. Blocks; not for the EDT. */
object GitContent {
    const val MAX_BYTES = 1L * 1024 * 1024
    private const val TIMEOUT_MILLIS = 10_000

    sealed interface Result {
        data class Text(val text: String) : Result

        data class Failed(val problem: Problem) : Result
    }

    private class Failure(val problem: Problem) : Exception(problem.message)

    /** @param file absolute and normalized; it need not exist in the working tree */
    fun read(file: Path, ref: String): Result = try {
        Result.Text(blob(file, ref))
    } catch (failure: Failure) {
        Result.Failed(failure.problem)
    } catch (e: ExecutionException) {
        Result.Failed(Problem(BlockStatus.GIT_FAILED, "Cannot run git: ${e.message}"))
    }

    private fun blob(file: Path, ref: String): String {
        if (ref.isBlank() || ref.startsWith("-") || ref.any { it.isISOControl() }) {
            fail(BlockStatus.UNKNOWN_REF, "Not a revision: $ref")
        }
        var directory: Path? = file.parent
        while (directory != null && !Files.isDirectory(directory)) directory = directory.parent
        if (directory == null) fail(BlockStatus.FILE_NOT_FOUND, "No such directory")

        // The prefix is the directory's path inside the repository, whatever symlinks lead to it.
        val prefix = run(directory, "rev-parse", "--show-prefix")
        if (prefix.exitCode != 0) fail(BlockStatus.GIT_FAILED, "Not in a git repository: ${error(prefix)}")
        val path = prefix.stdout.trimEnd('\n') + directory.relativize(file).joinToString("/")

        val commit = run(directory, "rev-parse", "--verify", "--quiet", "--end-of-options", "$ref^{commit}")
        if (commit.exitCode != 0) fail(BlockStatus.UNKNOWN_REF, "No such revision: $ref")
        val spec = "${commit.stdout.trim()}:$path"

        val size = run(directory, "cat-file", "-s", spec)
        if (size.exitCode != 0) fail(BlockStatus.FILE_NOT_FOUND, "$path is not in $ref")
        val bytes = size.stdout.trim().toLongOrNull() ?: fail(BlockStatus.GIT_FAILED, "Unexpected size of $path")
        if (bytes > MAX_BYTES) fail(BlockStatus.TOO_BIG, "$path in $ref is larger than 1 MB")

        val content = run(directory, "cat-file", "blob", spec)
        if (content.exitCode != 0) fail(BlockStatus.GIT_FAILED, "Cannot read $path in $ref: ${error(content)}")
        return content.stdout
    }

    private fun run(directory: Path, vararg arguments: String): ProcessOutput {
        val command = GeneralCommandLine(listOf("git") + arguments)
            .withWorkingDirectory(directory)
            .withCharset(Charsets.UTF_8)
        val output = CapturingProcessHandler(command).runProcess(TIMEOUT_MILLIS)
        if (output.isTimeout) fail(BlockStatus.GIT_FAILED, "git did not finish in ${TIMEOUT_MILLIS / 1000} s")
        return output
    }

    private fun error(output: ProcessOutput): String = output.stderr.trim().lineSequence().firstOrNull().orEmpty()

    private fun fail(status: BlockStatus, message: String): Nothing = throw Failure(Problem(status, message))
}
