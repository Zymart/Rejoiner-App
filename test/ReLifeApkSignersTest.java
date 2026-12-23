import com.roblox.cloner.ReLifeApkSigners;
import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;

public class ReLifeApkSignersTest {
    static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }

    public static void main(String[] args) throws Exception {
        File base = new File(args[0]);
        File update = new File(args[1]);
        File invalid = new File("pubspec.yaml");
        byte[] cert = Files.readAllBytes(new File(args[2]).toPath());
        byte[] other = Arrays.copyOf(cert, cert.length - 1);
        byte[][] trusted = {cert};
        byte[][] wrong = {other};
        byte[][] empty = {};
        for (int sdk : new int[]{24, 28, 30, 34}) {
            String result = ReLifeApkSigners.check(null, base, empty, update, sdk);
            check(result.isEmpty(), "Missing metadata on API " + sdk + " - " + result);
            check(ReLifeApkSigners.check(trusted, base, null, update, sdk).isEmpty(), "Release signer changed");
        }
        check(ReLifeApkSigners.check(empty, base, trusted, update, 30).isEmpty(), "Installed metadata absent");
        check(ReLifeApkSigners.check(wrong, base, null, update, 30).contains("differ"), "Wrong installed signer");
        check(ReLifeApkSigners.check(trusted, base, wrong, update, 30).contains("differ"), "Wrong download signer");
        check(ReLifeApkSigners.check(null, invalid, null, invalid, 30).contains("verify installed"), "Missing both");
        check(ReLifeApkSigners.check(trusted, base, empty, invalid, 30).contains("verify the APK"), "Invalid update");
        byte[][] both = {cert, other};
        byte[][] reverse = {other, cert};
        check(ReLifeApkSigners.check(both, base, reverse, update, 30).isEmpty(), "Signer ordering");
        check(!ReLifeApkSigners.check(both, base, trusted, update, 30).isEmpty(), "Subset of signers");
        System.out.println("ReLife release certificate and missing signer metadata tests passed.");
    }
}
