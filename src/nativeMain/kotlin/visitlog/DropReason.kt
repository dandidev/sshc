package io.github.dandidev.sshc.visitlog

/**
 * The reason the server threw a person out of the club, with the [words] the log says it in, whichever part decided
 * it. A client dropped during its login is `ssh`'s to log.
 */
internal enum class DropReason(val words: String) {
    FLOODING("flooding"),
    INPUT_OVERFLOW("too much input"),
    NOT_READING("not reading"),
    NO_ANSWER("no answer from the club"),
    NODE_LOST("the cluster took this node for gone"),
}
