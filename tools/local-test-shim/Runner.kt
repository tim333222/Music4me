import java.io.File

/** Minimal reflection runner for the shim: runs every @Test method in the given classes. */
fun main(args: Array<String>) {
    var passed = 0
    val failures = mutableListOf<String>()
    for (cn in args) {
        val cls = Class.forName(cn)
        for (m in cls.declaredMethods.sortedBy { it.name }) {
            if (!m.isAnnotationPresent(org.junit.jupiter.api.Test::class.java)) continue
            val name = "${cls.simpleName}.${m.name}"
            try {
                m.invoke(cls.getDeclaredConstructor().newInstance())
                passed++
                println("PASS  $name")
            } catch (e: java.lang.reflect.InvocationTargetException) {
                val c = e.targetException
                failures += "$name: ${c.javaClass.simpleName}: ${c.message}"
                println("FAIL  $name\n      ${c.javaClass.simpleName}: ${c.message}")
            }
        }
    }
    println("\n$passed passed, ${failures.size} failed")
    File("/tmp/build/test-summary.txt").writeText("$passed passed, ${failures.size} failed\n" + failures.joinToString("\n"))
    if (failures.isNotEmpty()) System.exit(1)
}
