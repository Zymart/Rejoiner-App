import com.roblox.cloner.ReLifeUpdate;

public class ReLifeUpdateTest {
    static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    public static void main(String[] args) {
        String direct = "https://download123.mediafire.com/example/ReLife.apk?a=b&c=d";
        String page = "<a href='https://ads.example/ad'>Download</a>" +
                "<a href='https://download123.mediafire.com/example/ReLife.apk?a=b&amp;c=d'" +
                " class='input' id=\"downloadButton\">Download</a>";
        check(direct.equals(ReLifeUpdate.downloadLink(page)));
        check(ReLifeUpdate.downloadLink("<a id='downloadButton' href='https://badmediafire.com/x.apk'>") == null);
        check(ReLifeUpdate.downloadLink("<a id='downloadButton' href='https://mediafire.com.evil.example/x'>") == null);
        check(ReLifeUpdate.downloadLink("<a id='downloadButton' href='http://mediafire.com/x'>") == null);
        check(ReLifeUpdate.downloadLink("<html>unavailable</html>") == null);
        String pkg = "com.roblox.cloner";
        check(ReLifeUpdate.check(pkg, pkg, true, 67, 69, false).isEmpty());
        check(!ReLifeUpdate.check(pkg, "another.app", true, 67, 69, false).isEmpty());
        check(!ReLifeUpdate.check(pkg, pkg, false, 67, 69, false).isEmpty());
        check(!ReLifeUpdate.check(pkg, pkg, true, 67, 66, false).isEmpty());
        check(!ReLifeUpdate.check(pkg, pkg, true, 67, 68, true).isEmpty());
        System.out.println("MediaFire and ReLife update preflight tests passed.");
    }
}
