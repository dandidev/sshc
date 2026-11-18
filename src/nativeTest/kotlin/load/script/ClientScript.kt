package io.github.dandidev.sshc.load.script

/**
 * What one simulated client does, in order. It must make sense on its own: nothing but waiting is possible while
 * the client is not connected, and a client that is connected cannot connect again until the connection has ended.
 */
internal class ClientScript(val name: String, val steps: List<Step>) {
    init {
        require(name.isNotBlank()) { "a client needs a name" }
        require(steps.isNotEmpty()) { "the script of $name has no steps" }
        var isConnected = false
        for (step in steps) {
            when (step) {
                is Step.Wait, is Step.WaitUntil -> {}
                Step.Connect -> {
                    require(!isConnected) { "$name connects while it is connected" }
                    isConnected = true
                }
                Step.Quit, Step.Vanish, Step.Reset -> {
                    require(isConnected) { "$name is not connected for $step" }
                    isConnected = false
                }
                is Step.Say, is Step.SayPrivately, is Step.GoTo -> require(isConnected) { "$name is not connected for $step" }
            }
        }
    }

    override fun toString(): String = "ClientScript($name, ${steps.size} steps)"
}

/** A named set of clients that run together: what a load run plays. */
internal class Scenario(val name: String, val scripts: List<ClientScript>) {
    init {
        require(scripts.isNotEmpty()) { "the scenario $name has no clients" }
        val names = scripts.map { it.name }
        require(names.toSet().size == names.size) { "the scenario $name has two clients with one name" }
    }
}
