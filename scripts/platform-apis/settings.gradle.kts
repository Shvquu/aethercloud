rootProject.name = "platform-apis"
include("brigadier", "velocity-brigadier", "velocity-3.4.0", "velocity-4.4.2", "proxy-3.4.0", "proxy-4.4.2")
include("paper-1.21.4", "paper-1.21.8", "paper-1.21.11", "paper-26.1.2", "paper-26.2", "paper-26.3")
rootProject.children.forEach { it.projectDir = file("build/projects/${it.name}").apply { mkdirs() } }
