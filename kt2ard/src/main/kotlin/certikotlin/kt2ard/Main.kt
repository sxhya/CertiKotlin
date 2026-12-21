package certikotlin.kt2ard

import org.jetbrains.kotlin.cli.jvm.compiler.setupIdeaStandaloneExecution
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    // As kotlinc's own main does: the compiler pulls in Swing through PSI, so never start a UI thread.
    if (System.getProperty("java.awt.headless") == null) System.setProperty("java.awt.headless", "true")
    setupIdeaStandaloneExecution()

    exitProcess(Kt2Ard.exec(System.err, args).code)
}
