import java.lang.reflect.Modifier;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Prints a jni-config.json that opens, for JNI, every member of each java.desktop
 * class in the AWT, Java2D and font packages that declares a native method.
 *
 * AWT's native code looks up fields and methods of these classes from their
 * initIDs() and similar natives. Which ones it looks up differs per OS, and a
 * headless JVM never initializes many of these classes, so the tracing agent
 * cannot see them all. The native executable aborts on the first lookup that
 * is not registered (NoSuchFieldError / NoSuchMethodError).
 *
 * With the argument "fields", methods are left out. Registering a method makes
 * it reachable, and where AWT is linked statically (macOS) a method whose native
 * the static libraries do not provide, such as SplashScreen._close, then fails
 * the link. The Java methods AWT calls back are in the traced metadata.
 *
 * Usage: java scripts/native/AwtJniConfig.java [fields] > jni-config.json
 */
public class AwtJniConfig {
    private static final String[] PACKAGES = {"java/awt/", "sun/awt/", "sun/java2d/", "sun/font/"};

    public static void main(String[] args) throws Exception {
        boolean fieldsOnly = args.length > 0 && args[0].equals("fields");
        FileSystem jrt = FileSystems.getFileSystem(URI.create("jrt:/"));
        Path module = jrt.getPath("/modules/java.desktop");
        List<String> names = new ArrayList<>();
        try (Stream<Path> files = Files.walk(module)) {
            files.map(path -> module.relativize(path).toString())
                .filter(name -> name.endsWith(".class") && !name.equals("module-info.class"))
                .filter(name -> Stream.of(PACKAGES).anyMatch(name::startsWith))
                .sorted()
                .forEach(names::add);
        }
        StringBuilder json = new StringBuilder("[\n");
        boolean first = true;
        for (String file : names) {
            String name = file.substring(0, file.length() - ".class".length()).replace('/', '.');
            if (!declaresNative(name)) {
                continue;
            }
            json.append(first ? "" : ",\n")
                .append("  {\"name\": \"").append(name).append("\", ")
                .append("\"allDeclaredFields\": true, \"allDeclaredConstructors\": true")
                .append(fieldsOnly ? "}" : ", \"allDeclaredMethods\": true}");
            first = false;
        }
        System.out.println(json.append("\n]"));
    }

    private static boolean declaresNative(String name) {
        try {
            Class<?> type = Class.forName(name, false, ClassLoader.getPlatformClassLoader());
            for (var method : type.getDeclaredMethods()) {
                if (Modifier.isNative(method.getModifiers())) {
                    return true;
                }
            }
        } catch (Throwable unloadable) {
            // a class that cannot even be loaded here cannot be reached either
        }
        return false;
    }
}
