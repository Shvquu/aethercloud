package cloud.aether.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.Handle
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.util.zip.ZipFile

/**
 * Checks that compiled classes link against another version of the platform: every referenced class, method and field of the
 * platform has to exist with the same signature. Compiling again does not show this, because a changed return type compiles
 * and still fails at runtime.
 */
@CacheableTask
abstract class LinkCheck : DefaultTask() {
    @get:Classpath
    abstract val classes: ConfigurableFileCollection

    @get:Classpath
    abstract val platform: ConfigurableFileCollection

    @get:OutputFile
    abstract val report: RegularFileProperty

    private class Type(val parents: List<String>, val members: Set<String>)

    private val prefixes = listOf("org/bukkit/", "io/papermc/", "com/destroystokyo/", "com/velocitypowered/", "net/kyori/")
    private val objectMethods = Any::class.java.methods.map { it.name }.toSet() + setOf("getClass", "notify", "notifyAll", "wait")

    @TaskAction
    fun check() {
        val types = HashMap<String, Type>()
        platform.files.filter { it.name.endsWith(".jar") }.forEach { jar ->
            ZipFile(jar).use { zip ->
                zip.entries().asSequence().filter { it.name.endsWith(".class") && prefixes.any(it.name::startsWith) }.forEach { entry ->
                    val reader = ClassReader(zip.getInputStream(entry).readBytes())
                    val members = HashSet<String>()
                    reader.accept(object : ClassVisitor(Opcodes.ASM9) {
                        override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<String>?): MethodVisitor? {
                            members += name + descriptor
                            return null
                        }

                        override fun visitField(access: Int, name: String, descriptor: String, signature: String?, value: Any?) = null.also {
                            members += "$name $descriptor"
                        }
                    }, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG)
                    types[reader.className] = Type(listOfNotNull(reader.superName) + reader.interfaces, members)
                }
            }
        }
        val problems = sortedSetOf<String>()
        fun known(owner: String, member: String): Boolean {
            // Members inherited from the JDK or a library are not the platform's business.
            val type = types[owner] ?: return prefixes.none(owner::startsWith)
            return member in type.members || type.parents.any { it != "java/lang/Object" && known(it, member) }
        }
        fun reference(user: String, owner: String, member: String?) {
            if (prefixes.none(owner::startsWith)) {
                return
            }
            if (types[owner] == null) {
                problems += "$user uses $owner, which does not exist"
            } else if (member != null && !known(owner, member) && member.substringBefore("(") !in objectMethods) {
                problems += "$user uses $owner.$member, which does not exist"
            }
        }
        classes.asFileTree.filter { it.name.endsWith(".class") }.forEach { file ->
            val reader = ClassReader(file.readBytes())
            reader.accept(object : ClassVisitor(Opcodes.ASM9) {
                override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<String>?) =
                    object : MethodVisitor(Opcodes.ASM9) {
                        override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) =
                            reference(reader.className, owner, name + descriptor)

                        override fun visitFieldInsn(opcode: Int, owner: String, name: String, descriptor: String) =
                            reference(reader.className, owner, "$name $descriptor")

                        override fun visitTypeInsn(opcode: Int, type: String) = reference(reader.className, type, null)

                        override fun visitInvokeDynamicInsn(name: String, descriptor: String, bootstrap: Handle, vararg arguments: Any) =
                            arguments.filterIsInstance<Handle>().forEach { reference(reader.className, it.owner, it.name + it.desc) }
                    }
            }, ClassReader.SKIP_DEBUG)
        }
        report.get().asFile.writeText(problems.joinToString("\n").ifEmpty { "ok" } + "\n")
        if (problems.isNotEmpty()) {
            throw GradleException("The plugin does not run on this version of the platform:\n  " + problems.joinToString("\n  "))
        }
    }
}
