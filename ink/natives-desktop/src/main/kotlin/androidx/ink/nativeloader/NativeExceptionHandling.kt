package androidx.ink.nativeloader

/** Callback object invoked via JNI to throw a JVM exception for a non-OK `absl::Status`. */
@UsedByNative
internal object NativeExceptionHandling {
    @UsedByNative
    @JvmStatic
    fun throwForNonOkStatus(statusCode: Int, statusMessage: String) {
        when (statusCode) {
            StatusCode.OK ->
                throw IllegalStateException(
                    "Attempting to throw an exception from status, but status is OK."
                )
            StatusCode.FAILED_PRECONDITION -> throw IllegalStateException(statusMessage)
            StatusCode.INVALID_ARGUMENT -> throw IllegalArgumentException(statusMessage)
            StatusCode.NOT_FOUND -> throw NoSuchElementException(statusMessage)
            StatusCode.OUT_OF_RANGE -> throw IndexOutOfBoundsException(statusMessage)
            StatusCode.UNIMPLEMENTED -> throw UnsupportedOperationException(statusMessage)
            else -> throw RuntimeException(statusMessage)
        }
    }
}

private object StatusCode {
    val OK = StatusNative.statusCodeOk()
    val FAILED_PRECONDITION = StatusNative.statusCodeFailedPrecondition()
    val INVALID_ARGUMENT = StatusNative.statusCodeInvalidArgument()
    val NOT_FOUND = StatusNative.statusCodeNotFound()
    val OUT_OF_RANGE = StatusNative.statusCodeOutOfRange()
    val UNIMPLEMENTED = StatusNative.statusCodeUnimplemented()
}

@UsedByNative
@OptIn(InkInternalOnlyApi::class)
internal object StatusNative {
    init {
        NativeLoader.load()
    }

    @UsedByNative external fun statusCodeOk(): Int
    @UsedByNative external fun statusCodeFailedPrecondition(): Int
    @UsedByNative external fun statusCodeInvalidArgument(): Int
    @UsedByNative external fun statusCodeNotFound(): Int
    @UsedByNative external fun statusCodeOutOfRange(): Int
    @UsedByNative external fun statusCodeUnimplemented(): Int
    @UsedByNative external fun throwExceptionFromOkStatusForTesting()
    @UsedByNative external fun throwExceptionFromFailedPreconditionForTesting(message: String)
    @UsedByNative external fun throwExceptionFromInvalidArgumentForTesting(message: String)
    @UsedByNative external fun throwExceptionFromNotFoundForTesting(message: String)
    @UsedByNative external fun throwExceptionFromOutOfRangeForTesting(message: String)
    @UsedByNative external fun throwExceptionFromUnimplementedForTesting(message: String)
    @UsedByNative external fun throwExceptionFromUnknownStatusCodeForTesting(statusCode: Int, message: String)
}
