import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.*
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import java.io.*
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

/**
 * Writes the command that starts a server (what its runServer task runs) to a file, for [RunNetwork].
 * It is a task of the server's own project because that is where its classpath can be resolved.
 */
@DisableCachingByDefault(because = "The file holds absolute paths")
abstract class WriteLaunch : DefaultTask() {
    @get:Input
    abstract val serverName: Property<String>
    @get:Input
    abstract val java: Property<String>
    @get:Input
    abstract val jvmArgs: ListProperty<String>
    @get:Classpath
    abstract val classpath: ConfigurableFileCollection
    @get:Input
    abstract val mainClass: Property<String>
    @get:Input
    abstract val args: ListProperty<String>
    @get:Input
    abstract val workingDir: Property<String>

    /** What the server's environment adds to the one it is started from. */
    @get:Input
    abstract val environment: MapProperty<String, String>

    @get:OutputFile
    abstract val file: RegularFileProperty

    @TaskAction
    fun write() {
        val text =
            buildString {
                appendLine("name=${serverName.get()}")
                appendLine("dir=${workingDir.get()}")
                environment.get().forEach { (key, value) -> appendLine("env.$key=$value") }
                appendLine(SEPARATOR)
                val command = buildList {
                    addAll(listOf(this@WriteLaunch.java.get()))
                    addAll(this@WriteLaunch.jvmArgs.get())
                    addAll(listOf("-cp", this@WriteLaunch.classpath.asPath, this@WriteLaunch.mainClass.get()))
                    addAll(this@WriteLaunch.args.get())
                }
                command.forEach { appendLine(it) }
            }
        file.get().asFile.apply { parentFile.mkdirs() }.writeText(text)
    }

    companion object {
        const val SEPARATOR = "---"
    }
}

/** A server to start, as [WriteLaunch] wrote it. */
private class Launch(
    val name: String,
    val directory: File,
    val environment: Map<String, String>,
    val command: List<String>
) {
    companion object {
        fun read(file: File): Launch {
            val lines = file.readLines()
            val split = lines.indexOf(WriteLaunch.SEPARATOR)
            val header = lines.take(split).associate { it.substringBefore('=') to it.substringAfter('=') }
            return Launch(
                header.getValue("name"),
                File(header.getValue("dir")),
                header.filterKeys { it.startsWith("env.") }.mapKeys { it.key.removePrefix("env.") },
                lines.drop(split + 1),
            )
        }
    }
}

/**
 * Starts every server at once and stays until they have all stopped.
 *
 * It is one task with one thread per server instead of one blocking task per server, because Gradle
 * holds back the output of all but one of the tasks running at the same time (for about 30 seconds)
 * and needs a free worker for each of them. Here the lines of every server appear as they are
 * written, whole, and what is typed goes to all of them, so `stop` stops the network. When the
 * build is cancelled (Ctrl+C) Gradle aborts the processes, which save their worlds before exiting.
 */
@UntrackedTask(because = "Starts servers that run until they are stopped")
abstract class RunNetwork @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    /** The files written by the [WriteLaunch] tasks of the servers. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val launches: ConfigurableFileCollection

    @TaskAction
    fun run() {
        val servers = launches.files.map { Launch.read(it) }.sortedBy { it.name }
        if (servers.isEmpty()) throw GradleException("There is no server to run")
        servers.forEach { it.directory.mkdirs() }
        logger.lifecycle("Starting {}. Type 'stop' or press Ctrl+C to stop them all.", servers.joinToString { it.name })

        val lock = Any()
        val console = Broadcast(servers.size)
        val feeder = console.start()
        val exits = ConcurrentHashMap<String, Int>()
        val threads =
            servers.mapIndexed { index, server ->
                val name = server.name
                Thread(
                    {
                        val code =
                            try {
                                exec.exec {
                                    commandLine(server.command)
                                    workingDir = server.directory
                                    environment(server.environment)
                                    standardInput = console.input(index)
                                    standardOutput = Lines(System.out, lock)
                                    errorOutput = Lines(System.err, lock)
                                    isIgnoreExitValue = true
                                }.exitValue
                            } catch (e: Exception) {
                                logger.error("$name could not run: ${e.message}")
                                -1
                            } finally {
                                console.close(index)
                            }
                        exits[name] = code
                        logger.lifecycle("{} exited with code {}", name, code)
                    },
                    "run-$name",
                ).also { it.start() }
            }
        try {
            threads.forEach { it.join() }
        } finally {
            feeder.interrupt()
        }

        // 130 and 143 are Ctrl+C and SIGTERM: a stop, not a failure
        val failed = exits.filterValues { it !in setOf(0, 130, 143) }
        if (failed.isNotEmpty()) throw GradleException("Failed: " + failed.entries.joinToString { "${it.key} (${it.value})" })
    }
}

/** Passes what is typed to every server. */
private class Broadcast(count: Int) {
    private val outs = List(count) { PipedOutputStream() }
    private val ins = outs.map { PipedInputStream(it) }

    fun input(index: Int): InputStream = ins[index]

    /** A server that is gone no longer reads: closing its end makes the writes to it fail, harmlessly. */
    fun close(index: Int) = ins[index].close()

    fun start(): Thread =
        Thread {
            try {
                val buffer = ByteArray(1024)
                while (true) {
                    val read = System.`in`.read(buffer)
                    if (read < 0) break
                    for (out in outs) {
                        try {
                            out.write(buffer, 0, read)
                            out.flush()
                        } catch (_: IOException) {
                            // that server is gone
                        }
                    }
                }
                // a pipe whose writing thread has ended fails its reader, so stay until interrupted
                Thread.sleep(Long.MAX_VALUE)
            } catch (_: Exception) {
                // interrupted, as the servers have stopped (Gradle wraps it when it comes from stdin)
            }
        }.apply {
            isDaemon = true
            start()
        }
}

/** Prints whole lines, so the output of servers running together does not mix inside a line. */
private class Lines(private val target: PrintStream, private val lock: Any) : OutputStream() {
    private val line = java.io.ByteArrayOutputStream()

    override fun write(byte: Int) {
        when (byte) {
            '\n'.code -> emit()
            '\r'.code -> {}
            else -> line.write(byte)
        }
    }

    override fun close() {
        if (line.size() > 0) emit()
    }

    private fun emit() {
        val text = line.toString(Charsets.UTF_8)
        line.reset()
        synchronized(lock) { target.println(text) }
    }
}
