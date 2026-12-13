import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.ZipFile;

/** JDK 17 构建辅助程序。仅使用校验过的制品，不修改本机依赖缓存。 */
class PrepareDexKit {
    private static Path artifact(Path out, String group, String name, String version,
                                 String extension, String sha256) throws Exception {
        String file = name + "-" + version + "." + extension;
        String relative = group.replace('.', '/') + "/" + name + "/" + version + "/" + file;
        Path home = Path.of(System.getProperty("user.home"));
        Path gradle = Path.of(System.getenv().getOrDefault("GRADLE_USER_HOME",
                home.resolve(".gradle").toString()), "caches/modules-2/files-2.1", group, name, version);
        Path source = home.resolve(".m2/repository").resolve(relative);
        if (!Files.isRegularFile(source) && Files.isDirectory(gradle)) {
            try (var paths = Files.list(gradle)) {
                source = paths.map(dir -> dir.resolve(file)).filter(Files::isRegularFile)
                        .findFirst().orElse(source);
            }
        }
        if (!Files.isRegularFile(source)) {
            source = Files.createDirectories(out.resolve("downloads")).resolve(file);
            ProcessBuilder curl = new ProcessBuilder("curl", "--fail", "--silent", "--show-error",
                    "--connect-timeout", "15", "--max-time", "120", "-o", source.toString(),
                    "https://repo.maven.apache.org/maven2/" + relative);
            if (curl.inheritIO().start().waitFor() != 0) {
                throw new IOException("Cannot fetch " + relative);
            }
        }
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(source));
        if (!HexFormat.of().formatHex(digest).equalsIgnoreCase(sha256)) {
            throw new IOException("SHA-256 mismatch: " + source);
        }
        return source;
    }

    private static void extract(ZipFile aar, String entry, Path target) throws IOException {
        Files.createDirectories(target.getParent());
        try (var in = aar.getInputStream(aar.getEntry(entry))) {
            Files.copy(in, target);
        }
    }

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args[0]);
        Path deps = Files.createDirectories(out.resolve("deps"));
        Path tools = Path.of(args[1]);
        Path android = Path.of(args[2]);
        Path rules = Path.of(args[3]);
        Path dexkit = artifact(out, "org.luckypray", "dexkit", "2.3.0", "aar",
                "8df532c4126b58490667f71127dc57aef62ccf3578d1d17330f2a1cb8836218e");
        try (ZipFile aar = new ZipFile(dexkit.toFile())) {
            extract(aar, "classes.jar", deps.resolve("dexkit.jar"));
            for (String abi : List.of("arm64-v8a", "armeabi-v7a", "x86", "x86_64")) {
                String lib = abi + "/libdexkit.so";
                extract(aar, "jni/" + lib, out.resolve("lib/" + lib));
            }
        }
        List<Path> libraries = List.of(
                artifact(out, "org.jetbrains.kotlin", "kotlin-stdlib", "1.5.0", "jar",
                        "52283996fe4067cd7330288b96ae67ecd463614dc741172c54d9d349ab6a9cd7"),
                artifact(out, "com.google.flatbuffers", "flatbuffers-java", "23.5.26", "jar",
                        "8d10cac2ea9878896077ba437d76fdb1b9a07f55a863c560bb8a024b04103f8b"));
        // 只对依赖运行 R8。模块源码和 libxposed 编译桩不参与裁剪。
        String jdk = System.getProperty("java.home");
        ProcessBuilder r8 = new ProcessBuilder(Path.of(jdk, "bin", "java").toString(),
                "-cp", tools.resolve("lib/d8.jar").toString(), "com.android.tools.r8.R8",
                "--classfile", "--release", "--lib", jdk, "--lib", android.toString(),
                "--pg-conf", rules.toString(), "--output", out.resolve("runtime.jar").toString(),
                deps.resolve("dexkit.jar").toString());
        for (Path library : libraries) r8.command().add(library.toString());
        if (r8.inheritIO().start().waitFor() != 0) {
            throw new IOException("R8 failed to prepare DexKit runtime");
        }
    }
}
