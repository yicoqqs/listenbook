import com.sun.source.tree.*;
import com.sun.source.util.JavacTask;
import com.sun.source.util.Trees;
import javax.tools.ToolProvider;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Extract the exact production method bodies using javac's syntax tree.
 * Only substitute the host Activity and UI objects in FlowHost.java.in.
 */
public final class ExtractFlows {
    static String methods(Path src, String owner, String... names) throws Exception {
        Path file = src.resolve(owner + ".java");
        String contents = Files.readString(file);
        var compiler = ToolProvider.getSystemJavaCompiler();
        try (var manager = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            var task = (JavacTask) compiler.getTask(null, manager, null, List.of("-proc:none"), null,
                    manager.getJavaFileObjects(file));
            var unit = task.parse().iterator().next();
            var positions = Trees.instance(task).getSourcePositions();
            var requested = Set.of(names);
            var found = new HashSet<String>();
            StringBuilder out = new StringBuilder();
            for (Tree top : unit.getTypeDecls()) {
                if (!(top instanceof ClassTree type) || !type.getSimpleName().contentEquals(owner)) continue;
                for (Tree child : type.getMembers()) {
                    if (!(child instanceof MethodTree method)) continue;
                    String name = method.getName().toString();
                    if (!requested.contains(name)) continue;
                    found.add(name);
                    out.append(contents, (int)positions.getStartPosition(unit, child),
                            (int)positions.getEndPosition(unit, child)).append('\n');
                }
            }
            if (!found.equals(requested)) throw new AssertionError("Missing " + owner + " methods: " + requested);
            return out.toString();
        }
    }
    public static void main(String[] args) throws Exception {
        Path src = Path.of(args[0]);
        String host = Files.readString(Path.of(args[1]))
                .replace("/*SHELF*/", methods(src, "ShelfActivity", "recent", "resumeBook"))
                .replace("/*CAST*/", methods(src, "DlnaCast", "selectDevice", "confirmDevice", "disconnect", "wav", "checkTransport"))
                .replace("/*IMPORT*/", methods(src, "DocumentImport", "read"))
                .replace("/*STEPS*/", methods(src, "ReaderTools", "skip"))
                .replace("/*EXPORT*/", methods(src, "AudioExport", "append"))
                .replace("/*CACHE*/", methods(src, "AudioCache", "read", "prune"))
                .replace("/*FILES*/", methods(src, "LibraryFiles", "files", "prefs"))
                .replace("/*READER*/", methods(src, "MainActivity", "save", "navigating", "finishPlayback", "goTo"));
        Files.writeString(Path.of(args[2]), host);
    }
}
