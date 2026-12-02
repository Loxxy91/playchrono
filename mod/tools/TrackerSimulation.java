import dev.playchrono.probe.Snapshot;
import dev.playchrono.probe.State;
import dev.playchrono.store.Aggregator;
import dev.playchrono.store.EventLog;
import dev.playchrono.track.Tracker;
import dev.playchrono.util.Json;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Deterministic end-to-end test of the time accounting, without Minecraft:
 * scripted snapshots -> Tracker -> session journal -> Aggregator -> assertions.
 *
 *   cd mod && java Build.java && java -cp build/classes tools/TrackerSimulation.java
 */
public class TrackerSimulation {
    static long t0, wall, nanos;
    static Tracker tr;
    static double x;
    static final List<String> chat = new ArrayList<>();
    static int fails;

    public static void main(String[] a) throws Exception {
        Path dir = Files.createTempDirectory("playchrono-sim");
        t0 = LocalDate.now().atTime(10, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        wall = t0;
        EventLog log = new EventLog(dir.resolve("sessions"), t0 - 30_000, dev.playchrono.store.Signer.of(dir));
        Map<String, Object> start = EventLog.rec("start");
        start.put("ts", t0 - 30_000);
        start.put("mc", "1.21.4");
        start.put("ldr", "fabric");
        log.write(start);
        tr = new Tracker(log, new Tracker.Listener() {
            public void chat(String key, Object... args) { chat.add(key); }
            public void openDashboard() { chat.add("dashboard"); }
        }, t0 - 30_000, 300_000, true, true, true, true, true, 0);
        tr.setBaseline(0, 9L * 3600_000 + 59 * 60_000, 3, false); // 1 min away from the 10 h milestone

        run(60_000, State.TITLE, false, true);          // menu, active input
        run(10_000, State.LOADING, false, false);       // joining
        run(120_000, State.PLAY, true, true);           // playing, sprinting
        run(400_000, State.PLAY, true, false);          // hands off the keyboard: AFK after 300 s
        run(60_000, State.PLAY, true, true);            // back
        Snapshot c = snap(State.CHAT, true, true);
        c.chatText = "/home base";
        step(c);
        Snapshot sent = snap(State.PLAY, true, true);
        sent.enterPressed = true;
        step(sent);
        wall += 3000; nanos += 3_000_000_000L;           // game frozen 3 s
        step(snap(State.PLAY, true, true));
        run(5_000, State.DEAD, true, true);
        Snapshot msgs = snap(State.PLAY, true, true);       // chat: 5 lines received, 3 of them death messages
        msgs.chatIn = 5;
        msgs.deathMsgs = java.util.Arrays.asList("me|attack.lava", "|fell.accident.generic", "|attack.lava");
        step(msgs);
        run(2_000, State.PLAY, true, true);
        tr.close(wall);
        log.close();

        Aggregator.Result r = Aggregator.run(dir);
        Map<String, Object> day = Json.map(Json.map(r.rollup.get("days")).get(LocalDate.now().toString()));
        Map<String, Object> st = Json.map(day.get("st")), sk = Json.map(day.get("sk")), n = Json.map(day.get("n"));
        System.out.println("day = " + Json.write(day).substring(0, 400) + "...");
        near("BOOT", st.get("BOOT"), 30_000, 600);
        near("TITLE", st.get("TITLE"), 60_000, 1000);
        near("LOADING", st.get("LOADING"), 10_000, 1000);
        near("AFK (retroactive, 400 s idle)", day.get("k"), 400_000, 2000);
        near("AFK while PLAY", sk.get("PLAY"), 400_000, 2000);
        // 120 s + 60 s of active play, + 0.5 s after the chat, + 2 s at the end
        near("PLAY not AFK", st.get("PLAY"), 182_500, 1000);
        near("LAG", st.get("LAG"), 3_000, 600);
        // active = in a world, focused, not AFK, not loading: PLAY + CHAT 0.5 s + DEAD 5 s (LAG excluded)
        near("active", day.get("a"), 182_500 + 500 + 5_000, 1000);
        check("command /home counted", Json.num(Json.map(n.get("cmd")).get("home"), 0) == 1);
        check("death counted", Json.num(Json.map(day.get("ev")).get("death"), 0) == 1);
        check("freeze counted", Json.num(n.get("hitch"), 0) == 1);
        check("death messages seen (3), yours (1), by cause, lines read (5)", Json.num(n.get("dm"), 0) == 3 && Json.num(n.get("dmMe"), 0) == 1
                && Json.num(Json.map(n.get("dmk")).get("attack.lava"), 0) == 2 && Json.num(Json.map(n.get("dmkMe")).get("attack.lava"), 0) == 1
                && Json.num(n.get("chatSeen"), 0) == 5);
        check("your death message recognised behind a server rank, not inside another name",
                dev.playchrono.probe.GameProbe.isMe("Steve", "Steve") && dev.playchrono.probe.GameProbe.isMe("[VIP] Steve", "Steve")
                        && dev.playchrono.probe.GameProbe.isMe("§c[Admin]§r Steve_", "Steve_") && !dev.playchrono.probe.GameProbe.isMe("Steve2", "Steve")
                        && !dev.playchrono.probe.GameProbe.isMe("NotSteve", "Steve") && !dev.playchrono.probe.GameProbe.isMe(null, "Steve"));
        // 1166 PLAY probes * 0.25 block, minus the steps that follow a non-world or dead snapshot
        double sprint = Json.dbl(Json.map(n.get("mv")).get("sprint"), 0);
        check("sprint distance = " + sprint + " blocks (expected ~291)", Math.abs(sprint - 291) < 2);
        check("server context recorded", Json.map(day.get("ctx")).containsKey("server:test.example"));
        check("welcome sent once", chat.stream().filter("welcome"::equals).count() == 1);
        check("milestone 10 h reached", chat.contains("milestone"));
        check("timeline has an AFK block", String.valueOf(day.get("tl")).contains("k"));
        Map<String, Object> srv = Json.map(Json.map(r.rollup.get("ctx")).get("server:test.example"));
        check("one session on the server", Json.num(srv.get("v"), 0) == 1);
        near("longest session on the server", srv.get("vMax"), 120_000 + 400_000 + 60_000 + 6_000 + 5_000 + 2_000 + 500, 2000);
        check("first connection recorded", Json.num(srv.get("first"), 0) >= t0 && Json.num(srv.get("first"), 0) < t0 + 120_000);
        check("1 day played on the server", Json.num(srv.get("days"), 0) == 1);
        check("loading time recorded for the server", Json.num(srv.get("ld"), 0) == 1 && Json.num(srv.get("ldMs"), 0) >= 9_000);
        long hSum = 0;
        for (long v : (long[]) srv.get("h")) hSum += v;
        check("hours of the day add up to the active time on the server", Math.abs(hSum - Json.num(day.get("a"), 0)) < 1000);
        check("recent sessions list", srv.get("vl") instanceof java.util.List && ((java.util.List<?>) srv.get("vl")).size() == 1);
        // ---- anti-cheat: signed journal, hand edits, compaction
        long active = Json.num(r.me.get("active"), 0);
        check("signed session counts as verified (" + active / 1000 + " s)", active > 150_000);
        Path f = log.file();
        java.util.List<String> lines = Files.readAllLines(f);
        Path copy = dir.resolve("sessions").resolve("cheat.jsonl");
        java.util.List<String> forged = new java.util.ArrayList<>();
        for (String l : lines) forged.add(l.contains("\"t\":\"seg\"") && l.contains("\"st\":\"PLAY\"") ? l.replace("\"d\":", "\"d\":9") : l);
        Files.write(copy, forged);
        Files.delete(f);
        Aggregator.Result r2 = Aggregator.run(dir);
        check("hand-edited session excluded from the verified totals", Json.num(r2.me.get("active"), -1) == 0);
        check("...but still shown in the player's own dashboard", Json.num(Json.map(Json.map(r2.rollup.get("days")).get(LocalDate.now().toString())).get("o"), 0) > 0);
        dev.playchrono.store.Compactor.compactAll(dir, null);
        check("compaction does not launder the edit", Json.num(Aggregator.run(dir).me.get("active"), -1) == 0);
        Files.delete(copy);
        Files.write(f, lines);
        dev.playchrono.store.Compactor.compactAll(dir, null);
        Aggregator.Result r3 = Aggregator.run(dir);
        check("intact session still counts after compaction", Json.num(r3.me.get("active"), 0) == active);
        Map<String, Object> srv3 = Json.map(Json.map(r3.rollup.get("ctx")).get("server:test.example"));
        check("server details survive compaction", Json.num(srv3.get("v"), 0) == 1 && Json.num(srv3.get("vMax"), 0) == Json.num(srv.get("vMax"), -1)
                && Json.num(srv3.get("ld"), 0) == 1 && Json.num(srv3.get("first"), 0) == Json.num(srv.get("first"), -1));
        // ---- the dashboard refreshes the baseline every 5 minutes WITHOUT the live session: the milestone crossed
        // during the session must not be announced again at each refresh (it used to repeat every 5 minutes)
        Path dir2 = Files.createTempDirectory("playchrono-sim");
        EventLog log2 = new EventLog(dir2.resolve("sessions"), wall, dev.playchrono.store.Signer.of(dir2));
        Map<String, Object> start2 = EventLog.rec("start");
        start2.put("ts", wall);
        start2.put("mc", "1.21.4");
        start2.put("ldr", "fabric");
        log2.write(start2);
        chat.clear();
        tr = new Tracker(log2, new Tracker.Listener() {
            public void chat(String key, Object... args) { chat.add(key); }
            public void openDashboard() { }
        }, wall, 300_000, true, true, false, true, true, 0);
        long base = 9L * 3600_000 + 59 * 60_000;
        tr.setBaseline(0, base, 3, true);
        run(120_000, State.PLAY, true, true);                 // crosses 10 h
        for (int i = 0; i < 6; i++) {                          // six refreshes later, still the same session
            tr.setBaseline(0, base, 3, true);
            run(60_000, State.PLAY, true, true);
        }
        check("milestone announced once, not repeated after refreshes (" + chat.stream().filter("milestone"::equals).count() + ")",
                chat.stream().filter("milestone"::equals).count() == 1);
        tr.setBaseline(0, 19L * 3600_000 + 59 * 60_000, 3, true);  // next game: 19 h 59 played
        run(120_000, State.PLAY, true, true);
        check("next milestone (20 h) still announced", chat.stream().filter("milestone"::equals).count() == 2);
        tr.close(wall);
        log2.close();
        backupAndRestore(dir, dir2, active);
        // ---- seasonal events, every year
        int[][] easter = {{2024, 3, 31}, {2025, 4, 20}, {2026, 4, 5}, {2027, 3, 28}, {2028, 4, 16}, {2035, 3, 25}, {2038, 4, 25}};
        boolean eOk = true;
        for (int[] e : easter) eOk &= dev.playchrono.util.Season.easter(e[0]).equals(LocalDate.of(e[0], e[1], e[2]));
        check("Easter dates 2024-2038", eOk);
        String[][] sc = {{"2026-12-09", null}, {"2026-12-10", "xmas"}, {"2026-12-29", "xmas"}, {"2026-12-30", "newyear"}, {"2027-01-02", "newyear"},
                {"2027-01-03", null}, {"2026-10-09", null}, {"2026-10-10", "halloween"}, {"2026-11-02", "halloween"}, {"2026-11-03", null},
                {"2026-04-05", "easter"}, {"2026-04-06", null}};
        boolean sOk = true;
        for (String[] sd : sc) sOk &= java.util.Objects.equals(dev.playchrono.util.Season.of(LocalDate.parse(sd[0])), sd[1]);
        check("season boundaries (Christmas, New Year, Halloween, Easter)", sOk);
        check("New Year 30 Dec 2026 and 1 Jan 2027 are the same event, wishing 2027",
                dev.playchrono.util.Season.eventId("newyear", LocalDate.parse("2026-12-30")).equals(dev.playchrono.util.Season.eventId("newyear", LocalDate.parse("2027-01-01")))
                        && dev.playchrono.util.Season.greetingYear(LocalDate.parse("2026-12-31")) == 2027 && dev.playchrono.util.Season.greetingYear(LocalDate.parse("2027-01-01")) == 2027);
        boolean lOk = true;
        for (String l : dev.playchrono.ui.Lang.SUPPORTED) for (String k : new String[]{"xmas", "newyear", "easter", "halloween"}) {
            String m = dev.playchrono.ui.Lang.get(l, "season." + k, "2027");
            lOk &= !m.contains("{") && !m.contains("''") && (!k.equals("newyear") || m.contains("2027"));
        }
        check("seasonal chat messages in 10 languages (year inserted, apostrophes ok): " + dev.playchrono.ui.Lang.get("fr", "season.easter"), lOk);
        System.out.println(fails == 0 ? "ALL CHECKS PASSED" : fails + " CHECK(S) FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }

    /**
     * Old computer = dir (one signed, compacted session), new computer = dir2 (its own key and session). A backup of
     * dir restored into dir2 must bring the session back, still verified, without losing dir2's.
     */
    static void backupAndRestore(Path dir, Path dir2, long oldActive) throws Exception {
        dev.playchrono.store.AppState oldState = new dev.playchrono.store.AppState(dir);
        oldState.put("created", 1_000L);
        Files.write(dir.resolve("config.properties"), java.util.Arrays.asList("afk.seconds=120", "backup.dir=C:\\Users\\me\\OneDrive\\PlayChrono"));
        Path bdir = Files.createTempDirectory("playchrono-backups");
        Files.write(bdir.resolve("playchrono-backup-20000101-000000.zip"), new byte[]{1});
        Files.write(bdir.resolve("playchrono-backup-20000102-000000.zip"), new byte[]{1});
        Path zip = dev.playchrono.store.Backup.writeTo(dir, bdir, 2, "test");
        check("backup written, oldest backups pruned (keep = 2)", Files.exists(zip) && !Files.exists(bdir.resolve("playchrono-backup-20000101-000000.zip"))
                && Files.exists(bdir.resolve("playchrono-backup-20000102-000000.zip")));

        long newOwn = Json.num(Aggregator.run(dir2).me.get("active"), -1);
        dev.playchrono.util.Config cfg2 = new dev.playchrono.util.Config(dir2);
        dev.playchrono.store.AppState st2 = new dev.playchrono.store.AppState(dir2);
        dev.playchrono.store.Backup.Report rep = dev.playchrono.store.Backup.restore(zip, dir2, cfg2, st2, null);
        check("restore adds the old computer's session (" + rep + ")", rep.added == 1 && rep.keys == 1);
        long merged = Json.num(Aggregator.run(dir2).me.get("active"), -1);
        check("restored session still verified (old key trusted): " + merged / 1000 + " s = "
                + oldActive / 1000 + " + " + newOwn / 1000, newOwn > 0 && merged == oldActive + newOwn);
        check("install date moved back to the old computer's", st2.num("created") == 1_000L);
        dev.playchrono.util.Config reread = new dev.playchrono.util.Config(dir2);
        check("settings restored, Windows path kept literally: " + reread.str("backup.dir"),
                reread.str("backup.dir").equals("C:\\Users\\me\\OneDrive\\PlayChrono") && reread.integer("afk.seconds") == 120);
        check("restoring the same backup twice changes nothing", !dev.playchrono.store.Backup.restore(zip, dir2, cfg2, st2, null).changed());
        dev.playchrono.store.Compactor.compactAll(dir2, null);
        check("new computer's own sessions keep counting after compaction", Json.num(Aggregator.run(dir2).me.get("active"), -1) == merged);

        // a copy cut short (backup taken mid-session, crash) is replaced by the finished one
        Path restored;
        try (java.util.stream.Stream<Path> s = Files.walk(dir.resolve("sessions"))) {
            Path src = s.filter(p -> p.toString().endsWith(".jsonl")).findFirst().get();
            restored = dir2.resolve(dir.relativize(src).toString());
        }
        List<String> full = Files.readAllLines(restored);
        Files.write(restored, full.subList(0, full.size() - 1));
        check("an unfinished local copy is completed by the backup", dev.playchrono.store.Backup.restore(zip, dir2, cfg2, st2, null).replaced == 1
                && Files.readAllLines(restored).equals(full));

        // a hostile zip cannot write outside the data folder
        Path evil = bdir.resolve("evil.zip");
        try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(Files.newOutputStream(evil))) {
            for (String n : new String[]{"../escaped.jsonl", "sessions/../../escaped2.jsonl", "/abs.jsonl", "sessions/2026-01/../../../x.jsonl"}) {
                z.putNextEntry(new java.util.zip.ZipEntry(n));
                z.write("{}".getBytes());
                z.closeEntry();
            }
        }
        boolean refused;
        try { dev.playchrono.store.Backup.restore(evil, dir2, cfg2, st2, null); refused = false; } catch (java.io.IOException e) { refused = true; }
        check("zip with path tricks refused, nothing written outside", refused && !Files.exists(dir2.getParent().resolve("escaped.jsonl"))
                && !Files.exists(dir2.getParent().resolve("escaped2.jsonl")));

        // the drop folder: ~/.playchrono/restore/*.zip is merged at startup, then moved to restore/done
        Path dir3 = Files.createTempDirectory("playchrono-sim");
        Files.createDirectories(dir3.resolve("restore"));
        Files.copy(zip, dir3.resolve("restore").resolve(zip.getFileName()));
        List<dev.playchrono.store.Backup.Report> dropped = dev.playchrono.store.Backup.restoreDropped(dir3,
                new dev.playchrono.util.Config(dir3), new dev.playchrono.store.AppState(dir3), null);
        check("backup dropped in restore/ is merged then moved to restore/done", dropped.size() == 1 && dropped.get(0).added == 1
                && Files.exists(dir3.resolve("restore").resolve("done").resolve(zip.getFileName()))
                && Json.num(Aggregator.run(dir3).me.get("active"), -1) == oldActive);
        String home = System.getProperty("user.home"), sep = java.io.File.separator;
        String shown = dev.playchrono.util.Config.display(home + sep + ".playchrono" + sep + "restore");
        check("paths shown without the OS account name: " + shown, !shown.contains(home) && (shown.startsWith("%USERPROFILE%") || shown.startsWith("~"))
                && dev.playchrono.util.Config.display(home + "X" + sep + "a").equals(home + "X" + sep + "a")
                && dev.playchrono.util.Config.display("D:" + sep + "Backups").equals("D:" + sep + "Backups"));
        boolean rOk = true;
        for (String l : dev.playchrono.ui.Lang.SUPPORTED) { String m = dev.playchrono.ui.Lang.get(l, "restored", "12"); rOk &= m.contains("12") && !m.contains("{"); }
        check("\"backup restored\" chat message in 10 languages: " + dev.playchrono.ui.Lang.get("fr", "restored", "12"), rOk);
        modUpdates(dir3, oldActive);
    }

    /** A new mod version keeps every session, and snapshots the data folder before it touches anything. */
    static void modUpdates(Path dir, long oldActive) throws Exception {
        check("version order: 1.10.0 > 1.9.2 > 1.9 = 1.9.0, 2 > 1.99",
                dev.playchrono.store.Backup.compareVersions("1.10.0", "1.9.2") > 0 && dev.playchrono.store.Backup.compareVersions("1.9.2", "1.9") > 0
                        && dev.playchrono.store.Backup.compareVersions("1.9", "1.9.0") == 0 && dev.playchrono.store.Backup.compareVersions("2", "1.99") > 0);

        Path fresh = Files.createTempDirectory("playchrono-sim");
        dev.playchrono.store.AppState fs = new dev.playchrono.store.AppState(fresh);
        check("first install: no snapshot, version remembered", dev.playchrono.store.Backup.beforeUpdate(fresh, fs, "1.0.0", null) == null
                && "1.0.0".equals(fs.str("modVersion")) && !Files.exists(fresh.resolve("backups")));

        dev.playchrono.store.AppState st = new dev.playchrono.store.AppState(dir);
        st.put("modVersion", "0.9.0");
        Path snaps = dir.resolve("backups");
        Files.createDirectories(snaps);
        for (int i = 1; i <= 4; i++) Files.write(snaps.resolve("playchrono-backup-2020010" + i + "-000000.zip"), new byte[]{1});
        dev.playchrono.store.Backup.Update up = dev.playchrono.store.Backup.beforeUpdate(dir, st, "1.0.0", null);
        long kept;
        try (java.util.stream.Stream<Path> s = Files.list(snaps)) { kept = s.count(); }
        check("update 0.9.0 -> 1.0.0: snapshot taken, " + (up == null ? "?" : up.sessions) + " session(s) counted, 3 snapshots kept",
                up != null && "0.9.0".equals(up.from) && up.sessions == 1 && Files.exists(up.snapshot) && kept == 3
                        && !Files.exists(snaps.resolve("playchrono-backup-20200101-000000.zip")) && "1.0.0".equals(st.str("modVersion")));
        check("same version again, or an older one (second instance): no new snapshot",
                dev.playchrono.store.Backup.beforeUpdate(dir, st, "1.0.0", null) == null
                        && dev.playchrono.store.Backup.beforeUpdate(dir, st, "0.9.5", null) == null && "1.0.0".equals(st.str("modVersion")));
        check("every session still counts after the update", Json.num(Aggregator.run(dir).me.get("active"), -1) == oldActive);

        Path other = Files.createTempDirectory("playchrono-sim");
        dev.playchrono.store.Backup.restore(up.snapshot, other, new dev.playchrono.util.Config(other), new dev.playchrono.store.AppState(other), null);
        check("the pre-update snapshot restores the whole history", Json.num(Aggregator.run(other).me.get("active"), -1) == oldActive);
        boolean nested = false;
        try (java.util.zip.ZipInputStream z = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(dev.playchrono.store.Backup.bytes(dir, "1.0.0")))) {
            for (java.util.zip.ZipEntry e; (e = z.getNextEntry()) != null; ) nested |= e.getName().startsWith("backups/");
        }
        check("backups never contain the update snapshots (no zip inside zip)", !nested);
        boolean uOk = true;
        for (String l : dev.playchrono.ui.Lang.SUPPORTED) { String m = dev.playchrono.ui.Lang.get(l, "updated", "1.3.0", "76"); uOk &= m.contains("1.3.0") && m.contains("76") && !m.contains("{"); }
        check("\"updated\" chat message in 10 languages: " + dev.playchrono.ui.Lang.get("fr", "updated", "1.3.0", "76"), uOk);
    }

    static Snapshot snap(String state, boolean inWorld, boolean input) {
        Snapshot s = new Snapshot();
        s.nanos = nanos;
        s.wall = wall;
        s.mcReady = true;
        s.state = state;
        s.inWorld = inWorld;
        s.anyInput = input;
        s.focused = true;
        s.fps = 90;
        if (inWorld) {
            s.ctx = "server:test.example";
            s.ctxName = "Test";
            s.dim = "minecraft:overworld";
            s.biome = "minecraft:plains";
            s.hasPos = true;
            if (State.PLAY.equals(state)) x += 0.25; // 0.5 block/s at 2 Hz
            s.x = x;
            s.y = 64;
            s.sprint = true;
            s.onGround = true;
            s.health = 20;
            s.maxHealth = 20;
        }
        return s;
    }

    static void step(Snapshot s) {
        tr.process(s, 0);
        wall += 500;
        nanos += 500_000_000L;
    }

    static void run(long ms, String state, boolean inWorld, boolean input) {
        for (long t = 0; t < ms; t += 500) step(snap(state, inWorld, input));
    }

    static void near(String what, Object v, long expected, long tol) {
        long got = Json.num(v, -1);
        check(what + " = " + got / 1000.0 + " s (expected " + expected / 1000.0 + " s)", Math.abs(got - expected) <= tol);
    }

    static void check(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok) fails++;
    }
}
