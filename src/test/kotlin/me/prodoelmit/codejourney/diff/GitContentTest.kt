package me.prodoelmit.codejourney.diff

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import me.prodoelmit.codejourney.model.BlockStatus
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class GitContentTest : BasePlatformTestCase() {
    private lateinit var repo: Path

    override fun setUp() {
        super.setUp()
        repo = Files.createTempDirectory("journey-git")
        git("init", "-q")
        repo.resolve("dir").createDirectories()
        repo.resolve("dir/a.txt").writeText("one\n")
        commit("first")
        repo.resolve("dir/a.txt").writeText("two\n")
        commit("second")
    }

    override fun tearDown() {
        try {
            repo.toFile().deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    /** The production code may not run on the EDT, which a platform test is on. */
    private fun read(path: String, ref: String): GitContent.Result =
        com.intellij.openapi.application.ApplicationManager.getApplication()
            .executeOnPooledThread<GitContent.Result> { GitContent.read(repo.resolve(path), ref) }
            .get()

    private fun status(path: String, ref: String) = (read(path, ref) as GitContent.Result.Failed).problem.status

    fun testReadsRevisions() {
        assertEquals(GitContent.Result.Text("two\n"), read("dir/a.txt", "HEAD"))
        assertEquals(GitContent.Result.Text("one\n"), read("dir/a.txt", "HEAD~1"))
    }

    fun testReadsAFileThatIsGoneWithItsDirectory() {
        repo.resolve("dir").toFile().deleteRecursively()
        assertEquals(GitContent.Result.Text("two\n"), read("dir/a.txt", "HEAD"))
    }

    fun testReportsProblems() {
        assertEquals(BlockStatus.UNKNOWN_REF, status("dir/a.txt", "no-such-ref"))
        assertEquals(BlockStatus.UNKNOWN_REF, status("dir/a.txt", "--output=x"))
        assertEquals(BlockStatus.FILE_NOT_FOUND, status("dir/b.txt", "HEAD"))
    }

    fun testReportsABigFile() {
        repo.resolve("big.txt").writeText("x".repeat(GitContent.MAX_BYTES.toInt() + 1))
        commit("big")
        assertEquals(BlockStatus.TOO_BIG, status("big.txt", "HEAD"))
    }

    fun testReportsADirectoryOutsideAnyRepository() {
        val outside = Files.createTempDirectory("journey-no-git")
        try {
            val result = com.intellij.openapi.application.ApplicationManager.getApplication()
                .executeOnPooledThread<GitContent.Result> { GitContent.read(outside.resolve("a"), "HEAD") }
                .get()
            assertEquals(BlockStatus.GIT_FAILED, (result as GitContent.Result.Failed).problem.status)
        } finally {
            outside.toFile().deleteRecursively()
        }
    }

    private fun commit(message: String) {
        git("add", "-A")
        git(
            "-c", "user.name=test", "-c", "user.email=test@example.invalid", "-c", "commit.gpgsign=false",
            "commit", "-q", "--no-verify", "-m", message,
        )
    }

    private fun git(vararg arguments: String) {
        val process = ProcessBuilder(listOf("git", *arguments)).directory(repo.toFile()).inheritIO().start()
        assertEquals(arguments.joinToString(" "), 0, process.waitFor())
    }
}
