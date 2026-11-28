import com.nimbusbg.audiobookcanvas.util.DialogueSplitter;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * Lab-only driver: runs the app's own {@link DialogueSplitter} over chunks of a text file, so lab
 * segments come from the same code the phone runs. Compiled and run by {@code pdnc_prepare.py}
 * (plain javac, with the app's DialogueSplitter.java on the source list); never part of the app.
 *
 * <p>Usage: {@code java SplitDump <text file, UTF-8> <language code>}; stdin has one chunk per
 * line as {@code <start> <end>} (char offsets, end exclusive). Each chunk is split on its own,
 * as the app does. Stdout: {@code <chunk index>\t<SPEECH|NARRATION>\t<start>\t<end>} with offsets
 * into the whole file.</p>
 */
public final class SplitDump
{
    public static void main(String[] args) throws Exception
    {
        String text = new String(Files.readAllBytes(Paths.get(args[0])), StandardCharsets.UTF_8);
        String language = args[1];
        PrintStream out = new PrintStream(System.out, false, "UTF-8");
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        int index = 0;
        for (String line = in.readLine(); line != null; line = in.readLine())
        {
            line = line.trim();
            if (line.isEmpty()) { continue; }
            String[] p = line.split("\\s+");
            int a = Integer.parseInt(p[0]), b = Integer.parseInt(p[1]);
            String chunk = text.substring(a, b);
            for (DialogueSplitter.Segment s : DialogueSplitter.split(chunk, language))
            {
                out.println(index + "\t" + s.kind + "\t" + (a + s.start) + "\t" + (a + s.end));
            }
            index++;
        }
        out.flush();
    }
}
