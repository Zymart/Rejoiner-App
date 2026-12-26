import com.roblox.cloner.FullscreenGame;
import com.roblox.cloner.FullscreenProfile;

public final class FullscreenTest {
    private static void check(boolean success) {
        if (!success) throw new AssertionError();
    }

    public static void main(String[] args) {
        String size = "Physical size: 720x1280\n";
        String density = "Physical density: 320\n";
        FullscreenProfile stock = FullscreenProfile.parse(size + density);
        check(stock.command().equals("wm size reset && wm density reset"));
        FullscreenProfile target = FullscreenProfile.parse(
            size + "Override size: 540x960\n" + density + "Override density: 240");
        check(!target.matches(stock));
        check(stock.canRestore(target, target));
        check(stock.canRestore(FullscreenProfile.parse(size + "Override size: 540x960\n" + density), target));
        check(stock.canRestore(FullscreenProfile.parse(size + density + "Override density: 240"), target));
        check(!stock.canRestore(FullscreenProfile.parse(size + density + "Override density: 300"), target));
        check(!stock.canRestore(FullscreenProfile.parse("Physical size: 1080x1920\n" + density), target));
        check(!stock.canRestore(stock, stock));
        check(!target.canRestore(target, stock));
        FullscreenProfile custom = FullscreenProfile.parse(
            "Physical size: 1080x1920\r\nOverride size: 720x1280\r\nPhysical density: 420\r\nOverride density: 300");
        check(custom.command().equals("wm size 720x1280 && wm density 300"));
        check(!stock.canRestore(target, custom));
        check(!custom.canRestore(custom, target));
        check(FullscreenProfile.parse(size) == null);
        check(FullscreenProfile.parse(size + "Override size: invalid\n" + density) == null);
        check(FullscreenProfile.parse(size + density + "Override density: 260; echo test") == null);
        String phone = "  Display: mDisplayId=0\n";
        String virtual = "Display: mDisplayId=10\n";
        String focus = "  mCurrentFocus=Window{a09 u0 com.roblox.client/com.roblox.client.Main}\n";
        String clone = focus.replace("client/", "clienw/");
        check(FullscreenGame.phonePackage(virtual + focus) == null);
        check(FullscreenGame.phonePackage(phone + virtual + clone) == null);
        check(FullscreenGame.phonePackage(phone + "mCurrentFocus=null") == null);
        check("com.roblox.client".equals(FullscreenGame.phonePackage(virtual + clone + phone + focus)));
        check("com.roblox.clienw".equals(FullscreenGame.phonePackage(phone + clone + virtual + focus)));
        check(FullscreenGame.phonePackage(phone + focus.replace("com.roblox.", "org.example.")) == null);
        System.out.println("Legacy display restoration, existing overrides and primary-display focus passed.");
    }
}
