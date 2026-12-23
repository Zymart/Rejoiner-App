import com.robloxcloner.runtime.CloneGrid;
import com.robloxcloner.runtime.CloneGrid.Tile;

public class CloneGridTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static void screen(int width, int height, float density) {
        float scale = CloneGrid.layoutDensity(width, height, density);
        int bar = CloneGrid.header(scale);
        int top = Math.round(28 * density);
        int bottom = height - Math.round(54 * density);
        int margin = Math.max(4, Math.round(4 * scale));
        for (int count = 1; count <= 9; count++) {
            Tile[] cells = new Tile[count];
            for (int i = 0; i < count; i++) {
                Tile t = CloneGrid.tile(height > width, margin, top, width - margin,
                        bottom, scale, i, count);
                check(t.left >= margin && t.right <= width - margin && t.right > t.left);
                check(t.top - bar >= top && t.bottom <= bottom && t.bottom > t.top);
                int w = t.right - t.left;
                int h = t.bottom - t.top;
                boolean portrait = height > width;
                check(portrait ? (h > w && Math.abs(h * 9 - w * 16) <= 8)
                               : (w > h && Math.abs(w * 9 - h * 16) <= 8));
                int major = (int) Math.ceil(Math.sqrt(count));
                if (i == 0) check(t.top - bar == top);
                else if (i % major != 0) {
                    Tile prev = cells[i - 1];
                    if (portrait) check(t.left == prev.left && t.top - bar > prev.bottom);
                    else check(t.top == prev.top && t.left > prev.right);
                } else if (portrait) {
                    check(t.top == cells[0].top && t.left > cells[i - major].right);
                } else {
                    check(t.left == cells[0].left && t.top - bar > cells[i - major].bottom);
                }
                for (int j = 0; j < i; j++) {
                    Tile u = cells[j];
                    check(t.left >= u.right || u.left >= t.right ||
                            t.top - bar >= u.bottom || u.top - bar >= t.bottom);
                }
                cells[i] = t;
            }
        }
    }

    public static void main(String[] args) {
        // A large offset must not detach the title and grip from the rendered game.
        check(CloneGrid.isVisibleWindow(8, 592, 348, 246, 720, 1280, 26));
        check(!CloneGrid.isVisibleWindow(0, 0, 720, 1280, 720, 1280, 26));
        check(!CloneGrid.isVisibleWindow(8, 1120, 348, 246, 1280, 720, 26));
        screen(720, 1280, 1f);
        screen(720, 1280, 2f);
        screen(1080, 1920, 1.5f);
        screen(1080, 2400, 3f);
        screen(540, 960, 1.5f);
        screen(1280, 720, 1f);
        screen(1280, 720, 2f);
        screen(1920, 1080, 1.5f);
        screen(2400, 1080, 3f);
        screen(960, 540, 1.5f);
        screen(1600, 900, 2.5f);
        screen(900, 1600, 2.5f);
        System.out.println("Window bounds checks passed for 1 to 9 clones.");
    }
}
