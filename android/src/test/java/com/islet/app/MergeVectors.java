package com.islet.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * Runs every sync/vectors.json case through the Java join (plain JVM, no Android):
 *   android\test-merge.cmd   (javac + java with the org.json jar from the Gradle cache)
 * Also checks commutativity on each vector. Exit code 1 on any failure.
 */
public class MergeVectors {
    public static void main(String[] args) throws Exception {
        String path = args.length > 0 ? args[0] : "../sync/vectors.json";
        JSONArray vs = new JSONArray(new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8));
        int ok = 0, fail = 0;
        for (int i = 0; i < vs.length(); i++) {
            JSONObject v = vs.getJSONObject(i);
            String exp = Merge.canonState(v.getJSONObject("expected"));
            String ab = Merge.canonState(Merge.joinState(v.getJSONObject("a"), v.getJSONObject("b")));
            String ba = Merge.canonState(Merge.joinState(v.getJSONObject("b"), v.getJSONObject("a")));
            if (exp.equals(ab) && exp.equals(ba)) ok++;
            else {
                fail++;
                System.out.println("FAIL " + v.optString("name") + (exp.equals(ab) ? " (b,a order)" : ""));
                System.out.println("  expected " + exp);
                System.out.println("  got      " + (exp.equals(ab) ? ba : ab));
            }
        }
        System.out.println(ok + "/" + vs.length() + " vectors pass" + (fail > 0 ? ", " + fail + " FAIL" : ""));
        if (fail > 0) System.exit(1);
    }
}
