package dev.njzy.purevideo.core.source

import java.io.IOException

/** Android replacement for the two UnmarshalException constructors used by dcerpc. */
internal class SmbRpcDecodeException : IOException {
    constructor(message: String) : super(message)
    constructor(message: String, cause: Exception) : super(message, cause)
}
