import com.roblox.cloner.RobloxEdition;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class RobloxEditionTest {
    static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }
    static void write(Path file, String entry) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            for (String name : new String[]{"classes4.dex", "assets/deltaTime.txt", entry}) {
                zip.putNextEntry(new ZipEntry(name));
                zip.closeEntry();
            }
        }
    }
    public static void main(String[] args) throws Exception {
        Path file = Files.createTempFile("Delta", ".apk");
        try {
            write(file, "assets/regular");
            check(!RobloxEdition.hasDeltaMarker(file.toFile()));
            write(file, "assets/gloop.so");
            check(RobloxEdition.hasDeltaMarker(file.toFile()));
            write(file, "lib/arm64-v8a/libDelta.so");
            check(RobloxEdition.hasDeltaMarker(file.toFile()));
            Files.writeString(file, "unreadable");
            try {
                RobloxEdition.hasDeltaMarker(file.toFile());
                throw new AssertionError("Invalid file accepted");
            } catch (IOException expected) {}
        } finally {
            Files.deleteIfExists(file);
        }
        check(RobloxEdition.matchesSource("com.roblox.client", false, false));
        check(!RobloxEdition.matchesSource("com.roblox.client", true, false));
        check(!RobloxEdition.matchesSource("com.roblox.client", false, true));
        check(!RobloxEdition.matchesSource("com.example.app", false, false));
        check(RobloxEdition.canWriteSlot(false, false, false, false, false));
        check(!RobloxEdition.canWriteSlot(true, false, true, false, false));
        check(!RobloxEdition.canWriteSlot(false, true, true, true, true));
        check(!RobloxEdition.canWriteSlot(true, true, true, false, true));
        check(!RobloxEdition.canWriteSlot(true, true, false, true, true));
        check(RobloxEdition.canWriteSlot(true, true, true, true, true));
        System.out.println("Roblox edition and clone slot checks passed.");
    }
}
