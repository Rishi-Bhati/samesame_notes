package org.samesame.notes.core.model.files

import org.samesame.notes.core.model.Limits

// JVM only: callers catch these as java.io.IOException. The web gets its own errors when the files feature is ported.

/** The file is larger than [Limits.MAX_LIBRARY_FILE_BYTES]. */
class LibraryFileTooLargeException(message: String) : java.io.IOException(message)

/** Importing would leave less than [Limits.LIBRARY_FREE_SPACE_RESERVE_BYTES] free. */
class NotEnoughSpaceException(message: String) : java.io.IOException(message)
