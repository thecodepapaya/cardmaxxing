import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the lines printed by "go run . jvm-cases" on stdin and checks that
 * java.util.regex, compiled with flags 0 and applied with Matcher.find(),
 * captures exactly what Go's regexp captured (template-format.md 6.3).
 * Run: go run . jvm-cases | java JvmCheck.java
 */
public class JvmCheck {
    public static void main(String[] args) throws Exception {
        Base64.Decoder dec = Base64.getDecoder();
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        int cases = 0, failures = 0;
        String line;
        while ((line = in.readLine()) != null) {
            String[] parts = line.split("\t", -1);
            String pattern = new String(dec.decode(parts[0]), StandardCharsets.UTF_8);
            String text = new String(dec.decode(parts[1]), StandardCharsets.UTF_8);
            cases++;
            Matcher m = Pattern.compile(pattern, 0).matcher(text);
            boolean found = m.find();
            if (parts[2].equals("nomatch")) {
                if (found) { failures++; System.out.println("FAIL java matched, go did not: " + pattern); }
                continue;
            }
            if (!found) { failures++; System.out.println("FAIL go matched, java did not: " + pattern); continue; }
            for (String g : parts[2].split("\\|")) {
                int eq = g.indexOf('=');
                String name = g.substring(0, eq), want = g.substring(eq + 1);
                String got = m.group(name);
                String wantValue = want.equals("-") ? null : new String(dec.decode(want), StandardCharsets.UTF_8);
                boolean same = (got == null) ? wantValue == null : got.equals(wantValue);
                if (!same) { failures++; System.out.println("FAIL group " + name + " java=" + got + " go=" + wantValue + " in " + pattern); }
            }
        }
        System.out.println("jvm regex cases: " + cases + " run, " + failures + " failed");
        System.exit(failures == 0 && cases > 0 ? 0 : 1);
    }
}
