package com.homebackground;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;

/** Runs commands as root through NEMESIS: nemesis root -c '<command>' (any UID may use it). */
final class Root {
    /** Where the installed package lives; its bin/ holds hb-apply and hb-usbcopy. */
    static final String PKG = "/data/nemesis/apps/home.background";

    interface Lines {
        void line(String s);
    }

    static final class Result {
        int code;
        String last = "";
        final StringBuilder all = new StringBuilder();
    }

    private Root() {}

    static String nemesis() {
        String[] paths = {"/data/nemesis/bin/nemesis", "/system/bin/nemesis", "/system/xbin/nemesis", "/sbin/nemesis"};
        for (String p : paths) if (new File(p).exists()) return p;
        return "nemesis";
    }

    /** Runs one root command; every output line goes to {@code lines} (may be null). Blocks. */
    static Result run(String command, Lines lines) {
        Result r = new Result();
        Process p = null;
        try {
            p = new ProcessBuilder(nemesis(), "root", "-c", command).redirectErrorStream(true).start();
            p.getOutputStream().close();
            BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            String s;
            while ((s = in.readLine()) != null) {
                r.all.append(s).append('\n');
                if (s.trim().length() > 0) r.last = s.trim();
                if (lines != null) lines.line(s);
            }
            r.code = p.waitFor();
        } catch (Exception e) {
            r.code = -1;
            r.last = "could not run nemesis: " + e.getMessage();
            if (lines != null) lines.line(r.last);
        } finally {
            if (p != null) p.destroy();
        }
        return r;
    }

    /** Quotes one word for the root shell. */
    static String q(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
