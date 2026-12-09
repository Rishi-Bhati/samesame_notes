package org.samesame.notes.sync.records

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

class NoteRecordsMergePropertyTest {

    private fun randomHlc(rng: Random): Hlc = Hlc(
        wallMs = 1_700_000_000_000L + rng.nextLong(0, 20),
        logical = rng.nextInt(0, 5),
        nodeId = listOf("devA", "devB", "devC")[rng.nextInt(3)],
    )

    private fun randomRecords(rng: Random, noteId: String = "n1"): NoteRecords {
        fun <T> f(v: T) = LwwField(v, randomHlc(rng))
        val header = NoteHeaderRecord(
            noteId = noteId,
            title = f(listOf("Alpha", "Beta", "Gamma")[rng.nextInt(3)]),
            layoutMode = f(if (rng.nextBoolean()) "Pages" else "Infinite"),
            layoutRatio = f("A4Portrait"),
            layoutScroll = f(if (rng.nextBoolean()) "Vertical" else "Horizontal"),
            backgroundColor = f(if (rng.nextBoolean()) null else 0xFFFFFFFFL),
            adjustForDarkMode = f(rng.nextBoolean()),
            markdownJson = f(null),
        )
        val pages = LinkedHashMap<String, PageRecord>()
        for (pid in listOf("p1", "p2", "p3")) {
            if (rng.nextBoolean()) {
                val markups = LinkedHashMap<String, PdfMarkupRecord>()
                if (rng.nextBoolean()) {
                    markups["m1"] = PdfMarkupRecord("m1", f("""{"id":"m1"}"""), f(rng.nextBoolean()))
                }
                pages[pid] = PageRecord(
                    id = pid,
                    orderKey = f(listOf("G", "V", "k", "r")[rng.nextInt(4)]),
                    templateJson = f("""{"type":"builtin","template":"Blank"}"""),
                    backgroundColor = f(if (rng.nextBoolean()) null else 0xFF112233L),
                    isBookmarked = f(rng.nextBoolean()),
                    pdfJson = f(null),
                    sizeJson = f(null),
                    rotation = f(listOf(0, 90, 180, 270)[rng.nextInt(4)]),
                    textMarkup = markups,
                    deleted = f(rng.nextBoolean()),
                )
            }
        }
        val strokes = LinkedHashMap<ElementRecordKey, StrokeRecord>()
        for (eid in 1L..5L) {
            if (rng.nextBoolean()) {
                val key = ElementRecordKey("p1", eid)
                strokes[key] = StrokeRecord(
                    key = key,
                    payloadBase64 = "c3Ryb2tlLQ==$eid",
                    orderKey = listOf("A", "M", "V", "g", "t")[(eid - 1).toInt()],
                    createdAt = randomHlc(rng),
                    deleted = f(rng.nextBoolean()),
                )
            }
        }
        val objects = LinkedHashMap<ElementRecordKey, ObjectRecord>()
        for (eid in 10L..12L) {
            if (rng.nextBoolean()) {
                val key = ElementRecordKey("p1", eid)
                objects[key] = ObjectRecord(
                    key = key,
                    rect = f(RectRecord(rng.nextInt(0, 50).toFloat(), 0f, 100f, 100f)),
                    rotationDeg = f(listOf(0f, 15f, 45f, 90f)[rng.nextInt(4)]),
                    wrap = f(if (rng.nextBoolean()) "InFront" else "Behind"),
                    zOrder = f(listOf("B", "V", "m")[rng.nextInt(3)]),
                    kind = f("image"),
                    propertiesJson = f("""{"type":"image","id":"$eid"}"""),
                    deleted = f(rng.nextBoolean()),
                )
            }
        }
        val texts = LinkedHashMap<String, TextRecord>()
        texts[TextRecord.BODY_ID] = TextRecord(
            id = TextRecord.BODY_ID,
            richTextJson = f("""{"text":"v${rng.nextInt(4)}"}"""),
            deleted = f(false),
        )
        val opaque = LinkedHashMap<String, OpaqueRecord>()
        for (oid in listOf("sdocx-1", "sdocx-2")) {
            if (rng.nextBoolean()) {
                opaque[oid] = OpaqueRecord(
                    id = oid,
                    payloadBase64 = if (rng.nextBoolean()) "b3BhcXVl" else null,
                    hlc = randomHlc(rng),
                )
            }
        }
        return NoteRecords(
            noteId = noteId,
            header = header,
            pages = pages,
            strokes = strokes,
            objects = objects,
            texts = texts,
            opaque = opaque,
        )
    }

    @Test fun `merge is commutative, associative and idempotent across random states`() {
        val rng = Random(20261209)
        repeat(150) {
            val a = randomRecords(rng)
            val b = randomRecords(rng)
            val c = randomRecords(rng)

            assertThat(a.merge(a)).isEqualTo(a)
            assertThat(a.merge(b)).isEqualTo(b.merge(a))
            assertThat(a.merge(b).merge(c)).isEqualTo(a.merge(b.merge(c)))
        }
    }

    @Test fun `diff and apply match merge and round-trip through JSON`() {
        val rng = Random(99)
        repeat(50) {
            val base = randomRecords(rng)
            val next = randomRecords(rng)
            val delta = NoteRecords.diff(base, next)
            val decodedDelta = RecordChanges.fromJson(delta.toJson())
            assertThat(decodedDelta).isEqualTo(delta)
            assertThat(NoteRecords.fromJson(base.toJson())).isEqualTo(base)
            assertThat(base.apply(decodedDelta)).isEqualTo(base.merge(next))
            assertThat(NoteRecords.diff(base, base).isEmpty).isTrue()
        }
    }

    @Test fun `concurrent strokes from two devices are never lost and partial erase merges cleanly`() {
        val clockA = HlcClock("devA", { 1000L })
        val clockB = HlcClock("devB", { 1000L })
        val t0 = Hlc(500L, 0, "seed")
        val header = NoteHeaderRecord(
            "n1", LwwField("N", t0), LwwField("Pages", t0), LwwField("A4Portrait", t0),
            LwwField("Vertical", t0), LwwField(null, t0), LwwField(true, t0), LwwField(null, t0),
        )
        val s0 = StrokeRecord(ElementRecordKey("p1", 1L), "czA=", "V", t0, LwwField(false, t0))
        val base = NoteRecords("n1", header, strokes = mapOf(s0.key to s0))

        // Device A partially erases stroke 1 -> deletes 1 and adds pieces 2 and 3.
        val devA = base.copy(
            strokes = mapOf(
                s0.key to s0.copy(deleted = LwwField(true, clockA.tick())),
                ElementRecordKey("p1", 2L) to StrokeRecord(ElementRecordKey("p1", 2L), "cDE=", "W", clockA.tick(), LwwField(false, clockA.tick())),
                ElementRecordKey("p1", 3L) to StrokeRecord(ElementRecordKey("p1", 3L), "cDI=", "X", clockA.tick(), LwwField(false, clockA.tick())),
            ),
        )
        // Device B concurrently draws strokes 4 and 5.
        val devB = base.copy(
            strokes = mapOf(
                s0.key to s0,
                ElementRecordKey("p1", 4L) to StrokeRecord(ElementRecordKey("p1", 4L), "czQ=", "Y", clockB.tick(), LwwField(false, clockB.tick())),
                ElementRecordKey("p1", 5L) to StrokeRecord(ElementRecordKey("p1", 5L), "czU=", "Z", clockB.tick(), LwwField(false, clockB.tick())),
            ),
        )

        val merged = devA.merge(devB)
        assertThat(merged).isEqualTo(devB.merge(devA))
        assertThat(merged.strokes[s0.key]!!.deleted.value).isTrue()
        val liveIds = merged.strokes.values.filter { !it.deleted.value }.map { it.key.elementId }
        assertThat(liveIds).containsExactly(2L, 3L, 4L, 5L)
    }

    @Test fun `per-field LWW on objects and pages keeps concurrent non-overlapping edits`() {
        val t0 = Hlc(1000L, 0, "seed")
        val header = NoteHeaderRecord(
            "n1", LwwField("N", t0), LwwField("Pages", t0), LwwField("A4Portrait", t0),
            LwwField("Vertical", t0), LwwField(null, t0), LwwField(true, t0), LwwField(null, t0),
        )
        val objKey = ElementRecordKey("p1", 7L)
        val baseObj = ObjectRecord(
            key = objKey,
            rect = LwwField(RectRecord(0f, 0f, 100f, 100f), t0),
            rotationDeg = LwwField(0f, t0),
            wrap = LwwField("InFront", t0),
            zOrder = LwwField("V", t0),
            kind = LwwField("image", t0),
            propertiesJson = LwwField("""{"type":"image","id":"7"}""", t0),
            deleted = LwwField(false, t0),
        )
        val basePage = PageRecord(
            id = "p1",
            orderKey = LwwField("V", t0),
            templateJson = LwwField("""{"type":"builtin","template":"Blank"}""", t0),
            backgroundColor = LwwField(null, t0),
            isBookmarked = LwwField(false, t0),
            pdfJson = LwwField(null, t0),
            sizeJson = LwwField(null, t0),
            rotation = LwwField(0, t0),
            deleted = LwwField(false, t0),
        )
        val base = NoteRecords("n1", header, pages = mapOf("p1" to basePage), objects = mapOf(objKey to baseObj))

        // Device A moves the object and bookmarks the page.
        val devA = base.copy(
            pages = mapOf("p1" to basePage.copy(isBookmarked = LwwField(true, Hlc(2000L, 0, "devA")))),
            objects = mapOf(objKey to baseObj.copy(rect = LwwField(RectRecord(50f, 60f, 150f, 160f), Hlc(2000L, 1, "devA")))),
        )
        // Device B rotates the object and rotates the page.
        val devB = base.copy(
            pages = mapOf("p1" to basePage.copy(rotation = LwwField(90, Hlc(2100L, 0, "devB")))),
            objects = mapOf(objKey to baseObj.copy(rotationDeg = LwwField(45f, Hlc(2100L, 1, "devB")))),
        )

        val merged = devA.merge(devB)
        assertThat(merged).isEqualTo(devB.merge(devA))
        assertThat(merged.objects[objKey]!!.rect.value).isEqualTo(RectRecord(50f, 60f, 150f, 160f))
        assertThat(merged.objects[objKey]!!.rotationDeg.value).isEqualTo(45f)
        assertThat(merged.pages["p1"]!!.isBookmarked.value).isTrue()
        assertThat(merged.pages["p1"]!!.rotation.value).isEqualTo(90)
    }

    @Test fun `opaque sdocx records use whole-object LWW`() {
        val t0 = Hlc(1000L, 0, "seed")
        val header = NoteHeaderRecord(
            "n1", LwwField("N", t0), LwwField("Pages", t0), LwwField("A4Portrait", t0),
            LwwField("Vertical", t0), LwwField(null, t0), LwwField(true, t0), LwwField(null, t0),
        )
        val a = NoteRecords("n1", header, opaque = mapOf("obj-9" to OpaqueRecord("obj-9", "b2xk", Hlc(1000L, 0, "A"))))
        val b = NoteRecords("n1", header, opaque = mapOf("obj-9" to OpaqueRecord("obj-9", "bmV3", Hlc(2000L, 0, "B"))))
        assertThat(a.merge(b).opaque["obj-9"]!!.payloadBase64).isEqualTo("bmV3")
        assertThat(b.merge(a).opaque["obj-9"]!!.payloadBase64).isEqualTo("bmV3")
    }
}
