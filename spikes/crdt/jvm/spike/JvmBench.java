package spike;

import java.nio.file.*;
import java.util.*;

/** Usage: JvmBench bench | verify <fixtureDir> */
public class JvmBench {
    static final String[] NAMES = {"loro", "yrs", "automerge"};

    public static void main(String[] a) throws Exception {
        if (a[0].equals("verify")) { verify(a[1]); return; }
        for (int lib = 0; lib < 3; lib++) bench(lib);
    }

    static void verify(String dir) throws Exception {
        for (int lib = 0; lib < 3; lib++) {
            Path d = Paths.get(dir, NAMES[lib]);
            if (!Files.exists(d.resolve("snap.bin"))) continue;
            long h = Crdt.load(lib, Files.readAllBytes(d.resolve("snap.bin")));
            Crdt.importUpdate(h, Files.readAllBytes(d.resolve("rust-upd.bin")));
            String want = Files.readString(d.resolve("rust-expected.txt"));
            String got = Crdt.text(h);
            System.out.println("{\"lib\":\"" + NAMES[lib] + "\",\"jvm_applies_rust_update_text_equal\":" + got.equals(want) + ",\"runs\":" + Crdt.runCount(h) + "}");
            Crdt.free(h);
        }
    }

    static String body(int n) {
        String[] w = {"note", "ink", "page", "sync", "the", "of", "and", "text", "stroke", "folder", "pen", "paper"};
        Random r = new Random(1);
        StringBuilder sb = new StringBuilder();
        int line = 0;
        while (sb.length() < n) {
            if (line > 70) { sb.append('\n'); line = 0; } else { String s = w[r.nextInt(w.length)]; sb.append(s).append(' '); line += s.length() + 1; }
        }
        sb.setLength(n);
        return sb.toString();
    }

    static long p50(long[] v) { long[] c = v.clone(); Arrays.sort(c); return c[c.length / 2]; }

    static void bench(int lib) {
        String name = NAMES[lib];
        // warm-up pass to JIT the Java side
        for (int pass = 0; pass < 2; pass++) {
            long t0 = System.nanoTime();
            long h = Crdt.create(lib);
            Crdt.insert(h, 0, body(200_000));
            Crdt.commit(h);
            String[] keys = {"bold", "italic", "underline", "strike"};
            for (int i = 0; i < 2000; i++) { int s = 50 + i * 90; Crdt.mark(h, s, s + 20, keys[i % 4], null); }
            Crdt.commit(h);
            long buildMs = (System.nanoTime() - t0) / 1_000_000;
            byte[] snap = Crdt.snapshot(h);
            Crdt.exportDelta(h); // reset version
            long ts = System.nanoTime();
            long h2 = Crdt.load(lib, snap);
            long loadMs = (System.nanoTime() - ts) / 1_000_000;
            // typing: 1000 batches x 10 chars, local insert + commit + exportDelta; replica applies
            long[] local = new long[1000], remote = new long[1000];
            long bytes = 0;
            int pos = 100_000;
            Random r = new Random(7);
            for (int i = 0; i < 1000; i++) {
                StringBuilder sb = new StringBuilder();
                for (int k = 0; k < 10; k++) sb.append((char) ('a' + r.nextInt(26)));
                long t = System.nanoTime();
                Crdt.insert(h, pos, sb.toString());
                Crdt.commit(h);
                byte[] u = Crdt.exportDelta(h);
                local[i] = (System.nanoTime() - t) / 1000;
                bytes += u.length;
                t = System.nanoTime();
                Crdt.importUpdate(h2, u);
                remote[i] = (System.nanoTime() - t) / 1000;
                pos += 10;
            }
            boolean same = Crdt.text(h).equals(Crdt.text(h2));
            if (pass == 1)
                System.out.println("{\"lib\":\"" + name + "\",\"build_ms\":" + buildMs + ",\"snapshot_bytes\":" + snap.length + ",\"load_ms\":" + loadMs
                    + ",\"typing_local_p50_us\":" + p50(local) + ",\"typing_remote_p50_us\":" + p50(remote) + ",\"update_bytes_avg\":" + (bytes / 1000)
                    + ",\"replicas_equal\":" + same + ",\"runs\":" + Crdt.runCount(h) + "}");
            Crdt.free(h); Crdt.free(h2);
        }
    }
}
