package org.samesame.notes.web.library.sync

import kotlinx.coroutines.test.runTest
import org.samesame.notes.sync.core.crypto.Encoding
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * The same locked note that `LockedNoteUnlockTest` creates with the JVM phone code (1000 iterations, password
 * `hunter2`, note `note-1`), frozen as bytes so the browser path is checked on wasmJs as well as on the desktop:
 * PBKDF2 + AES-GCM + the inner ZIP all have to agree with the phone. Regenerate only if the on-disk lock format
 * changes on purpose.
 */
class LockedNoteUnlockFixtureTest {
    @Test
    fun noteLockedOnThePhoneOpensWithTheSamePassword() = runTest {
        val config = Encoding.fromBase64Url(FIXTURE_CONFIG)
        val container = Encoding.fromBase64Url(FIXTURE_CONTAINER)
        val bundle = LockedNoteUnlock.unlock(container, config, "hunter2".toCharArray())
        assertEquals("note-1", bundle.noteId)
        assertEquals("Secret plans", bundle.document.title)
    }

    @Test
    fun wrongPasswordIsRejected() = runTest {
        val config = Encoding.fromBase64Url(FIXTURE_CONFIG)
        val container = Encoding.fromBase64Url(FIXTURE_CONTAINER)
        assertFailsWith<WrongLockPasswordException> {
            LockedNoteUnlock.unlock(container, config, "hunter3".toCharArray())
        }
    }

    private companion object {
        const val FIXTURE_CONFIG =
            "U1NMSwAAAAMAAAPoAAAAAAAAABBlZppdFFr8WAM6EMf6jRZJAAAAPP3vN6ctSduXXkXQy3x1koOyJpxlbx7VHqj" +
                "--e2XzNQqrVgpjWQ62TKPvUNRpJ09mCJKmLTvpbIHQccHif____8AAAGiZgbkqwAAABCBYPfDPKGr-i5d6Tr39SoQ"

        const val FIXTURE_CONTAINER =
            "UEsDBBQAAAgIAAAAIQABrcuyyAAAAMMAAAANAAAAbWFuaWZlc3QuanNvbgHDADz_eyJmb3JtYXQiOiJzYW1lc2FtZS1ub3RlIiwi" +
                "Zm9ybWF0VmVyc2lvbiI6MSwiY29udGFpbmVyVmVyc2lvbiI6Miwibm90ZUlkIjoibm90ZS0xIiwKICJsb2NrZWQiOnRydWUsIndy" +
                "YXBwZWRLZXkiOiJnWmdpRmgwS3lPUWU2TlFJcjlEYUp6c2VIZzJtK2IxRys5UkpSazBTRkpuRXlxdmlhMGNNWUFFb1dTK1hQMzFn" +
                "YTB4UDdNM0hVT2JzSmNvRCJ9UEsDBBQAAAgAAAAAIQBKFvDRxwIAAMcCAAALAAAAcGF5bG9hZC5lbmOHjkCsMhIY8ExdQZGd_oQD" +
                "X7agVBRcGO17nydnj2Zi24ML9ik7t7kZBYTG2YxFhmBBXN8J-xP_GWg4Zd3mPrizBPh20M0IJo1StkGcDYun4UFdQZ4f1TlaT-r" +
                "8V-1opv8GkIBXxqpW_pdLnkrORVh1MAV8OxIFCqMQOcnoB6qIRj2Pp3ZiBzn7EGTUv2g_bpoCpygRn_xtW85h02pygPgC2Ce-CK" +
                "vu3FonErHWFIu6Cfq6Kh0qGFiBbhibqkR-b47TW3hs66SlJPIoGyNp6z40ySoByvT7rLfrEDMdgsf0i44qNkQAqeuP7hqEl_MEXs" +
                "gvXb6ISPk3-DCDIDg5z249OwC2gfNXM65OS_q6dEG4RxWXN5gnpBOcP172yA08DS8gBzSbDG3fQRV33trmq_FrBZ_np7WdjfLSXS" +
                "G3w9ITz8GNGJqOcax6swcaqiNjwSuJ68lwz4SBRKbSdE_6kHXybcWovr2hjvDOMDCzUqweP03LQDiBxBTf4D7kWqO-ER9C4E_tIc" +
                "F5X4k3eDa9CtZvRjmZqHjzmej1xsnpS14dveujNQLPwOyFnM3Sg4eOY173aMzVwzzXyc1JUZBNdGSZAX1RqYBMNh3JvMJiN0lsK" +
                "gxEPGmQLn0uCWop6JfwmWpp0H204UT_5QNEpYyYH8iUM6TW7IO0l6S49hp2vLT5dOLflZzrjYq_PIPfuIpG5vLIm_nFh1LBnVkw" +
                "j0AYVHsjqXpRszqwjcfsh9BZML-2vwIlyKQH51zQzoEvnSrccWOfnR6JQCe5Qc0THwBgsa5eEzcw2CC1Dgg-Foeb2w9iCYmBFTJ" +
                "XlK3vTCUgMB8h5lQAMCBzLaXzuzZ1X-a5PeTwS0CZmb-DkPAawXkON1QHne7ms2dAjfgoGESMNp64yO3NR-HSsZ_cN2c0a0kpsW" +
                "rXNw-rgVDwrso2QxEBNlZ2AggiUPTM74lQSwECFAAUAAAICAAAACEAAa3LssgAAADDAAAADQAAAAAAAAAAAAAAAAAAAAAAbWFuaWZl" +
                "c3QuanNvblBLAQIUABQAAAgAAAAAIQBKFvDRxwIAAMcCAAALAAAAAAAAAAAAAAAAAPMAAABwYXlsb2FkLmVuY1BLBQYAAAAAAgACAHQA" +
                "AADjAwAAAAA"
    }
}
