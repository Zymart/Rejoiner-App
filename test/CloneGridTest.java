import com.robloxcloner.runtime.CloneGrid;
import com.robloxcloner.runtime.CloneGrid.Tile;

public class CloneGridTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static void screen(int width, int height, float density) {
        int bar = CloneGrid.header(density);
        int top = Math.round(28 * density);
        int bottom = height - Math.round(54 * density);
        int margin = Math.round(4 * density);
        for (int count = 1; count <= 9; count++) {
            Tile[] cells = new Tile[count];
            for (int i = 0; i < count; i++) {
                Tile t = CloneGrid.tile(height > width, margin, top, width - margin,
                        bottom, density, i, count);
                check(t.left >= margin && t.right <= width - margin && t.right > t.left);
                check(t.top - bar >= top && t.bottom <= bottom && t.bottom > t.top);
                if (height > width && count == 2 && i == 1) {
                    check(t.left == cells[0].left && t.top > cells[0].bottom);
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
        screen(720, 1280, 1f);
        screen(720, 1280, 2f);
        screen(1080, 1920, 1.5f);
        screen(1080, 2400, 3f);
        screen(540, 960, 1.5f);
        screen(1280, 720, 1f);
        System.out.println("Window bounds checks passed for 1 to 9 clones.");
    }
}
